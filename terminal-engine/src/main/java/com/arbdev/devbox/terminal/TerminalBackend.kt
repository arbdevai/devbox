package com.arbdev.devbox.terminal

import java.io.InputStream
import java.io.OutputStream

/**
 * Handle PTY minimal yang dilihat engine terminal.
 * Engine hanya butuh stream output (dibaca ke TerminalGridBuffer),
 * stream input (tulisan keyboard/toolbar), dan Process untuk PID/cleanup.
 * Cara proses dilahirkan (chroot root / PRoot noroot) adalah urusan host app.
 */
interface PtySession {
    val process: Process
    val inputStream: InputStream
    val outputStream: OutputStream
}

/** PtySession berbasis Process JVM biasa; dipakai implementasi host. */
class ProcessPtySession(override val process: Process) : PtySession {
    override val inputStream: InputStream get() = process.inputStream
    override val outputStream: OutputStream get() = process.outputStream
}

/**
 * Batas decoupling engine terminal <-> host app (DevBox).
 *
 * Engine (:terminal-engine) tidak mengenal ChrootManager, FlavorConfig,
 * DevBoxApplication, atau AppLogger. Semua kebutuhan host masuk lewat
 * interface ini dan dipasang sekali oleh app lewat
 * [TerminalSessionManager.installBackend] sebelum sesi pertama dibuat.
 *
 * Catatan perilaku yang TIDAK boleh berubah:
 * - Ctrl+C toolbar hanya menulis byte 0x03 ke PTY (lihat
 *   NativeTerminalSession.cancelActiveProcess). [interrupt] ada untuk
 *   kelengkapan interface dan TIDAK dipanggil engine di jalur Ctrl+C;
 *   mengirim SIGINT paralel akan balapan dengan shutdown bersih TUI.
 */
interface TerminalBackend {
    /** Nama backend untuk log, mis. flavor host ("root"/"noroot"). */
    val displayName: String

    /** Rootfs aktif host; dibaca ulang tiap akses (bisa berubah di Settings). */
    val activeRootfs: String

    /** Pastikan environment siap (sinkron, dipanggil di thread IO engine). */
    fun ensureReadySync(rootfs: String)

    /** Lahirkan proses PTY sesi baru; stream output-nya dibaca engine. */
    fun start(sessionId: String, rootfs: String, cols: Int, rows: Int): PtySession

    /** Teruskan ukuran jendela baru ke PTY sesi. */
    fun resize(sessionId: String, pty: PtySession?, cols: Int, rows: Int, rootfs: String)

    /** Matikan pohon proses sesi di dalam environment host. */
    fun terminate(sessionId: String, rootfs: String)

    /** Kirim sinyal interrupt ke sesi. TIDAK dipakai jalur Ctrl+C engine. */
    fun interrupt(sessionId: String, rootfs: String)

    /** Bersihkan sisa sesi mati di environment host. */
    suspend fun cleanupDeadSessions(activeSessionIds: List<String>, activePids: List<Long>)

    /** Callback OSC 8 / bridge: buka URL di browser host. */
    fun openUrl(url: String)

    /** Callback bridge: tampilkan notifikasi host. */
    fun notify(title: String, message: String)

    /** Salin teks OSC 52 ke clipboard sistem host. */
    fun copyToClipboard(text: String)

    /** Baca clipboard sistem host untuk permintaan OSC 52; null bila kosong/gagal. */
    fun readClipboard(): String?

    /** Getaran singkat untuk BEL (0x07). */
    fun vibrateBell()

    /** Log debug backend (mis. stderr PRoot) untuk sesi yang keluar abnormal; "" bila tidak ada. */
    fun readDebugLog(rootfs: String): String

    fun logInfo(tag: String, message: String)
    fun logWarn(tag: String, message: String)
    fun logError(tag: String, message: String, throwable: Throwable? = null)
}
