package com.arbdev.devbox.fileserver

import java.io.BufferedInputStream
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.io.RandomAccessFile
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.net.URLDecoder
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Server HTTP file manager + MCP bawaan DevBox.
 *
 * Pagar:
 * - Bind 127.0.0.1 saja. HTTPS disediakan tunnel Cloudflare user yang
 *   meneruskan ke alamat lokal ini; server tidak membuka LAN dan tidak
 *   memakai sertifikat self-signed.
 * - Semua endpoint /api/ dan /mcp wajib token (header Authorization
 *   Bearer) atau cookie sesi web hasil login token. Tanpa itu: 401.
 * - Cakupan file hanya home rootfs aktif, dijaga HomeScope.
 * - Parsing HTTP dibatasi: header maks 32 KB, body per-route dibatasi,
 *   timeout socket, pool thread terbatas, satu request rusak hanya
 *   menutup koneksinya sendiri.
 */
class HttpFileServer(
    val port: Int,
    private val scope: HomeScope,
    private val backend: FileBackend,
    private val tokenProvider: () -> String,
    private val stagingDir: File,
    private val log: (String) -> Unit = {}
) {
    companion object {
        const val MAX_UPLOAD_BYTES = 100L * 1024 * 1024
        const val MAX_TEXT_BYTES = 256L * 1024
        const val MAX_JSON_BODY_BYTES = 512L * 1024
        const val MAX_HEADER_BYTES = 32 * 1024
        const val MAX_LIST_ENTRIES = 5000
        private const val SESSION_TTL_MS = 12L * 60 * 60 * 1000
        private const val SOCKET_TIMEOUT_MS = 60_000
        const val PROTOCOL_VERSION = "2025-03-26"
    }

    private val running = AtomicBoolean(false)
    private var serverSocket: ServerSocket? = null
    private var acceptThread: Thread? = null
    private val pool = Executors.newFixedThreadPool(8) { runnable ->
        Thread(runnable, "devbox-file-server-worker").apply { isDaemon = true }
    }
    private val sessions = ConcurrentHashMap<String, Long>()

    // Rate limit login sederhana: 20 gagal dalam 5 menit -> kunci 60 detik.
    private val loginFailures = ArrayDeque<Long>()
    @Volatile
    private var loginLockedUntilMs = 0L

    val isRunning: Boolean get() = running.get()

    /** Bind dan mulai menerima koneksi. Melempar IOException bila port sibuk. */
    fun start() {
        check(!running.get()) { "Server sudah berjalan" }
        stagingDir.mkdirs()
        val socket = ServerSocket(port, 50, InetAddress.getByName("127.0.0.1"))
        serverSocket = socket
        running.set(true)
        acceptThread = Thread({
            while (running.get()) {
                try {
                    val client = socket.accept()
                    pool.execute { handleClient(client) }
                } catch (_: IOException) {
                    if (running.get()) {
                        // Satu accept gagal tidak membunuh server.
                        try {
                            Thread.sleep(50)
                        } catch (_: InterruptedException) {
                            break
                        }
                    }
                }
            }
        }, "devbox-file-server-accept").apply {
            isDaemon = true
            start()
        }
        log("File server listening on 127.0.0.1:$port")
    }

    fun stop() {
        running.set(false)
        sessions.clear()
        try {
            serverSocket?.close()
        } catch (_: IOException) {
        }
        serverSocket = null
        pool.shutdownNow()
        log("File server stopped")
    }

    /** Token diganti: semua sesi web lama langsung tidak berlaku. */
    fun invalidateSessions() {
        sessions.clear()
    }

    // ---------------------------------------------------------------- HTTP

    private class Request(
        val method: String,
        val path: String,
        val query: Map<String, String>,
        val headers: Map<String, String>,
        val bodyStream: InputStream,
        val contentLength: Long
    ) {
        fun header(name: String): String? = headers[name.lowercase()]
    }

    private fun handleClient(client: Socket) {
        try {
            client.soTimeout = SOCKET_TIMEOUT_MS
            val input = BufferedInputStream(client.getInputStream(), 64 * 1024)
            val output = client.getOutputStream()
            val request = readRequest(input, output) ?: return
            route(request, output)
            output.flush()
        } catch (_: SocketTimeoutException) {
            // Klien lambat/diam: tutup saja.
        } catch (_: IOException) {
            // Klien putus di tengah jalan.
        } catch (e: Exception) {
            log("File server error: ${e.javaClass.simpleName}: ${e.message}")
        } finally {
            try {
                client.close()
            } catch (_: IOException) {
            }
        }
    }

    private fun readRequest(input: BufferedInputStream, output: OutputStream): Request? {
        val headerBytes = ByteArrayOutputStream()
        var matched = 0
        val terminator = byteArrayOf('\r'.code.toByte(), '\n'.code.toByte(), '\r'.code.toByte(), '\n'.code.toByte())
        while (true) {
            val b = input.read()
            if (b < 0) return null
            headerBytes.write(b)
            if (headerBytes.size() > MAX_HEADER_BYTES) {
                sendJson(output, 431, errorBody("Header terlalu besar"))
                return null
            }
            matched = if (b.toByte() == terminator[matched]) matched + 1 else if (b == '\r'.code) 1 else 0
            if (matched == terminator.size) break
        }
        val headerText = headerBytes.toString(Charsets.ISO_8859_1.name())
        val lines = headerText.split("\r\n")
        val requestLine = lines.firstOrNull()?.split(' ') ?: emptyList()
        if (requestLine.size < 2) {
            sendJson(output, 400, errorBody("Request line tidak valid"))
            return null
        }
        val method = requestLine[0].uppercase()
        val rawTarget = requestLine[1]
        if (!rawTarget.startsWith("/")) {
            sendJson(output, 400, errorBody("Target request tidak valid"))
            return null
        }
        val headers = HashMap<String, String>()
        for (line in lines.drop(1)) {
            if (line.isEmpty()) continue
            val colon = line.indexOf(':')
            if (colon <= 0) continue
            headers[line.substring(0, colon).trim().lowercase()] =
                line.substring(colon + 1).trim()
        }
        if (headers.containsKey("transfer-encoding")) {
            sendJson(output, 411, errorBody("Transfer-Encoding chunked tidak didukung, pakai Content-Length"))
            return null
        }
        val contentLength = headers["content-length"]?.toLongOrNull() ?: 0L
        if (contentLength < 0) {
            sendJson(output, 400, errorBody("Content-Length tidak valid"))
            return null
        }
        val pathPart = rawTarget.substringBefore('?')
        val queryPart = rawTarget.substringAfter('?', "")
        val path = try {
            URLDecoder.decode(pathPart, Charsets.UTF_8.name())
        } catch (_: Exception) {
            sendJson(output, 400, errorBody("Path tidak valid"))
            return null
        }
        val query = HashMap<String, String>()
        if (queryPart.isNotEmpty()) {
            for (pair in queryPart.split('&')) {
                if (pair.isEmpty()) continue
                val key = URLDecoder.decode(pair.substringBefore('='), Charsets.UTF_8.name())
                val value = URLDecoder.decode(pair.substringAfter('=', ""), Charsets.UTF_8.name())
                query[key] = value
            }
        }
        return Request(method, path, query, headers, input, contentLength)
    }

    private fun readBody(request: Request, maxBytes: Long): ByteArray {
        if (request.contentLength > maxBytes) {
            throw FsException(413, "Body melebihi batas ${maxBytes / 1024} KB")
        }
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(16 * 1024)
        var remaining = request.contentLength
        while (remaining > 0) {
            val read = request.bodyStream.read(buffer, 0, minOf(buffer.size.toLong(), remaining).toInt())
            if (read < 0) throw FsException(400, "Body terpotong")
            out.write(buffer, 0, read)
            remaining -= read
        }
        return out.toByteArray()
    }

    private fun readJsonBody(request: Request): Map<String, Any?> {
        val bytes = readBody(request, MAX_JSON_BODY_BYTES)
        if (bytes.isEmpty()) return emptyMap()
        val parsed = try {
            JsonMini.parse(String(bytes, Charsets.UTF_8))
        } catch (e: JsonMini.ParseException) {
            throw FsException(400, "JSON tidak valid: ${e.message}")
        }
        @Suppress("UNCHECKED_CAST")
        return parsed as? Map<String, Any?> ?: throw FsException(400, "Body harus objek JSON")
    }

    // ------------------------------------------------------------ respons

    private fun sendRaw(
        output: OutputStream,
        code: Int,
        contentType: String,
        body: ByteArray,
        extraHeaders: Map<String, String> = emptyMap()
    ) {
        val reason = when (code) {
            200 -> "OK"; 201 -> "Created"; 202 -> "Accepted"; 400 -> "Bad Request"
            401 -> "Unauthorized"; 403 -> "Forbidden"; 404 -> "Not Found"
            405 -> "Method Not Allowed"
            409 -> "Conflict"; 411 -> "Length Required"; 413 -> "Payload Too Large"
            415 -> "Unsupported Media Type"
            429 -> "Too Many Requests"; 431 -> "Request Header Fields Too Large"
            500 -> "Internal Server Error"; 503 -> "Service Unavailable"
            else -> "Status"
        }
        val head = StringBuilder()
        head.append("HTTP/1.1 $code $reason\r\n")
        head.append("Content-Type: $contentType\r\n")
        head.append("Content-Length: ${body.size}\r\n")
        head.append("Connection: close\r\n")
        head.append("X-Content-Type-Options: nosniff\r\n")
        head.append("Cache-Control: no-store\r\n")
        for ((k, v) in extraHeaders) head.append("$k: $v\r\n")
        head.append("\r\n")
        output.write(head.toString().toByteArray(Charsets.ISO_8859_1))
        output.write(body)
    }

    private fun sendJson(
        output: OutputStream,
        code: Int,
        body: Map<String, Any?>,
        extraHeaders: Map<String, String> = emptyMap()
    ) {
        sendRaw(
            output, code, "application/json; charset=utf-8",
            JsonMini.stringify(body).toByteArray(Charsets.UTF_8), extraHeaders
        )
    }

    private fun errorBody(message: String): Map<String, Any?> = mapOf("error" to message)

    // --------------------------------------------------------------- auth

    private fun isBearerAuthorized(request: Request): Boolean {
        val auth = request.header("authorization") ?: return false
        if (!auth.startsWith("Bearer ", ignoreCase = true)) return false
        val presented = auth.substring(7).trim()
        return presented.isNotEmpty() && TokenAuth.constantTimeEquals(presented, tokenProvider())
    }

    private fun sessionIdFromCookie(request: Request): String? {
        val cookie = request.header("cookie") ?: return null
        for (part in cookie.split(';')) {
            val trimmed = part.trim()
            if (trimmed.startsWith("devbox_session=")) {
                return trimmed.substringAfter('=').trim()
            }
        }
        return null
    }

    private fun isSessionAuthorized(request: Request): Boolean {
        val sessionId = sessionIdFromCookie(request) ?: return false
        val now = System.currentTimeMillis()
        var valid = false
        val iterator = sessions.entries.iterator()
        while (iterator.hasNext()) {
            val entry = iterator.next()
            if (entry.value < now) {
                iterator.remove()
            } else if (TokenAuth.constantTimeEquals(entry.key, sessionId)) {
                valid = true
            }
        }
        return valid
    }

    private fun isAuthorized(request: Request): Boolean =
        isBearerAuthorized(request) || isSessionAuthorized(request)

    /**
     * Mutasi lewat cookie wajib header khusus (anti-CSRF; SameSite=Strict
     * sudah menahan lintas situs, header ini lapis kedua). Bearer bebas.
     */
    private fun requireMutationAuth(request: Request) {
        if (isBearerAuthorized(request)) return
        if (isSessionAuthorized(request)) {
            if (request.header("x-devbox-request") == "1") return
            throw FsException(403, "Header X-DevBox-Request wajib untuk mutasi sesi web")
        }
        throw FsException(401, "Token tidak valid atau belum login")
    }

    private fun requireAuth(request: Request) {
        if (!isAuthorized(request)) throw FsException(401, "Token tidak valid atau belum login")
    }

    // -------------------------------------------------------------- route

    private fun route(request: Request, output: OutputStream) {
        try {
            when {
                request.method == "GET" && request.path == "/" -> {
                    sendRaw(
                        output, 200, "text/html; charset=utf-8",
                        FileManagerWebUi.page.toByteArray(Charsets.UTF_8),
                        mapOf(
                            "Content-Security-Policy" to
                                "default-src 'self'; script-src 'unsafe-inline'; style-src 'unsafe-inline'; img-src 'self' data:"
                        )
                    )
                }
                request.method == "POST" && request.path == "/api/login" -> handleLogin(request, output)
                request.method == "POST" && request.path == "/api/logout" -> {
                    sessionIdFromCookie(request)?.let { sessions.remove(it) }
                    sendJson(
                        output, 200, mapOf("ok" to true),
                        mapOf("Set-Cookie" to "devbox_session=; HttpOnly; SameSite=Strict; Path=/; Max-Age=0")
                    )
                }
                request.path == "/mcp" -> handleMcp(request, output)
                request.path.startsWith("/api/") -> handleApi(request, output)
                else -> sendJson(output, 404, errorBody("Endpoint tidak ditemukan"))
            }
        } catch (e: FsException) {
            sendJson(output, e.httpCode, errorBody(e.message ?: "Error"))
        } catch (e: IOException) {
            throw e
        } catch (e: Exception) {
            log("File server route error: ${e.javaClass.simpleName}: ${e.message}")
            sendJson(output, 500, errorBody("Kesalahan internal server"))
        }
    }

    private fun handleLogin(request: Request, output: OutputStream) {
        val now = System.currentTimeMillis()
        if (now < loginLockedUntilMs) {
            sendJson(output, 429, errorBody("Terlalu banyak percobaan login, coba lagi sebentar"))
            return
        }
        val body = readJsonBody(request)
        val presented = (body["token"] as? String)?.trim().orEmpty()
        if (presented.isEmpty() || !TokenAuth.constantTimeEquals(presented, tokenProvider())) {
            synchronized(loginFailures) {
                loginFailures.addLast(now)
                while (loginFailures.isNotEmpty() && now - loginFailures.first() > 5 * 60 * 1000) {
                    loginFailures.removeFirst()
                }
                if (loginFailures.size >= 20) {
                    loginLockedUntilMs = now + 60_000
                    loginFailures.clear()
                }
            }
            Thread.sleep(300)
            sendJson(output, 401, errorBody("Token salah"))
            return
        }
        synchronized(loginFailures) { loginFailures.clear() }
        val sessionId = TokenAuth.generateSessionId()
        sessions[sessionId] = now + SESSION_TTL_MS
        // Secure hanya bila tunnel meneruskan sebagai HTTPS; di 127.0.0.1
        // lokal cookie tetap bisa dipakai browser HP/PC.
        val forwardedProto = request.header("x-forwarded-proto")?.lowercase()
        val securePart = if (forwardedProto == "https") "; Secure" else ""
        sendJson(
            output, 200, mapOf("ok" to true),
            mapOf(
                "Set-Cookie" to
                    "devbox_session=$sessionId; HttpOnly; SameSite=Strict; Path=/; Max-Age=${SESSION_TTL_MS / 1000}$securePart"
            )
        )
    }

    private fun handleApi(request: Request, output: OutputStream) {
        when {
            request.method == "GET" && request.path == "/api/info" -> {
                requireAuth(request)
                sendJson(output, 200, infoMap())
            }
            request.method == "GET" && request.path == "/api/list" -> {
                requireAuth(request)
                val rel = request.query["path"].orEmpty()
                sendJson(output, 200, listMap(rel))
            }
            request.method == "GET" && request.path == "/api/download" -> {
                requireAuth(request)
                handleDownload(request, output)
            }
            request.method == "POST" && request.path == "/api/upload" -> {
                requireMutationAuth(request)
                handleUpload(request, output)
            }
            request.method == "POST" && request.path == "/api/mkdir" -> {
                requireMutationAuth(request)
                val body = readJsonBody(request)
                val rel = body["path"] as? String ?: ""
                val name = scope.sanitizeName(body["name"] as? String ?: "")
                val parent = scope.resolve(rel)
                requireDirectory(parent, rel)
                val target = File(parent, name)
                if (backend.stat(target) != null) throw FsException(409, "Sudah ada: $name")
                backend.mkdir(target)
                sendJson(output, 201, mapOf("ok" to true, "path" to joinRel(rel, name)))
            }
            request.method == "POST" && request.path == "/api/rename" -> {
                requireMutationAuth(request)
                val body = readJsonBody(request)
                val rel = body["path"] as? String ?: throw FsException(400, "path wajib diisi")
                if (scope.normalizeRel(rel).isEmpty()) throw FsException(403, "Folder home tidak boleh di-rename")
                val newName = scope.sanitizeName(body["newName"] as? String ?: "")
                val source = scope.resolve(rel)
                if (backend.stat(source) == null) throw FsException(404, "Tidak ditemukan: $rel")
                val parent = source.parentFile ?: throw FsException(400, "Path tidak valid")
                val target = File(parent, newName)
                // Target rename juga harus lolos guard canonical parent.
                scope.resolve(joinRel(parentRel(rel), newName))
                if (backend.stat(target) != null) throw FsException(409, "Sudah ada: $newName")
                backend.rename(source, target)
                sendJson(output, 200, mapOf("ok" to true, "path" to joinRel(parentRel(rel), newName)))
            }
            request.method == "POST" && request.path == "/api/delete" -> {
                requireMutationAuth(request)
                val body = readJsonBody(request)
                val rel = body["path"] as? String ?: throw FsException(400, "path wajib diisi")
                if (scope.normalizeRel(rel).isEmpty()) throw FsException(403, "Folder home tidak boleh dihapus")
                val target = scope.resolve(rel)
                if (backend.stat(target) == null) throw FsException(404, "Tidak ditemukan: $rel")
                backend.deleteRecursive(target)
                sendJson(output, 200, mapOf("ok" to true, "path" to scope.normalizeRel(rel)))
            }
            else -> sendJson(output, 404, errorBody("Endpoint tidak ditemukan"))
        }
    }

    private fun parentRel(rel: String): String {
        val normalized = scope.normalizeRel(rel)
        val idx = normalized.lastIndexOf('/')
        return if (idx < 0) "" else normalized.substring(0, idx)
    }

    private fun joinRel(parent: String, name: String): String {
        val normalizedParent = scope.normalizeRel(parent)
        return if (normalizedParent.isEmpty()) name else "$normalizedParent/$name"
    }

    private fun requireDirectory(dir: File, rel: String) {
        val entry = backend.stat(dir) ?: throw FsException(404, "Folder tidak ditemukan: $rel")
        if (!entry.isDirectory) throw FsException(400, "Bukan folder: $rel")
    }

    private fun infoMap(): Map<String, Any?> {
        if (!scope.homeExists()) {
            throw FsException(503, "Folder home rootfs belum ada. Pasang rootfs DevBox dulu.")
        }
        return mapOf(
            "home" to "home/coder",
            "maxUploadBytes" to MAX_UPLOAD_BYTES,
            "maxTextBytes" to MAX_TEXT_BYTES,
            "mcpEndpoint" to "/mcp"
        )
    }

    private fun entryMap(rel: String, entry: FsEntry): Map<String, Any?> = mapOf(
        "name" to entry.name,
        "path" to joinRel(rel, entry.name),
        "isDirectory" to entry.isDirectory,
        "isSymlink" to entry.isSymlink,
        "size" to entry.size,
        "modifiedMs" to entry.modifiedMs
    )

    private fun listMap(rel: String): Map<String, Any?> {
        val dir = scope.resolve(rel)
        requireDirectory(dir, rel)
        val entries = backend.list(dir)
            .sortedWith(compareByDescending<FsEntry> { it.isDirectory }.thenBy { it.name.lowercase() })
        val truncated = entries.size > MAX_LIST_ENTRIES
        return mapOf(
            "path" to scope.normalizeRel(rel),
            "entries" to entries.take(MAX_LIST_ENTRIES).map { entryMap(rel, it) },
            "truncated" to truncated
        )
    }

    private fun handleDownload(request: Request, output: OutputStream) {
        val rel = request.query["path"] ?: throw FsException(400, "path wajib diisi")
        val target = scope.resolve(rel)
        val entry = backend.stat(target) ?: throw FsException(404, "Tidak ditemukan: $rel")
        if (entry.isDirectory) throw FsException(400, "Folder tidak bisa diunduh, pilih file")
        val safeName = entry.name.replace("\"", "").replace("\r", "").replace("\n", "")
        val encodedName = java.net.URLEncoder.encode(entry.name, Charsets.UTF_8.name())
            .replace("+", "%20")
        val head = StringBuilder()
        head.append("HTTP/1.1 200 OK\r\n")
        head.append("Content-Type: application/octet-stream\r\n")
        head.append("Content-Length: ${entry.size}\r\n")
        head.append("Content-Disposition: attachment; filename=\"$safeName\"; filename*=UTF-8''$encodedName\r\n")
        head.append("Connection: close\r\n")
        head.append("X-Content-Type-Options: nosniff\r\n")
        head.append("Cache-Control: no-store\r\n")
        head.append("\r\n")
        output.write(head.toString().toByteArray(Charsets.ISO_8859_1))
        backend.openRead(target).use { input ->
            val buffer = ByteArray(64 * 1024)
            var sent = 0L
            while (sent < entry.size) {
                val read = input.read(buffer, 0, minOf(buffer.size.toLong(), entry.size - sent).toInt())
                if (read < 0) break
                output.write(buffer, 0, read)
                sent += read
            }
        }
    }

    private fun handleUpload(request: Request, output: OutputStream) {
        val rel = request.query["path"].orEmpty()
        val overwrite = request.query["overwrite"] == "1"
        val dir = scope.resolve(rel)
        requireDirectory(dir, rel)
        val contentType = request.header("content-type").orEmpty()
        val boundary = contentType.substringAfter("boundary=", "").trim().trim('"')
        if (!contentType.startsWith("multipart/form-data") || boundary.isEmpty()) {
            throw FsException(400, "Upload harus multipart/form-data")
        }
        if (request.contentLength > MAX_UPLOAD_BYTES + 1024 * 1024) {
            throw FsException(413, "Upload melebihi batas ${MAX_UPLOAD_BYTES / (1024 * 1024)} MB")
        }
        stagingDir.mkdirs()
        val staging = File(stagingDir, "upload-" + TokenAuth.generateSessionId().take(16) + ".tmp")
        try {
            // Body disimpan ke staging dulu agar parsing multipart tidak
            // menahan seluruh file di memori.
            FileOutputStream(staging).use { fileOut ->
                val buffer = ByteArray(64 * 1024)
                var remaining = request.contentLength
                while (remaining > 0) {
                    val read = request.bodyStream.read(
                        buffer, 0, minOf(buffer.size.toLong(), remaining).toInt()
                    )
                    if (read < 0) throw FsException(400, "Body upload terpotong")
                    fileOut.write(buffer, 0, read)
                    remaining -= read
                }
            }
            val part = extractFilePart(staging, boundary)
                ?: throw FsException(400, "Part file tidak ditemukan di multipart")
            val fileName = scope.sanitizeName(File(part.fileName).name)
            val dest = File(dir, fileName)
            scope.resolve(joinRel(rel, fileName))
            if (!overwrite && backend.stat(dest) != null) {
                throw FsException(409, "Sudah ada: $fileName (kirim overwrite=1 untuk menimpa)")
            }
            RandomAccessFile(staging, "r").use { raf ->
                val partStream = RangeInputStream(raf, part.contentStart, part.contentLength)
                val written = backend.writeFile(dest, partStream, MAX_UPLOAD_BYTES)
                sendJson(
                    output, 201,
                    mapOf("ok" to true, "path" to joinRel(rel, fileName), "size" to written)
                )
            }
        } finally {
            staging.delete()
        }
    }

    private class FilePart(val fileName: String, val contentStart: Long, val contentLength: Long)

    private class RangeInputStream(
        private val raf: RandomAccessFile,
        start: Long,
        private val length: Long
    ) : InputStream() {
        private var position = 0L

        init {
            raf.seek(start)
        }

        override fun read(): Int {
            if (position >= length) return -1
            val value = raf.read()
            if (value >= 0) position++
            return value
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (position >= length) return -1
            val toRead = minOf(len.toLong(), length - position).toInt()
            val read = raf.read(b, off, toRead)
            if (read > 0) position += read
            return read
        }
    }

    /**
     * Cari part multipart pertama yang punya filename. Mengembalikan range
     * byte kontennya di file staging; pencarian boundary per-chunk agar
     * file 100 MB tidak dimuat ke memori.
     */
    private fun extractFilePart(staging: File, boundary: String): FilePart? {
        RandomAccessFile(staging, "r").use { raf ->
            val boundaryBytes = ("--$boundary").toByteArray(Charsets.ISO_8859_1)
            val endMarker = ("\r\n--$boundary").toByteArray(Charsets.ISO_8859_1)
            var searchFrom = 0L
            while (true) {
                val boundaryIndex = findInFile(raf, boundaryBytes, searchFrom)
                if (boundaryIndex < 0) return null
                var cursor = boundaryIndex + boundaryBytes.size
                val after = readRange(raf, cursor, 2)
                // Akhir multipart: --boundary--
                if (after.size == 2 && after[0] == '-'.code.toByte() &&
                    after[1] == '-'.code.toByte()
                ) {
                    return null
                }
                // Lewati CRLF setelah boundary.
                if (after.isNotEmpty() && after[0] == '\r'.code.toByte()) cursor += 2
                else if (after.isNotEmpty() && after[0] == '\n'.code.toByte()) cursor += 1
                val headerEnd = findInFile(
                    raf, "\r\n\r\n".toByteArray(Charsets.ISO_8859_1), cursor
                )
                if (headerEnd < 0 || headerEnd - cursor > 16 * 1024) return null
                val partHeaders = String(
                    readRange(raf, cursor, (headerEnd - cursor).toInt()),
                    Charsets.ISO_8859_1
                )
                val contentStart = headerEnd + 4
                val contentEnd = findInFile(raf, endMarker, contentStart)
                if (contentEnd < 0) return null
                val fileName = parseDispositionFileName(partHeaders)
                if (fileName != null) {
                    return FilePart(fileName, contentStart, contentEnd - contentStart)
                }
                searchFrom = contentEnd + 2
            }
        }
    }

    private fun readRange(raf: RandomAccessFile, start: Long, length: Int): ByteArray {
        if (start >= raf.length()) return ByteArray(0)
        val toRead = minOf(length.toLong(), raf.length() - start).toInt()
        val buffer = ByteArray(toRead)
        raf.seek(start)
        raf.readFully(buffer)
        return buffer
    }

    /** Cari needle di file mulai offset from, chunk 64 KB dengan overlap. */
    private fun findInFile(raf: RandomAccessFile, needle: ByteArray, from: Long): Long {
        if (needle.isEmpty()) return -1
        val fileLength = raf.length()
        var chunkStart = maxOf(0L, from)
        val overlap = needle.size - 1
        while (chunkStart < fileLength) {
            val chunkSize = minOf(64L * 1024, fileLength - chunkStart).toInt()
            val chunk = readRange(raf, chunkStart, chunkSize)
            val index = indexOf(chunk, needle, 0)
            if (index >= 0) return chunkStart + index
            if (chunkSize <= overlap) return -1
            chunkStart += chunkSize - overlap
        }
        return -1
    }

    private fun parseDispositionFileName(partHeaders: String): String? {
        for (line in partHeaders.split("\r\n")) {
            if (!line.lowercase().startsWith("content-disposition:")) continue
            val marker = "filename="
            val idx = line.lowercase().indexOf(marker)
            if (idx < 0) return null
            var value = line.substring(idx + marker.length).trim()
            if (value.startsWith("\"")) {
                val endQuote = value.indexOf('"', 1)
                if (endQuote < 0) return null
                value = value.substring(1, endQuote)
            } else {
                value = value.substringBefore(';').trim()
            }
            // Browser lama bisa mengirim path Windows penuh; ambil namanya saja.
            val base = value.replace('\\', '/').substringAfterLast('/')
            return base.ifEmpty { null }
        }
        return null
    }

    private fun indexOf(haystack: ByteArray, needle: ByteArray, from: Int): Int {
        if (needle.isEmpty() || haystack.size < needle.size) return -1
        var i = maxOf(0, from)
        val limit = haystack.size - needle.size
        while (i <= limit) {
            var j = 0
            while (j < needle.size && haystack[i + j] == needle[j]) j++
            if (j == needle.size) return i
            i++
        }
        return -1
    }

    // ---------------------------------------------------------------- MCP

    private fun handleMcp(request: Request, output: OutputStream) {
        if (request.method != "POST") {
            sendJson(output, 405, errorBody("MCP hanya menerima POST JSON-RPC"))
            return
        }
        requireAuth(request)
        val bytes = readBody(request, MAX_JSON_BODY_BYTES)
        val parsed = try {
            JsonMini.parse(String(bytes, Charsets.UTF_8))
        } catch (e: JsonMini.ParseException) {
            sendJson(output, 200, rpcError(null, -32700, "Parse error: ${e.message}"))
            return
        }
        @Suppress("UNCHECKED_CAST")
        val rpc = parsed as? Map<String, Any?>
        if (rpc == null) {
            sendJson(output, 200, rpcError(null, -32600, "Request harus objek JSON-RPC"))
            return
        }
        val id = rpc["id"]
        val method = rpc["method"] as? String
        if (method == null) {
            sendJson(output, 200, rpcError(id, -32600, "method wajib diisi"))
            return
        }
        @Suppress("UNCHECKED_CAST")
        val params = rpc["params"] as? Map<String, Any?> ?: emptyMap()
        when {
            method.startsWith("notifications/") -> {
                sendRaw(output, 202, "application/json; charset=utf-8", ByteArray(0))
            }
            method == "initialize" -> {
                val clientVersion = params["protocolVersion"] as? String
                sendJson(
                    output, 200,
                    rpcResult(
                        id, mapOf(
                            "protocolVersion" to (clientVersion ?: PROTOCOL_VERSION),
                            "capabilities" to mapOf("tools" to emptyMap<String, Any?>()),
                            "serverInfo" to mapOf("name" to "devbox-file-manager", "version" to "1.2.43"),
                            "instructions" to "File manager home/coder DevBox. Path selalu relatif terhadap home. " +
                                "file_read/file_write hanya teks maks ${MAX_TEXT_BYTES / 1024} KB; file biner/besar lewat download web."
                        )
                    )
                )
            }
            method == "ping" -> sendJson(output, 200, rpcResult(id, emptyMap()))
            method == "tools/list" -> sendJson(
                output, 200, rpcResult(id, mapOf("tools" to mcpTools()))
            )
            method == "tools/call" -> {
                val name = params["name"] as? String
                @Suppress("UNCHECKED_CAST")
                val arguments = params["arguments"] as? Map<String, Any?> ?: emptyMap()
                if (name == null) {
                    sendJson(output, 200, rpcError(id, -32602, "params.name wajib diisi"))
                    return
                }
                try {
                    val resultText = callMcpTool(name, arguments)
                    sendJson(
                        output, 200,
                        rpcResult(
                            id, mapOf(
                                "content" to listOf(mapOf("type" to "text", "text" to resultText)),
                                "isError" to false
                            )
                        )
                    )
                } catch (e: FsException) {
                    sendJson(
                        output, 200,
                        rpcResult(
                            id, mapOf(
                                "content" to listOf(
                                    mapOf("type" to "text", "text" to (e.message ?: "Error"))
                                ),
                                "isError" to true
                            )
                        )
                    )
                }
            }
            else -> sendJson(output, 200, rpcError(id, -32601, "Method tidak dikenal: $method"))
        }
    }

    private fun rpcResult(id: Any?, result: Map<String, Any?>): Map<String, Any?> = mapOf(
        "jsonrpc" to "2.0", "id" to id, "result" to result
    )

    private fun rpcError(id: Any?, code: Int, message: String): Map<String, Any?> = mapOf(
        "jsonrpc" to "2.0", "id" to id,
        "error" to mapOf("code" to code, "message" to message)
    )

    private fun mcpTools(): List<Map<String, Any?>> {
        fun tool(
            name: String,
            description: String,
            properties: Map<String, Any?>,
            required: List<String>
        ): Map<String, Any?> = mapOf(
            "name" to name,
            "description" to description,
            "inputSchema" to mapOf(
                "type" to "object",
                "properties" to properties,
                "required" to required
            )
        )
        val pathProp = mapOf(
            "type" to "string",
            "description" to "Path relatif terhadap home/coder, contoh: projects/app/main.kt. Kosong = home."
        )
        return listOf(
            tool(
                "file_info",
                "Info cakupan file manager dan batas ukuran.",
                emptyMap(), emptyList()
            ),
            tool(
                "file_list",
                "Daftar isi folder di home/coder.",
                mapOf("path" to pathProp), emptyList()
            ),
            tool(
                "file_stat",
                "Metadata satu file/folder (tipe, ukuran, waktu ubah).",
                mapOf("path" to pathProp), listOf("path")
            ),
            tool(
                "file_read",
                "Baca file teks UTF-8 maks ${MAX_TEXT_BYTES / 1024} KB. File biner/besar ditolak, gunakan download web.",
                mapOf("path" to pathProp), listOf("path")
            ),
            tool(
                "file_write",
                "Tulis/timpa file teks UTF-8 maks ${MAX_TEXT_BYTES / 1024} KB. Folder induk harus sudah ada.",
                mapOf(
                    "path" to pathProp,
                    "content" to mapOf("type" to "string", "description" to "Isi teks file")
                ),
                listOf("path", "content")
            ),
            tool(
                "file_mkdir",
                "Buat folder baru di dalam home/coder.",
                mapOf("path" to pathProp), listOf("path")
            ),
            tool(
                "file_rename",
                "Rename file/folder (nama baru tanpa slash, folder sama).",
                mapOf(
                    "path" to pathProp,
                    "newName" to mapOf("type" to "string", "description" to "Nama baru")
                ),
                listOf("path", "newName")
            ),
            tool(
                "file_delete",
                "Hapus file atau folder beserta isinya. Folder home tidak bisa dihapus.",
                mapOf("path" to pathProp), listOf("path")
            )
        )
    }

    private fun callMcpTool(name: String, args: Map<String, Any?>): String {
        fun argPath(): String = args["path"] as? String ?: ""
        return when (name) {
            "file_info" -> JsonMini.stringify(infoMap())
            "file_list" -> JsonMini.stringify(listMap(argPath()))
            "file_stat" -> {
                val rel = argPath()
                if (scope.normalizeRel(rel).isEmpty()) {
                    JsonMini.stringify(
                        mapOf(
                            "name" to "coder", "path" to "", "isDirectory" to true,
                            "isSymlink" to false, "size" to 0L, "modifiedMs" to 0L
                        )
                    )
                } else {
                    val target = scope.resolve(rel)
                    val entry = backend.stat(target)
                        ?: throw FsException(404, "Tidak ditemukan: $rel")
                    JsonMini.stringify(entryMap(parentRel(rel), entry))
                }
            }
            "file_read" -> {
                val rel = argPath()
                val target = scope.resolve(rel)
                val entry = backend.stat(target)
                    ?: throw FsException(404, "Tidak ditemukan: $rel")
                if (entry.isDirectory) throw FsException(400, "Itu folder, gunakan file_list")
                if (entry.size > MAX_TEXT_BYTES) {
                    throw FsException(
                        413,
                        "File ${entry.size} byte melebihi batas baca teks ${MAX_TEXT_BYTES / 1024} KB. " +
                            "Unduh lewat web UI file manager."
                    )
                }
                val bytes = backend.openRead(target).use { input ->
                    val out = ByteArrayOutputStream()
                    val buffer = ByteArray(16 * 1024)
                    var total = 0L
                    while (true) {
                        val read = input.read(buffer)
                        if (read < 0) break
                        total += read
                        if (total > MAX_TEXT_BYTES) {
                            throw FsException(413, "File melebihi batas baca teks ${MAX_TEXT_BYTES / 1024} KB")
                        }
                        out.write(buffer, 0, read)
                    }
                    out.toByteArray()
                }
                if (bytes.any { it == 0.toByte() }) {
                    throw FsException(415, "File biner tidak bisa dibaca sebagai teks. Unduh lewat web UI.")
                }
                try {
                    Charsets.UTF_8.newDecoder()
                        .onMalformedInput(CodingErrorAction.REPORT)
                        .onUnmappableCharacter(CodingErrorAction.REPORT)
                        .decode(ByteBuffer.wrap(bytes)).toString()
                } catch (_: Exception) {
                    throw FsException(415, "File bukan teks UTF-8 valid. Unduh lewat web UI.")
                }
            }
            "file_write" -> {
                val rel = argPath()
                if (scope.normalizeRel(rel).isEmpty()) throw FsException(400, "path file wajib diisi")
                val content = args["content"] as? String
                    ?: throw FsException(400, "content wajib diisi")
                val bytes = content.toByteArray(Charsets.UTF_8)
                if (bytes.size > MAX_TEXT_BYTES) {
                    throw FsException(413, "Konten melebihi batas tulis teks ${MAX_TEXT_BYTES / 1024} KB")
                }
                val target = scope.resolve(rel)
                val parent = target.parentFile ?: throw FsException(400, "Path tidak valid")
                requireDirectory(parent, parentRel(rel))
                val existing = backend.stat(target)
                if (existing != null && existing.isDirectory) {
                    throw FsException(400, "Path itu folder, tidak bisa ditimpa file")
                }
                val written = backend.writeFile(
                    target, ByteArrayInputStream(bytes), MAX_TEXT_BYTES
                )
                JsonMini.stringify(mapOf("ok" to true, "path" to scope.normalizeRel(rel), "size" to written))
            }
            "file_mkdir" -> {
                val rel = argPath()
                if (scope.normalizeRel(rel).isEmpty()) throw FsException(400, "path folder wajib diisi")
                val target = scope.resolve(rel)
                val parent = target.parentFile ?: throw FsException(400, "Path tidak valid")
                requireDirectory(parent, parentRel(rel))
                if (backend.stat(target) != null) throw FsException(409, "Sudah ada: $rel")
                backend.mkdir(target)
                JsonMini.stringify(mapOf("ok" to true, "path" to scope.normalizeRel(rel)))
            }
            "file_rename" -> {
                val rel = argPath()
                if (scope.normalizeRel(rel).isEmpty()) throw FsException(403, "Folder home tidak boleh di-rename")
                val newName = scope.sanitizeName(args["newName"] as? String ?: "")
                val source = scope.resolve(rel)
                if (backend.stat(source) == null) throw FsException(404, "Tidak ditemukan: $rel")
                val parent = source.parentFile ?: throw FsException(400, "Path tidak valid")
                scope.resolve(joinRel(parentRel(rel), newName))
                val target = File(parent, newName)
                if (backend.stat(target) != null) throw FsException(409, "Sudah ada: $newName")
                backend.rename(source, target)
                JsonMini.stringify(mapOf("ok" to true, "path" to joinRel(parentRel(rel), newName)))
            }
            "file_delete" -> {
                val rel = argPath()
                if (scope.normalizeRel(rel).isEmpty()) throw FsException(403, "Folder home tidak boleh dihapus")
                val target = scope.resolve(rel)
                if (backend.stat(target) == null) throw FsException(404, "Tidak ditemukan: $rel")
                backend.deleteRecursive(target)
                JsonMini.stringify(mapOf("ok" to true, "path" to scope.normalizeRel(rel)))
            }
            else -> throw FsException(404, "Tool tidak dikenal: $name")
        }
    }
}
