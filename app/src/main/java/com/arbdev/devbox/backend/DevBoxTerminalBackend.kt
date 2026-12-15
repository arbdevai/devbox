package com.arbdev.devbox.backend

import com.arbdev.devbox.DevBoxApplication
import com.arbdev.devbox.FlavorConfig
import com.arbdev.devbox.data.ChrootManager
import com.arbdev.devbox.terminal.ProcessPtySession
import com.arbdev.devbox.terminal.PtySession
import com.arbdev.devbox.terminal.TerminalBackend
import com.arbdev.devbox.util.AppLogger
import java.io.File

/**
 * Implementasi [TerminalBackend] host DevBox: membungkus jalur lama persis
 * (ChrootManager -> LinuxEnvironment flavor root ChrootBackend / noroot
 * PRootBackend, clipboard & vibrator via DevBoxApplication, log AppLogger).
 * Dipasang ke engine di DevBoxApplication.onCreate.
 */
object DevBoxTerminalBackend : TerminalBackend {
    override val displayName: String get() = FlavorConfig.FLAVOR_NAME
    override val activeRootfs: String get() = ChrootManager.activeRootfs

    override fun ensureReadySync(rootfs: String) {
        ChrootManager.ensureEnvironmentReadySync(rootfs)
    }

    override fun start(sessionId: String, rootfs: String, cols: Int, rows: Int): PtySession =
        ProcessPtySession(ChrootManager.startTerminalProcess(sessionId, rootfs, cols, rows))

    override fun resize(sessionId: String, pty: PtySession?, cols: Int, rows: Int, rootfs: String) {
        ChrootManager.updateTerminalWindowSize(sessionId, pty?.process, cols, rows, rootfs)
    }

    override fun terminate(sessionId: String, rootfs: String) {
        ChrootManager.terminateSession(sessionId, rootfs)
    }

    override fun interrupt(sessionId: String, rootfs: String) {
        // Hanya kelengkapan interface; engine tidak memanggil ini untuk Ctrl+C
        // (byte 0x03 saja, tanpa SIGINT paralel).
        ChrootManager.sendInterruptSignal(sessionId, rootfs)
    }

    override suspend fun cleanupDeadSessions(activeSessionIds: List<String>, activePids: List<Long>) {
        ChrootManager.cleanDeadTmpSessions(activeSessionIds, activePids)
    }

    override fun openUrl(url: String) {
        ChrootManager.openUrlInAndroidBrowser(url)
    }

    override fun notify(title: String, message: String) {
        ChrootManager.postBridgeNotification(title, message)
    }

    override fun copyToClipboard(text: String) {
        try {
            val app = DevBoxApplication.instance
            val cm = app.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as? android.content.ClipboardManager
            cm?.setPrimaryClip(android.content.ClipData.newPlainText("DevBox", text))
        } catch (_: Exception) {}
    }

    override fun readClipboard(): String? {
        return try {
            val app = DevBoxApplication.instance
            val cm = app.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as? android.content.ClipboardManager
            cm?.primaryClip?.getItemAt(0)?.text?.toString()
        } catch (_: Exception) {
            null
        }
    }

    override fun vibrateBell() {
        try {
            val app = DevBoxApplication.instance
            val vibrator = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S) {
                val vm = app.getSystemService(android.content.Context.VIBRATOR_MANAGER_SERVICE) as? android.os.VibratorManager
                vm?.defaultVibrator
            } else {
                @Suppress("DEPRECATION")
                app.getSystemService(android.content.Context.VIBRATOR_SERVICE) as? android.os.Vibrator
            }
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
                vibrator?.vibrate(android.os.VibrationEffect.createOneShot(45, android.os.VibrationEffect.DEFAULT_AMPLITUDE))
            } else {
                @Suppress("DEPRECATION")
                vibrator?.vibrate(45)
            }
        } catch (_: Exception) {}
    }

    override fun readDebugLog(rootfs: String): String {
        val debugFile = File(rootfs).parentFile?.let { File(it, "proot_debug.log") }
        return if (debugFile != null && debugFile.exists()) {
            try { debugFile.readText().trim() } catch (_: Exception) { "" }
        } else ""
    }

    override fun logInfo(tag: String, message: String) = AppLogger.i(tag, message)
    override fun logWarn(tag: String, message: String) = AppLogger.w(tag, message)
    override fun logError(tag: String, message: String, throwable: Throwable?) =
        AppLogger.e(tag, message, throwable)
}
