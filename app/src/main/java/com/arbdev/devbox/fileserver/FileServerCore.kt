package com.arbdev.devbox.fileserver

import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64

/**
 * Inti file manager DevBox: pagar cakupan folder, token, dan abstraksi
 * backend file. File ini murni JVM (tanpa API Android) supaya logikanya
 * bisa diuji di host.
 *
 * Cakupan: hanya home rootfs aktif (<rootfs>/home/coder). Semua path dari
 * klien adalah path relatif; path absolut ditolak. Guard memakai canonical
 * path sehingga symlink yang keluar cakupan (di tengah path maupun target
 * akhir) ditolak.
 */

class FsException(val httpCode: Int, message: String) : Exception(message)

data class FsEntry(
    val name: String,
    val isDirectory: Boolean,
    val isSymlink: Boolean,
    val size: Long,
    val modifiedMs: Long
)

/**
 * Operasi file di dalam cakupan home. Dua implementasi:
 * - [DirectFileBackend]: java.io langsung (flavor noroot, rootfs di
 *   filesDir milik app).
 * - RootShellFileBackend: lewat proses `su` (flavor root, rootfs di
 *   /data/local yang tidak bisa diakses uid app karena SELinux/izin).
 */
interface FileBackend {
    /** Canonical path (symlink ter-resolve) atau null bila tidak bisa. */
    fun canonicalPath(path: File): String?

    /** Metadata entri, null bila tidak ada. isDirectory mengikuti target symlink. */
    fun stat(path: File): FsEntry?

    fun list(dir: File): List<FsEntry>

    fun openRead(path: File): InputStream

    /** Tulis atomik via file sementara di folder yang sama. Mengembalikan byte tertulis. */
    fun writeFile(dest: File, input: InputStream, maxBytes: Long): Long

    fun mkdir(path: File)
    fun rename(from: File, to: File)
    fun deleteRecursive(path: File)
}

/** Pertahanan lapis kedua: backend hanya mau menyentuh path di bawah home. */
abstract class ScopedBackend(protected val home: File) : FileBackend {
    protected fun assertInScope(path: File) {
        val homePath = home.absolutePath.trimEnd('/')
        val target = path.absolutePath
        if (target != homePath && !target.startsWith("$homePath/")) {
            throw FsException(403, "Path di luar cakupan home")
        }
    }
}

class DirectFileBackend(home: File) : ScopedBackend(home) {

    override fun canonicalPath(path: File): String? = try {
        path.canonicalPath
    } catch (_: IOException) {
        null
    }

    override fun stat(path: File): FsEntry? {
        assertInScope(path)
        if (!Files.exists(path.toPath(), LinkOption.NOFOLLOW_LINKS)) return null
        val isSymlink = Files.isSymbolicLink(path.toPath())
        val isDir = path.isDirectory // mengikuti symlink
        return FsEntry(
            name = path.name,
            isDirectory = isDir,
            isSymlink = isSymlink,
            size = if (isDir) 0L else path.length(),
            modifiedMs = path.lastModified()
        )
    }

    override fun list(dir: File): List<FsEntry> {
        assertInScope(dir)
        val children = dir.listFiles()
            ?: throw FsException(403, "Folder tidak bisa dibaca: ${dir.name}")
        return children.mapNotNull { child ->
            try {
                stat(child)
            } catch (_: Exception) {
                null
            }
        }
    }

    override fun openRead(path: File): InputStream {
        assertInScope(path)
        return FileInputStream(path)
    }

    override fun writeFile(dest: File, input: InputStream, maxBytes: Long): Long {
        assertInScope(dest)
        val parent = dest.parentFile ?: throw FsException(400, "Path tujuan tidak valid")
        val tmp = File(parent, ".devbox-upload-" + randomSuffix())
        var total = 0L
        try {
            FileOutputStream(tmp).use { out ->
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    total += read
                    if (total > maxBytes) {
                        throw FsException(413, "Ukuran file melebihi batas ${maxBytes / (1024 * 1024)} MB")
                    }
                    out.write(buffer, 0, read)
                }
                out.flush()
            }
            try {
                Files.move(
                    tmp.toPath(), dest.toPath(),
                    StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE
                )
            } catch (_: Exception) {
                Files.move(tmp.toPath(), dest.toPath(), StandardCopyOption.REPLACE_EXISTING)
            }
            return total
        } catch (e: Exception) {
            tmp.delete()
            throw e
        }
    }

    override fun mkdir(path: File) {
        assertInScope(path)
        if (!path.mkdir()) throw FsException(409, "Folder tidak bisa dibuat: ${path.name}")
    }

    override fun rename(from: File, to: File) {
        assertInScope(from)
        assertInScope(to)
        if (!from.renameTo(to)) throw FsException(409, "Rename gagal: ${from.name}")
    }

    override fun deleteRecursive(path: File) {
        assertInScope(path)
        if (path.absolutePath == home.absolutePath) {
            throw FsException(403, "Folder home tidak boleh dihapus")
        }
        // walkBottomUp tidak mengikuti symlink ke folder (Files.walk tanpa
        // FOLLOW_LINKS memperlakukan symlink sebagai file), jadi target
        // symlink di luar cakupan tidak ikut terhapus.
        val ok = path.walkBottomUp().all { it.delete() || !it.exists() }
        if (!ok) throw FsException(500, "Hapus gagal: ${path.name}")
    }

    private fun randomSuffix(): String {
        val bytes = ByteArray(8)
        SecureRandom().nextBytes(bytes)
        return bytes.joinToString("") { "%02x".format(it) }
    }
}

/**
 * Guard path relatif klien -> File di dalam home.
 * Menolak: path absolut, segmen ".." / "." / kosong di tengah, NUL, dan
 * hasil canonical yang keluar dari canonical home (symlink keluar).
 */
class HomeScope(val home: File, private val backend: FileBackend) {

    @Volatile
    private var cachedHomeCanonical: String? = null

    fun homeCanonical(): String {
        cachedHomeCanonical?.let { return it }
        val resolved = backend.canonicalPath(home)
            ?: throw FsException(503, "Folder home rootfs tidak ditemukan: ${home.absolutePath}")
        cachedHomeCanonical = resolved
        return resolved
    }

    fun homeExists(): Boolean {
        val entry = try {
            backend.stat(home)
        } catch (_: Exception) {
            null
        }
        return entry != null && entry.isDirectory
    }

    /** Normalisasi path relatif: "" untuk home, tanpa slash di ujung. */
    fun normalizeRel(rel: String): String {
        if (rel.contains('\u0000')) throw FsException(400, "Path mengandung NUL")
        val trimmed = rel.trim().trim('/')
        if (trimmed.isEmpty()) return ""
        if (trimmed.startsWith("/") || trimmed.contains("://")) {
            throw FsException(400, "Path absolut tidak diterima")
        }
        val segments = trimmed.split('/')
        for (segment in segments) {
            if (segment.isEmpty() || segment == "." || segment == "..") {
                throw FsException(400, "Segmen path tidak valid: '$segment'")
            }
        }
        return segments.joinToString("/")
    }

    /**
     * Resolve path relatif menjadi File yang terbukti di dalam home.
     * Untuk target yang belum ada (upload/mkdir/rename), ancestor terdekat
     * yang ada di-canonical-check, lalu sisa segmen (sudah bersih dari
     * "..") ditempelkan.
     */
    fun resolve(rel: String): File {
        val normalized = normalizeRel(rel)
        val homeCanon = homeCanonical()
        if (normalized.isEmpty()) return home
        val target = File(home, normalized)
        // Cari ancestor terdekat yang ada, termasuk target itu sendiri.
        var existing: File? = target
        val missingSegments = ArrayDeque<String>()
        while (existing != null && backend.stat(existing) == null) {
            missingSegments.addFirst(existing.name)
            existing = existing.parentFile
            if (existing != null && existing.absolutePath.length < home.absolutePath.length) {
                throw FsException(403, "Path di luar cakupan home")
            }
        }
        val base = existing ?: throw FsException(403, "Path di luar cakupan home")
        val baseCanon = backend.canonicalPath(base)
            ?: throw FsException(403, "Path tidak bisa diverifikasi")
        if (baseCanon != homeCanon && !baseCanon.startsWith("$homeCanon/")) {
            throw FsException(403, "Path keluar dari cakupan home (symlink ditolak)")
        }
        // File hasil dibangun dari base asli + segmen bersih agar backend
        // tetap bekerja pada path nyata, bukan canonical yang mungkin
        // melewati symlink di dalam cakupan.
        var result = base
        for (segment in missingSegments) {
            result = File(result, segment)
        }
        return result
    }

    /** Nama file tunggal yang aman untuk mkdir/rename/upload. */
    fun sanitizeName(rawName: String): String {
        val name = rawName.trim()
        if (name.isEmpty()) throw FsException(400, "Nama kosong")
        if (name == "." || name == "..") throw FsException(400, "Nama tidak valid: $name")
        if (name.contains('/') || name.contains('\u0000')) {
            throw FsException(400, "Nama mengandung karakter terlarang")
        }
        if (name.toByteArray(Charsets.UTF_8).size > 255) {
            throw FsException(400, "Nama terlalu panjang (maks 255 byte)")
        }
        return name
    }
}

object TokenAuth {
    private val secureRandom = SecureRandom()

    /** Token 32 byte acak, base64url tanpa padding (43 karakter). */
    fun generateToken(): String {
        val bytes = ByteArray(32)
        secureRandom.nextBytes(bytes)
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
    }

    fun generateSessionId(): String {
        val bytes = ByteArray(32)
        secureRandom.nextBytes(bytes)
        return bytes.joinToString("") { "%02x".format(it) }
    }

    /** Perbandingan constant-time; panjang berbeda langsung false. */
    fun constantTimeEquals(a: String, b: String): Boolean {
        val aBytes = a.toByteArray(Charsets.UTF_8)
        val bBytes = b.toByteArray(Charsets.UTF_8)
        return MessageDigest.isEqual(aBytes, bBytes)
    }
}
