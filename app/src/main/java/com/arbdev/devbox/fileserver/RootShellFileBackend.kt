package com.arbdev.devbox.fileserver

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.security.SecureRandom
import java.util.Base64
import java.util.concurrent.TimeUnit

/**
 * Backend file flavor root: semua operasi lewat proses `su -c` karena
 * rootfs di /data/local tidak bisa diakses uid app (izin + SELinux),
 * sedangkan file home dimiliki user coder (1000:1000) di dalam chroot.
 *
 * Keamanan: setiap path yang masuk perintah shell dikutip single-quote
 * dengan escape standar, dan [assertInScope] memastikan path tetap di
 * bawah home sebelum perintah apa pun dijalankan. Guard canonical
 * (symlink) dilakukan HomeScope memakai [canonicalPath] dari backend ini.
 *
 * File hasil tulis di-chown ke 1000:1000 agar user coder di chroot tetap
 * pemiliknya.
 */
class RootShellFileBackend(home: File) : ScopedBackend(home) {

    companion object {
        private const val OWNER = "1000:1000"
        private const val CMD_TIMEOUT_SEC = 30L

        /** Kutip satu argumen shell: 'a'\''b' untuk a'b. */
        fun shellQuote(value: String): String =
            "'" + value.replace("'", "'\\''") + "'"
    }

    private data class ShellResult(val exitCode: Int, val stdout: String, val stderr: String)

    private fun runShell(script: String, stdin: InputStream? = null, maxStdinBytes: Long = -1): ShellResult {
        val process = ProcessBuilder("su", "-c", script)
            .redirectErrorStream(false)
            .start()
        val stdoutBuffer = ByteArrayOutputStream()
        val stderrBuffer = ByteArrayOutputStream()
        val stdoutThread = Thread {
            try {
                process.inputStream.copyTo(stdoutBuffer)
            } catch (_: IOException) {
            }
        }
        val stderrThread = Thread {
            try {
                process.errorStream.copyTo(stderrBuffer)
            } catch (_: IOException) {
            }
        }
        stdoutThread.start()
        stderrThread.start()
        var stdinError: Exception? = null
        if (stdin != null) {
            try {
                process.outputStream.use { out ->
                    val buffer = ByteArray(64 * 1024)
                    var total = 0L
                    while (true) {
                        val read = stdin.read(buffer)
                        if (read < 0) break
                        total += read
                        if (maxStdinBytes >= 0 && total > maxStdinBytes) {
                            throw FsException(
                                413,
                                "Ukuran file melebihi batas ${maxStdinBytes / (1024 * 1024)} MB"
                            )
                        }
                        out.write(buffer, 0, read)
                    }
                    out.flush()
                }
            } catch (e: Exception) {
                stdinError = e
                process.destroyForcibly()
            }
        } else {
            try {
                process.outputStream.close()
            } catch (_: IOException) {
            }
        }
        val finished = process.waitFor(CMD_TIMEOUT_SEC, TimeUnit.SECONDS)
        if (!finished) {
            process.destroyForcibly()
            throw FsException(500, "Perintah root timeout")
        }
        stdoutThread.join(2000)
        stderrThread.join(2000)
        stdinError?.let { throw it }
        return ShellResult(
            exitCode = process.exitValue(),
            stdout = stdoutBuffer.toString(Charsets.UTF_8.name()),
            stderr = stderrBuffer.toString(Charsets.UTF_8.name())
        )
    }

    private fun runChecked(script: String, stdin: InputStream? = null, maxStdinBytes: Long = -1): ShellResult {
        val result = runShell(script, stdin, maxStdinBytes)
        if (result.exitCode != 0) {
            val detail = result.stderr.trim().lineSequence().firstOrNull().orEmpty()
            throw FsException(500, "Operasi file gagal (exit ${result.exitCode}) $detail".trim())
        }
        return result
    }

    override fun canonicalPath(path: File): String? {
        // readlink -f me-resolve semua symlink; gagal bila path tidak ada.
        val result = try {
            runShell("readlink -f -- ${shellQuote(path.absolutePath)}")
        } catch (_: Exception) {
            return null
        }
        if (result.exitCode != 0) return null
        val resolved = result.stdout.trim()
        return resolved.ifEmpty { null }
    }

    override fun stat(path: File): FsEntry? {
        assertInScope(path)
        val quoted = shellQuote(path.absolutePath)
        // Format: <t> <size> <mtimeEpochSec>, t = d|f|l|o ; exit 3 = tidak ada.
        val script = """
            p=$quoted
            if [ ! -e "${'$'}p" ] && [ ! -L "${'$'}p" ]; then exit 3; fi
            if [ -L "${'$'}p" ]; then t=l; elif [ -d "${'$'}p" ]; then t=d; elif [ -f "${'$'}p" ]; then t=f; else t=o; fi
            if [ -d "${'$'}p" ]; then d=1; else d=0; fi
            s=${'$'}(stat -c %s "${'$'}p" 2>/dev/null || echo 0)
            m=${'$'}(stat -c %Y "${'$'}p" 2>/dev/null || echo 0)
            printf '%s %s %s %s\n' "${'$'}t" "${'$'}d" "${'$'}s" "${'$'}m"
        """.trimIndent()
        val result = runShell(script)
        if (result.exitCode == 3) return null
        if (result.exitCode != 0) {
            throw FsException(500, "stat gagal untuk ${path.name}")
        }
        val parts = result.stdout.trim().split(' ')
        if (parts.size < 4) throw FsException(500, "stat tidak terbaca untuk ${path.name}")
        val isDir = parts[1] == "1"
        return FsEntry(
            name = path.name,
            isDirectory = isDir,
            isSymlink = parts[0] == "l",
            size = if (isDir) 0L else parts[2].toLongOrNull() ?: 0L,
            modifiedMs = (parts[3].toLongOrNull() ?: 0L) * 1000L
        )
    }

    override fun list(dir: File): List<FsEntry> {
        assertInScope(dir)
        val quoted = shellQuote(dir.absolutePath)
        // Nama di-base64 agar nama dengan spasi/newline tetap utuh.
        // Format per baris: <t> <d> <size> <mtime> <base64-nama>
        val script = """
            d=$quoted
            [ -d "${'$'}d" ] || exit 4
            for p in "${'$'}d"/* "${'$'}d"/.[!.]* "${'$'}d"/..?*; do
              [ -e "${'$'}p" ] || [ -L "${'$'}p" ] || continue
              n=${'$'}{p##*/}
              if [ -L "${'$'}p" ]; then t=l; elif [ -d "${'$'}p" ]; then t=d; elif [ -f "${'$'}p" ]; then t=f; else t=o; fi
              if [ -d "${'$'}p" ]; then isd=1; else isd=0; fi
              s=${'$'}(stat -c %s "${'$'}p" 2>/dev/null || echo 0)
              m=${'$'}(stat -c %Y "${'$'}p" 2>/dev/null || echo 0)
              b=${'$'}(printf %s "${'$'}n" | base64 | tr -d '\n')
              printf '%s %s %s %s %s\n' "${'$'}t" "${'$'}isd" "${'$'}s" "${'$'}m" "${'$'}b"
            done
        """.trimIndent()
        val result = runShell(script)
        if (result.exitCode == 4) throw FsException(404, "Folder tidak ditemukan: ${dir.name}")
        if (result.exitCode != 0) throw FsException(500, "Folder tidak bisa dibaca: ${dir.name}")
        val entries = ArrayList<FsEntry>()
        for (line in result.stdout.lineSequence()) {
            if (line.isBlank()) continue
            val parts = line.split(' ')
            if (parts.size < 5) continue
            val name = try {
                String(Base64.getDecoder().decode(parts[4]), Charsets.UTF_8)
            } catch (_: Exception) {
                continue
            }
            val isDir = parts[1] == "1"
            entries.add(
                FsEntry(
                    name = name,
                    isDirectory = isDir,
                    isSymlink = parts[0] == "l",
                    size = if (isDir) 0L else parts[2].toLongOrNull() ?: 0L,
                    modifiedMs = (parts[3].toLongOrNull() ?: 0L) * 1000L
                )
            )
        }
        return entries
    }

    override fun openRead(path: File): InputStream {
        assertInScope(path)
        val process = ProcessBuilder("su", "-c", "cat -- ${shellQuote(path.absolutePath)}")
            .redirectErrorStream(true)
            .start()
        try {
            process.outputStream.close()
        } catch (_: IOException) {
        }
        val raw = process.inputStream
        return object : FilterInputStream(raw) {
            override fun close() {
                try {
                    super.close()
                } catch (_: IOException) {
                }
                try {
                    if (!process.waitFor(5, TimeUnit.SECONDS)) process.destroyForcibly()
                } catch (_: InterruptedException) {
                    process.destroyForcibly()
                }
            }
        }
    }

    override fun writeFile(dest: File, input: InputStream, maxBytes: Long): Long {
        assertInScope(dest)
        val parent = dest.parentFile ?: throw FsException(400, "Path tujuan tidak valid")
        val suffix = ByteArray(8).also { SecureRandom().nextBytes(it) }
            .joinToString("") { "%02x".format(it) }
        val tmp = File(parent, ".devbox-upload-$suffix")
        val script = "cat > ${shellQuote(tmp.absolutePath)}" +
            " && mv -f -- ${shellQuote(tmp.absolutePath)} ${shellQuote(dest.absolutePath)}" +
            " && chown $OWNER ${shellQuote(dest.absolutePath)}"
        var counted = 0L
        val counting = object : FilterInputStream(input) {
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                val read = super.read(b, off, len)
                if (read > 0) counted += read
                return read
            }
        }
        try {
            runChecked(script, counting, maxBytes)
        } catch (e: Exception) {
            try {
                runShell("rm -f -- ${shellQuote(tmp.absolutePath)}")
            } catch (_: Exception) {
            }
            throw e
        }
        return counted
    }

    override fun mkdir(path: File) {
        assertInScope(path)
        runChecked(
            "mkdir -- ${shellQuote(path.absolutePath)}" +
                " && chown $OWNER ${shellQuote(path.absolutePath)}"
        )
    }

    override fun rename(from: File, to: File) {
        assertInScope(from)
        assertInScope(to)
        runChecked("mv -- ${shellQuote(from.absolutePath)} ${shellQuote(to.absolutePath)}")
    }

    override fun deleteRecursive(path: File) {
        assertInScope(path)
        if (path.absolutePath == home.absolutePath) {
            throw FsException(403, "Folder home tidak boleh dihapus")
        }
        // rm -rf tidak mengikuti symlink folder di dalam pohon.
        runChecked("rm -rf -- ${shellQuote(path.absolutePath)}")
    }
}
