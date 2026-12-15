package com.arbdev.devbox.data

import android.content.Context
import com.arbdev.devbox.util.AppLogger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

data class ChrootProcessInfo(
    val pid: Int,
    val name: String,
    val sessionId: String?,
    val memoryKb: Long = 0
)

data class ChrootState(
    val isRootGranted: Boolean = false,
    val isRootfsExists: Boolean = false,
    val isMounted: Boolean = false,
    val activeProcesses: Int = 0,
    val ramAvailableMb: Long = 0,
    val swapUsedMb: Long = 0,
    val isCodeServerRunning: Boolean = false,
    val isSshRunning: Boolean = false,
    val rootfsPath: String = ChrootManager.DEFAULT_ROOTFS,
    val isSourceChrootAvailable: Boolean = false
)

object ChrootManager {
    var DEFAULT_ROOTFS = "/data/local/devbox-chroot"
    const val LEGACY_ROOTFS = "/data/local/ubuntu-chroot"
    private const val PREFS_NAME = "devbox_prefs"
    private const val KEY_ACTIVE_ROOTFS = "key_active_rootfs"

    var activeRootfs: String = DEFAULT_ROOTFS
    private var appContext: Context? = null

    fun init(context: Context) {
        appContext = context.applicationContext
        DEFAULT_ROOTFS = com.arbdev.devbox.FlavorConfig.getDefaultRootfs(context)
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val saved = prefs.getString(KEY_ACTIVE_ROOTFS, null)
        activeRootfs = if (!saved.isNullOrBlank()) {
            saved
        } else {
            DEFAULT_ROOTFS
        }
        AppLogger.i("ChrootManager", "Memuat rootfs [${com.arbdev.devbox.FlavorConfig.FLAVOR_NAME}]: $activeRootfs")
    }

    val environment: com.arbdev.devbox.backend.LinuxEnvironment
        get() = try {
            org.koin.core.context.GlobalContext.get().get()
        } catch (_: Exception) {
            object : com.arbdev.devbox.backend.LinuxEnvironment {
                override val backendType: String = com.arbdev.devbox.FlavorConfig.FLAVOR_NAME
                override val isRootBackend: Boolean = com.arbdev.devbox.FlavorConfig.IS_ROOT_FLAVOR
                override val defaultRootfsPath: String = DEFAULT_ROOTFS
                override fun init(context: Context) {}
                override suspend fun isRootAvailable(forceCheck: Boolean): Boolean = isRootBackend
                override fun startTerminalProcess(sessionId: String, targetRootfs: String, initCols: Int, initRows: Int): Process = ProcessBuilder("sh").start()
                override fun updateTerminalWindowSize(sessionId: String, proc: Process?, cols: Int, rows: Int, targetRootfs: String) {}
                override fun terminateSession(sessionId: String, targetRootfs: String) {}
                override fun sendInterruptSignal(sessionId: String, targetRootfs: String) {}
                override suspend fun getEnvironmentState(rootfs: String): ChrootState = ChrootState(isRootGranted = isRootBackend, rootfsPath = rootfs)
                override suspend fun mountAll(rootfs: String): Result<String> = Result.success("OK")
                override suspend fun unmountAll(rootfs: String): Result<String> = Result.success("OK")
                override fun killProcessesAndUnmountSync(rootfs: String): Result<String> = Result.success("OK")
                override suspend fun ensureEnvironmentReady(rootfs: String): Result<Unit> = Result.success(Unit)
                override fun ensureEnvironmentReadySync(rootfs: String): Result<Unit> = Result.success(Unit)
                override suspend fun extractRootfs(tarPath: String, targetRootfs: String, onProgress: ((Float, String) -> Unit)?, onLogLine: ((String) -> Unit)?): Result<Unit> = Result.success(Unit)
                override suspend fun runEnvironmentDiagnostics(): String = "Diagnostics Unavailable"
            }
        }

    fun startTerminalProcess(
        sessionId: String,
        targetRootfs: String,
        initCols: Int,
        initRows: Int
    ): Process {
        return environment.startTerminalProcess(sessionId, targetRootfs, initCols, initRows)
    }

    fun updateTerminalWindowSize(
        sessionId: String,
        proc: Process?,
        cols: Int,
        rows: Int,
        targetRootfs: String = activeRootfs
    ) {
        environment.updateTerminalWindowSize(sessionId, proc, cols, rows, targetRootfs)
    }

    fun terminateSession(sessionId: String, targetRootfs: String = activeRootfs) {
        environment.terminateSession(sessionId, targetRootfs)
    }

    fun sendInterruptSignal(sessionId: String, targetRootfs: String = activeRootfs) {
        environment.sendInterruptSignal(sessionId, targetRootfs)
    }

    fun setActiveRootfs(context: Context, newPath: String) {
        val trimmed = newPath.trim()
        activeRootfs = trimmed
        lastKnownState = null
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit().putString(KEY_ACTIVE_ROOTFS, trimmed).apply()
        AppLogger.i("ChrootManager", "Jalur rootfs aktif disimpan secara permanen: $trimmed")
    }

    fun openUrlInAndroidBrowser(url: String) {
        val ctx = appContext ?: return
        try {
            val intent = android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(url.trim())).apply {
                addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            ctx.startActivity(intent)
        } catch (_: Exception) {}
    }

    fun postBridgeNotification(title: String, message: String) {
        val ctx = appContext ?: return
        try {
            val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as? android.app.NotificationManager ?: return
            val channelId = "devbox_bridge_alerts"
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
                val channel = android.app.NotificationChannel(
                    channelId,
                    "DevBox Agent Notifications",
                    android.app.NotificationManager.IMPORTANCE_HIGH
                )
                nm.createNotificationChannel(channel)
            }
            val launchIntent = ctx.packageManager.getLaunchIntentForPackage(ctx.packageName)
            val pi = if (launchIntent != null) {
                android.app.PendingIntent.getActivity(
                    ctx,
                    0,
                    launchIntent,
                    android.app.PendingIntent.FLAG_UPDATE_CURRENT or android.app.PendingIntent.FLAG_IMMUTABLE
                )
            } else null

            val notif = androidx.core.app.NotificationCompat.Builder(ctx, channelId)
                .setSmallIcon(android.R.drawable.stat_notify_chat)
                .setContentTitle(title.ifBlank { "DevBox Agent" })
                .setContentText(message)
                .setStyle(androidx.core.app.NotificationCompat.BigTextStyle().bigText(message))
                .setPriority(androidx.core.app.NotificationCompat.PRIORITY_HIGH)
                .setAutoCancel(true)
                .setContentIntent(pi)
                .build()
            nm.notify((System.currentTimeMillis() and 0x7FFFFFFF).toInt(), notif)
        } catch (_: Exception) {}
    }

    // State cache agar Dashboard dapat langsung ditampilkan instan tanpa buffering saat switch tab
    @Volatile
    var lastKnownState: ChrootState? = null

    suspend fun getChrootState(rootfs: String = activeRootfs): ChrootState {
        val state = environment.getEnvironmentState(rootfs)
        lastKnownState = state
        return state
    }

    suspend fun mountAll(rootfs: String = activeRootfs): Result<String> {
        return environment.mountAll(rootfs)
    }

    suspend fun unmountAll(rootfs: String = activeRootfs): Result<String> {
        return environment.unmountAll(rootfs)
    }

    fun killDevboxProcessesAndUnmountSync(rootfs: String = activeRootfs): Result<String> {
        return environment.killProcessesAndUnmountSync(rootfs)
    }

    suspend fun killDevboxProcessesAndUnmount(rootfs: String = activeRootfs): Result<String> {
        return killDevboxProcessesAndUnmountSync(rootfs)
    }

    /**
     * Menghapus seluruh file dan sistem Linux (rootfs) untuk mengosongkan 2-5 GB memori HP.
     * Dilakukan sebelum mencopot pemasangan (uninstall) aplikasi DevBox.
     * Dilengkapi proteksi ketat agar TIDAK menyentuh atau menghapus rootfs milik Termux!
     */
    suspend fun uninstallRootfs(
        rootfs: String = activeRootfs,
        onLogLine: ((String) -> Unit)? = null
    ): Result<String> = withContext(Dispatchers.IO) {
        val script = """
            echo "=== MEMULAI PENGHAPUSAN CONTAINER DEVBOX ==="
            echo "Target: $rootfs"

            echo "[1/4] Menghentikan seluruh proses container DevBox..."
            for p in /proc/[0-9]*; do
                if [ "${'$'}(readlink "${'$'}p/root" 2>/dev/null)" = '$rootfs' ]; then
                    pid=${'$'}(basename "${'$'}p" 2>/dev/null || true)
                    echo "Menghentikan PID DevBox ${'$'}pid..."
                    kill -9 "${'$'}pid" 2>/dev/null || true
                fi
            done
            sleep 1

            # Proteksi Termux: Jangan hapus /data/local/ubuntu-chroot jika digunakan Termux
            if [ '$rootfs' = '/data/local/ubuntu-chroot' ]; then
                echo "[PROTEKSI AKTIF] Direktori ini adalah /data/local/ubuntu-chroot (Chroot Milik Termux)."
                echo "DevBox TIDAK AKAN menghapus folder sistem ini demi melindungi data Termux Anda."
                echo "Membersihkan file integrasi bridge, socket, dan log DevBox..."
                rm -rf '$rootfs/tmp/devbox-bridge' '$rootfs/tmp/devbox_latest_url' 2>/dev/null || true
                rm -rf /tmp/devbox* /data/local/tmp/devbox* 2>/dev/null || true
                if [ -d '/data/local/devbox-chroot' ]; then
                    echo "Menghapus container /data/local/devbox-chroot terpisah..."
                    rm -rf '/data/local/devbox-chroot' 2>/dev/null || true
                fi
                echo "SUCCESS_UNINSTALLED"
                echo "=== PEMBERSIHAN SELESAI (DATA TERMUX AMAN 100%) ==="
                exit 0
            fi

            echo "[2/4] Melepaskan semua mount point terkait..."
            awk -v r='$rootfs/' '${'$'}2 ~ ("^" r) {print ${'$'}2}' /proc/mounts 2>/dev/null | sort -r | while read -r m; do
                echo "Unmounting ${'$'}m..."
                umount -l "${'$'}m" 2>/dev/null || true
            done
            umount -l '$rootfs/mnt/sdcard' 2>/dev/null || true
            umount -l '$rootfs/sdcard' 2>/dev/null || true
            umount -l '$rootfs/sys' 2>/dev/null || true
            umount -l '$rootfs/proc' 2>/dev/null || true
            umount -l '$rootfs/dev/pts' 2>/dev/null || true
            umount -l '$rootfs/dev' 2>/dev/null || true
            sleep 1

            if grep -q " $rootfs/mnt/sdcard " /proc/mounts 2>/dev/null || grep -q " $rootfs/sdcard " /proc/mounts 2>/dev/null; then
                echo "PERINGATAN: Unmount storage sdcard gagal! Penghapusan dibatalkan demi keamanan data HP."
                exit 1
            fi

            if [ ! -e '$rootfs' ]; then
                echo "Direktori $rootfs tidak ditemukan (sudah bersih)."
                echo "SUCCESS_UNINSTALLED"
                exit 0
            fi

            echo "[3/4] Memberikan izin tulis penuh dan menghapus file container..."
            chmod -R 777 '$rootfs' 2>/dev/null || true

            for d in bin boot dev etc home lib lib64 media mnt opt proc root run sbin srv sys tmp usr var; do
                if [ -e '$rootfs/'"${'$'}d" ]; then
                    echo "Menghapus $rootfs/${'$'}d..."
                    rm -rf '$rootfs/'"${'$'}d" 2>&1 || true
                fi
            done

            echo "Menghapus sisa direktori induk container..."
            rm -rf '$rootfs' 2>&1 || true

            echo "[4/4] Verifikasi hasil penghapusan..."
            if [ ! -d '$rootfs' ]; then
                echo "SUCCESS_UNINSTALLED"
                echo "Pembersihan selesai tanpa sisa."
            else
                rem=${'$'}(ls -A '$rootfs' 2>/dev/null || true)
                if [ -z "${'$'}rem" ]; then
                    rmdir '$rootfs' 2>/dev/null || true
                    echo "SUCCESS_UNINSTALLED"
                    echo "Pembersihan direktori kosong berhasil."
                else
                    echo "GAGAL: Terdapat file/folder terkunci di $rootfs:"
                    echo "${'$'}rem"
                    exit 1
                fi
            fi
        """.trimIndent()

        val logOutput = StringBuilder()
        var isSuccess = false

        val exitCode = RootExecutor.executeStream(script) { line ->
            logOutput.appendLine(line)
            if (line.contains("SUCCESS_UNINSTALLED")) {
                isSuccess = true
            }
            onLogLine?.invoke(line)
        }

        if (isSuccess || exitCode == 0) {
            lastKnownState = null
            AppLogger.i("ChrootManager", "Rootfs $rootfs berhasil di-uninstall dan dibersihkan.")
            Result.success("Rootfs $rootfs berhasil dibersihkan total. Penyimpanan HP telah dibebaskan.")
        } else {
            val errLog = logOutput.toString().trim()
            val finalErr = if (errLog.isNotEmpty()) errLog else "Gagal menghapus rootfs (Exit code: $exitCode)."
            AppLogger.e("ChrootManager", finalErr)
            Result.failure(Exception(finalErr))
        }
    }

    /**
     * Membersihkan proses Antigravity CLI usang atau lock file dari crash / FC sesi sebelumnya.
     * HANYA mematikan proses milik DevBox, tidak akan pernah menyentuh antigravity di Termux!
     * Menggunakan grep -sl O(1) cepat (<30ms) tanpa loop lambat /proc.
     */
    suspend fun cleanStaleAgyLocks(
        activeSessionIds: List<String> = emptyList(),
        rootfs: String = activeRootfs
    ): Int = withContext(Dispatchers.IO) {
        if (!com.arbdev.devbox.FlavorConfig.IS_ROOT_FLAVOR) {
            try {
                val tmpDir = File(rootfs, "tmp")
                if (tmpDir.exists()) {
                    tmpDir.listFiles()?.forEach { f ->
                        if (f.name.startsWith(".devbox_active_agent") && (activeSessionIds.isEmpty() || !activeSessionIds.any { f.name.contains(it) })) {
                            f.delete()
                        }
                    }
                }
            } catch (_: Exception) {}
            return@withContext 0
        }
        val activeSidsStr = activeSessionIds.joinToString(" ")
        val script = """
            count=0
            active_sids="$activeSidsStr"
            pids=${'$'}(grep -sl "DEVBOX" /proc/[0-9]*/environ 2>/dev/null | cut -d/ -f3)

            # Cari sesi yang saat ini masih memiliki foreground TUI agy (PPID > 1)
            fg_sids=""
            for pid in ${'$'}pids; do
                [ -d "/proc/${'$'}pid" ] || continue
                [ "${'$'}(readlink "/proc/${'$'}pid/root" 2>/dev/null)" = '$rootfs' ] || continue
                comm=${'$'}(cat "/proc/${'$'}pid/comm" 2>/dev/null || true)
                if [ "${'$'}comm" = "agy" ] || [ "${'$'}comm" = "antigravity" ]; then
                    ppid=${'$'}(awk '/^PPid:/{print ${'$'}2}' "/proc/${'$'}pid/status" 2>/dev/null || echo 0)
                    if [ "${'$'}ppid" -gt 1 ] 2>/dev/null; then
                        sid=${'$'}(grep -s -a -z '^DEVBOX_SESSION_ID=' "/proc/${'$'}pid/environ" 2>/dev/null | tr -d '\0' | cut -d= -f2)
                        [ -n "${'$'}sid" ] && fg_sids="${'$'}fg_sids ${'$'}sid"
                    fi
                fi
            done

            for pid in ${'$'}pids; do
                if [ -d "/proc/${'$'}pid" ]; then
                    [ "${'$'}(readlink "/proc/${'$'}pid/root" 2>/dev/null)" = '$rootfs' ] || continue
                    comm=${'$'}(cat "/proc/${'$'}pid/comm" 2>/dev/null || true)
                    cmdline=${'$'}(tr '\0' ' ' < "/proc/${'$'}pid/cmdline" 2>/dev/null || true)
                    if [ "${'$'}comm" = "agy" ] || [ "${'$'}comm" = "antigravity" ] || [ "${'$'}{cmdline#*antigravity}" != "${'$'}cmdline" ]; then
                        sid=${'$'}(grep -s -a -z '^DEVBOX_SESSION_ID=' "/proc/${'$'}pid/environ" 2>/dev/null | tr -d '\0' | cut -d= -f2)
                        ppid=${'$'}(awk '/^PPid:/{print ${'$'}2}' "/proc/${'$'}pid/status" 2>/dev/null || echo 0)
                        should_kill=1
                        if [ -n "${'$'}active_sids" ] && [ -n "${'$'}sid" ]; then
                            case " ${'$'}active_sids " in
                                *" ${'$'}sid "*)
                                    # Jika sesi masih aktif DAN memiliki foreground agy TUI, jangan matikan kecuali user reset paksa tanpa activeSessionIds
                                    case " ${'$'}fg_sids " in
                                        *" ${'$'}sid "*) should_kill=0 ;;
                                    esac
                                    ;;
                            esac
                        fi
                        if [ "${'$'}should_kill" -eq 1 ]; then
                            kill -9 "${'$'}pid" 2>/dev/null && count=${'$'}((count + 1))
                        fi
                    fi
                fi
            done
            if [ -z "${'$'}active_sids" ]; then
                rm -f '$rootfs'/tmp/.devbox_active_agent* 2>/dev/null || true
            fi
            # Smart Auto-Clean sisa file zombie jika PID sudah tidak ada di /proc
            for pf in '$rootfs'/tmp/.devbox_pid_*; do
                [ -f "${'$'}pf" ] || continue
                cpid=${'$'}(cat "${'$'}pf" 2>/dev/null)
                csid=${'$'}(basename "${'$'}pf" | sed 's/\.devbox_pid_//')
                if [ -n "${'$'}cpid" ] && [ ! -d "/proc/${'$'}cpid" ]; then
                    rm -f "$rootfs/tmp/.devbox_pid_${'$'}csid" "$rootfs/tmp/.devbox_pts_${'$'}csid" "$rootfs/tmp/.devbox_ws_${'$'}csid" "$rootfs/tmp/.devbox_cwd_${'$'}csid" "$rootfs/tmp/.devbox_active_agent_${'$'}csid" "$rootfs/home/coder/.devbox_pts_${'$'}csid" 2>/dev/null
                fi
            done
            echo "${'$'}count"
        """.trimIndent()
        val res = RootExecutor.execute(script)
        val count = res.getOrNull()?.stdout?.trim()?.toIntOrNull() ?: 0
        if (count > 0) {
            AppLogger.i("ChrootManager", "Berhasil membersihkan $count proses agy usang milik DevBox.")
        }
        count
    }

    /**
     * Membersihkan otomatis file metadata sesi mati di /tmp/.devbox_* (Smart Auto-Clean).
     * Mencegah penumpukan file zombie, tabrakan alokasi nomor PTY Linux (/dev/pts/N),
     * dan otomatis mereap proses shell yatim piatu sisa update APK yang pipenya sudah putus.
     */
    suspend fun cleanDeadTmpSessions(
        activeSessionIds: List<String> = emptyList(),
        activePids: List<Long> = emptyList(),
        rootfs: String = activeRootfs
    ): Int = withContext(Dispatchers.IO) {
        if (!com.arbdev.devbox.FlavorConfig.IS_ROOT_FLAVOR) {
            try {
                val tmpDir = File(rootfs, "tmp")
                if (tmpDir.exists()) {
                    tmpDir.listFiles()?.forEach { f ->
                        if (f.name.startsWith(".devbox_pid_") || f.name.startsWith(".devbox_pts_") || f.name.startsWith(".devbox_ws_")) {
                            val sid = f.name.substringAfterLast("_")
                            if (!activeSessionIds.contains(sid)) {
                                f.delete()
                            }
                        }
                    }
                }
            } catch (_: Exception) {}
            return@withContext 0
        }
        val activeSidsStr = activeSessionIds.joinToString(" ")
        val activePidsStr = activePids.filter { it > 0 }.joinToString(" ")
        val script = """
            cleaned=0
            active_sids="$activeSidsStr"
            active_pids="$activePidsStr"

            for pf in '$rootfs'/tmp/.devbox_pid_*; do
                [ -f "${'$'}pf" ] || continue
                pid=${'$'}(cat "${'$'}pf" 2>/dev/null)
                sid=${'$'}(basename "${'$'}pf" | sed 's/\.devbox_pid_//')
                is_dead=0

                if [ -z "${'$'}pid" ] || [ ! -d "/proc/${'$'}pid" ]; then
                    is_dead=1
                else
                    if [ -n "${'$'}active_sids" ]; then
                        is_active_sid=0
                        for asid in ${'$'}active_sids; do
                            if [ "${'$'}asid" = "${'$'}sid" ]; then
                                is_active_sid=1
                                break
                            fi
                        done
                        if [ "${'$'}is_active_sid" -eq 0 ]; then
                            ppid=${'$'}(awk '/^PPid:/{print ${'$'}2}' "/proc/${'$'}pid/status" 2>/dev/null || echo 0)
                            if [ "${'$'}ppid" -le 1 ] || [ ! -d "/proc/${'$'}ppid" ]; then
                                kill -9 "${'$'}pid" 2>/dev/null || true
                                is_dead=1
                            else
                                is_active_pid=0
                                for ap in ${'$'}active_pids; do
                                    if [ "${'$'}ap" -eq "${'$'}ppid" ] 2>/dev/null || [ "${'$'}ap" -eq "${'$'}pid" ] 2>/dev/null; then
                                        is_active_pid=1
                                        break
                                    fi
                                done
                                if [ "${'$'}is_active_pid" -eq 0 ]; then
                                    pppid=${'$'}(awk '/^PPid:/{print ${'$'}2}' "/proc/${'$'}ppid/status" 2>/dev/null || echo 0)
                                    if [ "${'$'}pppid" -le 1 ] || [ ! -d "/proc/${'$'}pppid" ]; then
                                        kill -9 "${'$'}pid" "${'$'}ppid" 2>/dev/null || true
                                        is_dead=1
                                    fi
                                fi
                            fi
                        fi
                    fi
                fi

                if [ "${'$'}is_dead" -eq 1 ]; then
                    rm -f "$rootfs/tmp/.devbox_pid_${'$'}sid" "$rootfs/tmp/.devbox_pts_${'$'}sid" "$rootfs/tmp/.devbox_ws_${'$'}sid" "$rootfs/tmp/.devbox_cwd_${'$'}sid" "$rootfs/tmp/.devbox_active_agent_${'$'}sid" "$rootfs/home/coder/.devbox_pts_${'$'}sid" 2>/dev/null
                    cleaned=${'$'}((cleaned + 1))
                fi
            done
            for ptsf in '$rootfs'/tmp/.devbox_pts_*; do
                [ -f "${'$'}ptsf" ] || continue
                sid=${'$'}(basename "${'$'}ptsf" | sed 's/\.devbox_pts_//')
                if [ ! -f "$rootfs/tmp/.devbox_pid_${'$'}sid" ]; then
                    rm -f "${'$'}ptsf" "$rootfs/tmp/.devbox_ws_${'$'}sid" "$rootfs/tmp/.devbox_cwd_${'$'}sid" "$rootfs/tmp/.devbox_active_agent_${'$'}sid" 2>/dev/null
                fi
            done
            echo "${'$'}cleaned"
        """.trimIndent()
        val res = RootExecutor.execute(script, silent = true)
        val cleanedCount = res.getOrNull()?.stdout?.trim()?.toIntOrNull() ?: 0
        if (cleanedCount > 0) {
            AppLogger.i("ChrootManager", "Smart Auto-Clean: Berhasil membersihkan $cleanedCount sesi mati di /tmp/.")
        }
        cleanedCount
    }

    /**
     * Memindai proses di dalam chroot yang tergolong orphan / sesi usang.
     * Suatu proses dianggap orphan jika root-nya adalah chroot dan:
     * 1) DEVBOX_SESSION_ID-nya tidak terdapat di dalam daftar activeSessionIds saat ini, ATAU
     * 2) Merupakan daemon agy yatim (PPID=1) pada sesi aktif yang sudah keluar dari TUI agy.
     */
    suspend fun getOrphanChrootProcesses(
        activeSessionIds: List<String>,
        activePids: List<Long> = emptyList(),
        rootfs: String = activeRootfs
    ): List<ChrootProcessInfo> = withContext(Dispatchers.IO) {
        if (!com.arbdev.devbox.FlavorConfig.IS_ROOT_FLAVOR) {
            return@withContext emptyList()
        }
        val pidListStr = activePids.filter { it > 0 }.joinToString(" ")
        val script = """
            active_pids="$pidListStr"
            active_descendants=""
            for ap in ${'$'}active_pids; do
                for child in ${'$'}(pgrep -P ${'$'}ap 2>/dev/null); do
                    active_descendants="${'$'}active_descendants ${'$'}child"
                    for grandchild in ${'$'}(pgrep -P ${'$'}child 2>/dev/null); do
                        active_descendants="${'$'}active_descendants ${'$'}grandchild"
                    done
                done
            done

            rf='$rootfs'
            rf="${'$'}{rf%/}"
            chroot_pids=${'$'}(ls -l /proc/[0-9]*/root 2>/dev/null | grep -E " -> ${'$'}rf/?${'$'}" | awk -F'/' '{print ${'$'}3}')

            # Deteksi sesi mana saja yang masih menjalankan foreground agy (PPID > 1)
            fg_agy_sids=""
            for pid in ${'$'}chroot_pids; do
              p="/proc/${'$'}pid"
              [ -d "${'$'}p" ] || continue
              comm=${'$'}(cat "${'$'}p/comm" 2>/dev/null)
              if [ "${'$'}comm" = "agy" ] || [ "${'$'}comm" = "antigravity" ]; then
                ppid=${'$'}(awk '/^PPid:/{print ${'$'}2}' "${'$'}p/status" 2>/dev/null || echo 0)
                if [ "${'$'}ppid" -gt 1 ] 2>/dev/null; then
                  sid=${'$'}(grep -s -a -z '^DEVBOX_SESSION_ID=' "${'$'}p/environ" 2>/dev/null | tr -d '\0' | cut -d= -f2)
                  [ -n "${'$'}sid" ] && fg_agy_sids="${'$'}fg_agy_sids ${'$'}sid"
                fi
              fi
            done

            for pid in ${'$'}chroot_pids; do
              p="/proc/${'$'}pid"
              [ -d "${'$'}p" ] || continue

              # Proteksi 1: Lewati jika PID termasuk di pohon proses sesi aktif (Cek cepat O(1))
              case " ${'$'}active_pids ${'$'}active_descendants " in
                  *" ${'$'}pid "*) continue ;;
              esac

              comm=${'$'}(cat "${'$'}p/comm" 2>/dev/null)
              sid=${'$'}(grep -s -a -z '^DEVBOX_SESSION_ID=' "${'$'}p/environ" 2>/dev/null | tr -d '\0' | cut -d= -f2)
              rss=${'$'}(awk '/VmRSS/{print ${'$'}2}' "${'$'}p/status" 2>/dev/null || echo 0)
              ppid=${'$'}(awk '/^PPid:/{print ${'$'}2}' "${'$'}p/status" 2>/dev/null || echo 0)
              has_fg=0
              case " ${'$'}fg_agy_sids " in
                  *" ${'$'}sid "*) has_fg=1 ;;
              esac
              echo "${'$'}pid|${'$'}comm|${'$'}sid|${'$'}rss|${'$'}ppid|${'$'}has_fg"
            done
        """.trimIndent()

        val res = RootExecutor.execute(script)
        val lines = res.getOrNull()?.stdout?.lines().orEmpty()
        val orphans = mutableListOf<ChrootProcessInfo>()

        for (line in lines) {
            val parts = line.split("|")
            if (parts.size >= 4) {
                val pid = parts[0].toIntOrNull() ?: continue
                val comm = parts[1].trim()
                val rawSid = parts[2].trim()
                val rssKb = parts[3].toLongOrNull() ?: 0L
                val ppid = parts.getOrNull(4)?.trim()?.toIntOrNull() ?: 0
                val hasFgAgy = parts.getOrNull(5)?.trim() == "1"

                // Proteksi 2: Jika sid berisi "Binary file" atau error string, jangan anggap orphan
                if (rawSid.contains("Binary file") || rawSid.contains("matches")) {
                    continue
                }

                val sid = rawSid.takeIf { it.isNotEmpty() }
                if (sid != null) {
                    val isDeadSession = !activeSessionIds.contains(sid)
                    val isDetachedAgyDaemon = (comm == "agy" || comm == "antigravity") && ppid <= 1 && !hasFgAgy
                    if (isDeadSession || isDetachedAgyDaemon) {
                        orphans.add(ChrootProcessInfo(pid, comm, sid, rssKb))
                    }
                }
            }
        }
        orphans
    }

    /**
     * Mematikan semua proses orphan yang tertinggal di chroot dari crash/force close sebelumnya.
     * Tidak akan mematikan proses sesi aktif DevBox dan tidak akan menyentuh proses Termux!
     */
    suspend fun killOrphanChrootProcesses(
        activeSessionIds: List<String>,
        activePids: List<Long> = emptyList(),
        rootfs: String = activeRootfs
    ): Int = withContext(Dispatchers.IO) {
        val orphans = getOrphanChrootProcesses(activeSessionIds, activePids, rootfs)
        if (orphans.isEmpty()) return@withContext 0

        // Proteksi 3: Filter agar tidak ada activePids yang terbunuh
        val safeOrphans = orphans.filter { orphan ->
            !activePids.contains(orphan.pid.toLong())
        }
        if (safeOrphans.isEmpty()) return@withContext 0

        val pidsToKill = safeOrphans.map { it.pid }.joinToString(" ")
        RootExecutor.execute("kill -9 $pidsToKill 2>/dev/null || true")
        AppLogger.i("ChrootManager", "Berhasil membersihkan ${safeOrphans.size} proses orphan DevBox: $pidsToKill")
        safeOrphans.size
    }

    suspend fun toggleCodeServer(enable: Boolean, rootfs: String = activeRootfs): Result<Unit> {
        return if (enable) {
            mountAll(rootfs)
            val envPrefix = "env -i HOME=/home/coder USER=coder LOGNAME=coder SHELL=/bin/bash TERM=xterm-256color DEVBOX=1 DEVBOX_SERVICE=code-server PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin"
            val cmd = "chroot '$rootfs' /usr/bin/$envPrefix /usr/sbin/runuser -u coder -- /bin/bash -lc 'nohup code-server --auth none --bind-addr 127.0.0.1:8080 >/tmp/devbox-code-server.log 2>&1 & echo \$! > /tmp/devbox-code-server.pid'"
            RootExecutor.execute(cmd)
            Result.success(Unit)
        } else {
            val cmd = """
                pid=${'$'}(cat '$rootfs/tmp/devbox-code-server.pid' 2>/dev/null || cat /tmp/devbox-code-server.pid 2>/dev/null || true)
                if [ -n "${'$'}pid" ]; then
                    kill -9 "${'$'}pid" 2>/dev/null || true
                    rm -f '$rootfs/tmp/devbox-code-server.pid' /tmp/devbox-code-server.pid 2>/dev/null || true
                fi
                for p in /proc/[0-9]*; do
                    if grep -q 'DEVBOX_SERVICE=code-server' "${'$'}p/environ" 2>/dev/null; then
                        kill -9 "${'$'}(basename ${'$'}p)" 2>/dev/null || true
                    fi
                done
            """.trimIndent()
            RootExecutor.execute(cmd)
            Result.success(Unit)
        }
    }

    suspend fun cloneExistingChroot(
        sourceChroot: String = "/data/local/ubuntu-chroot",
        targetRootfs: String = activeRootfs
    ): Result<String> = withContext(Dispatchers.IO) {
        AppLogger.i("ChrootManager", "Memulai duplikasi sistem dari $sourceChroot ke $targetRootfs...")
        val script = """
            if [ ! -d '$sourceChroot' ] || { [ ! -x '$sourceChroot/bin/bash' ] && [ ! -x '$sourceChroot/usr/bin/bash' ]; }; then
                echo "SOURCE_NOT_FOUND: $sourceChroot tidak memiliki binary bash."
                exit 1
            fi
            echo "Unmounting mount points target lama jika ada..."
            umount -l '$targetRootfs/mnt/sdcard' 2>/dev/null || true
            umount -l '$targetRootfs/sys' 2>/dev/null || true
            umount -l '$targetRootfs/proc' 2>/dev/null || true
            umount -l '$targetRootfs/dev/pts' 2>/dev/null || true
            umount -l '$targetRootfs/dev' 2>/dev/null || true

            mkdir -p '$targetRootfs'
            cd '$sourceChroot' || exit 1
            echo "Membersihkan direktori target..."
            rm -rf '$targetRootfs/bin' '$targetRootfs/boot' '$targetRootfs/etc' '$targetRootfs/lib' '$targetRootfs/lib64' '$targetRootfs/opt' '$targetRootfs/root' '$targetRootfs/sbin' '$targetRootfs/srv' '$targetRootfs/usr' '$targetRootfs/var'
            echo "Menyalin direktori sistem Ubuntu... (ini membutuhkan waktu sekitar 15-20 detik)"
            cp -a bin boot etc lib opt root sbin srv usr var '$targetRootfs/' 2>/dev/null || true
            [ -e lib64 ] && cp -a lib64 '$targetRootfs/' 2>/dev/null || true
            mkdir -p '$targetRootfs/home/coder' '$targetRootfs/dev' '$targetRootfs/dev/pts' '$targetRootfs/proc' '$targetRootfs/sys' '$targetRootfs/mnt/sdcard' '$targetRootfs/tmp'
            # Salin tool & konfigurasi CLI penting dari home/coder sumber jika ada
            for item in .local .gemini .config .cargo .nvm .npm-global; do
                if [ -e '$sourceChroot/home/coder/'"${'$'}item" ]; then
                    cp -a '$sourceChroot/home/coder/'"${'$'}item" '$targetRootfs/home/coder/' 2>/dev/null || true
                elif [ -e '$sourceChroot/root/'"${'$'}item" ]; then
                    cp -a '$sourceChroot/root/'"${'$'}item" '$targetRootfs/home/coder/' 2>/dev/null || true
                fi
            done
            chmod 1777 '$targetRootfs/tmp' 2>/dev/null || true
            chown -R 1000:1000 '$targetRootfs/home/coder' 2>/dev/null || true
            grep -qE '^127\.0\.0\.1[[:space:]]+localhost' '$targetRootfs/etc/hosts' 2>/dev/null || echo '127.0.0.1 localhost' >> '$targetRootfs/etc/hosts' 2>/dev/null || true
            echo "nameserver 8.8.8.8" > '$targetRootfs/etc/resolv.conf' 2>/dev/null || true

            if [ -x '$targetRootfs/bin/bash' ] || [ -x '$targetRootfs/usr/bin/bash' ] || [ -x '$targetRootfs/bin/sh' ]; then
                echo "CLONE_SUCCESS"
            else
                echo "CLONE_FAILED: Binary bash tidak ditemukan setelah penyalinan."
                exit 1
            fi
        """.trimIndent()

        val res = RootExecutor.execute(script)
        val out = res.getOrNull()?.stdout ?: ""
        return@withContext if (out.contains("CLONE_SUCCESS")) {
            ensureEnvironmentReady(targetRootfs)
            AppLogger.i("ChrootManager", "Kloning rootfs berhasil! Container DevBox di $targetRootfs siap digunakan.")
            Result.success("Kloning rootfs berhasil! Container DevBox siap digunakan.")
        } else {
            val err = "Gagal kloning: ${res.getOrNull()?.stderr.takeIf { !it.isNullOrBlank() } ?: out}"
            AppLogger.e("ChrootManager", err)
            Result.failure(Exception(err))
        }
    }

    suspend fun downloadUbuntuOfficialRootfs(
        targetRootfs: String = DEFAULT_ROOTFS,
        onProgress: ((Float, String) -> Unit)? = null,
        onLogLine: ((String) -> Unit)? = null
    ): Result<String> = withContext(Dispatchers.IO) {
        val urlString = "http://cdimage.ubuntu.com/ubuntu-base/releases/24.04/release/ubuntu-base-24.04.5-base-arm64.tar.gz"
        AppLogger.i("ChrootManager", "Menyiapkan pengunduhan Ubuntu 24.04 ARM64 resmi...")

        val cacheDir = appContext?.cacheDir ?: File("/sdcard")
        val destFile = File(cacheDir, "ubuntu-base-24.04-arm64.tar.gz")

        // 1. Download Phase via Java/Kotlin stream (Anti-Timeout, dengan kalkulasi persentase)
        try {
            onProgress?.invoke(0f, "Menghubungkan ke server Ubuntu...")
            onLogLine?.invoke("[1/3] Menghubungkan ke server Ubuntu (cdimage.ubuntu.com)...")

            val url = URL(urlString)
            val connection = url.openConnection() as HttpURLConnection
            connection.requestMethod = "GET"
            connection.connectTimeout = 15000
            connection.readTimeout = 30000
            connection.instanceFollowRedirects = true
            connection.connect()

            val responseCode = connection.responseCode
            if (responseCode !in 200..299) {
                return@withContext Result.failure(Exception("Gagal mengunduh: Server merespons HTTP $responseCode"))
            }

            val totalBytes = connection.contentLengthLong.takeIf { it > 0 } ?: 29936675L
            var downloadedBytes = 0L

            onLogLine?.invoke("[1/3] Mengunduh archive Ubuntu Base (~${totalBytes / (1024 * 1024)} MB)...")

            connection.inputStream.use { input ->
                destFile.outputStream().use { output ->
                    val buffer = ByteArray(64 * 1024)
                    var bytesRead: Int
                    var lastUpdate = System.currentTimeMillis()

                    while (input.read(buffer).also { bytesRead = it } != -1) {
                        output.write(buffer, 0, bytesRead)
                        downloadedBytes += bytesRead

                        val now = System.currentTimeMillis()
                        if (now - lastUpdate > 150) {
                            val fraction = (downloadedBytes.toFloat() / totalBytes).coerceIn(0f, 1f)
                            val statusMsg = "Mengunduh: ${downloadedBytes / (1024 * 1024)} MB / ${totalBytes / (1024 * 1024)} MB (${(fraction * 100).toInt()}%)"
                            onProgress?.invoke(fraction, statusMsg)
                            lastUpdate = now
                        }
                    }
                }
            }

            onProgress?.invoke(1f, "Unduhan selesai. Mempersiapkan ekstraksi...")
            onLogLine?.invoke("[2/3] Unduhan archive selesai (${destFile.length() / 1024} KB).")
        } catch (e: Exception) {
            val err = "Gagal mengunduh Ubuntu Base: ${e.localizedMessage}"
            AppLogger.e("ChrootManager", err, e)
            onLogLine?.invoke("ERROR: $err")
            destFile.delete()
            return@withContext Result.failure(e)
        }

        // 2. Extraction & Configuration Phase via Environment Backend (Root or No-Root)
        onProgress?.invoke(1f, "Mengekstrak file sistem Ubuntu ke $targetRootfs...")
        onLogLine?.invoke("[3/3] Mengekstrak file sistem dan mengonfigurasi user...")

        val tarPath = destFile.absolutePath
        val extractRes = environment.extractRootfs(tarPath, targetRootfs, onProgress, onLogLine)

        // Hapus file archive sementara
        destFile.delete()

        if (extractRes.isSuccess) {
            ensureEnvironmentReady(targetRootfs)
            onLogLine?.invoke("[3/3] Menyiapkan lingkungan user coder, sudo, direktori ~/projects, dan bashrc modern...")
            AppLogger.i("ChrootManager", "Ubuntu Base resmi berhasil dipasang di $targetRootfs!")
            appContext?.let { setActiveRootfs(it, targetRootfs) }
            Result.success("Ubuntu Base resmi berhasil dipasang di $targetRootfs! Container siap digunakan.")
        } else {
            val err = extractRes.exceptionOrNull()?.message ?: "Gagal mengekstrak Ubuntu Base."
            AppLogger.e("ChrootManager", err)
            Result.failure(Exception(err))
        }
    }

    fun getEnvironmentSetupScript(rootfs: String = activeRootfs): String {
        return """
            rf='$rootfs'
            [ -d "${'$'}rf" ] || exit 0

            # 1. Pastikan direktori home coder, root, dan workspace projects ada
            mkdir -p "${'$'}rf/home/coder/projects" "${'$'}rf/root/projects" "${'$'}rf/etc/sudoers.d" "${'$'}rf/usr/local/bin" "${'$'}rf/tmp"
            chmod 1777 "${'$'}rf/tmp" 2>/dev/null || true

            # 2. Pastikan user coder dan sahal terdaftar di passwd & group
            if ! grep -q "^coder:" "${'$'}rf/etc/passwd" 2>/dev/null; then
                echo "coder:x:1000:1000:Sahal Arbani:/home/coder:/bin/bash" >> "${'$'}rf/etc/passwd" 2>/dev/null || true
            fi
            if ! grep -q "^sahal:" "${'$'}rf/etc/passwd" 2>/dev/null; then
                echo "sahal:x:1000:1000:Sahal Arbani:/home/coder:/bin/bash" >> "${'$'}rf/etc/passwd" 2>/dev/null || true
            fi
            if ! grep -q "^coder:" "${'$'}rf/etc/group" 2>/dev/null; then
                echo "coder:x:1000:" >> "${'$'}rf/etc/group" 2>/dev/null || true
            fi
            if ! grep -q "^sahal:" "${'$'}rf/etc/group" 2>/dev/null; then
                echo "sahal:x:1000:" >> "${'$'}rf/etc/group" 2>/dev/null || true
            fi
            if ! grep -q "^sudo:" "${'$'}rf/etc/group" 2>/dev/null; then
                echo "sudo:x:27:coder,sahal" >> "${'$'}rf/etc/group" 2>/dev/null || true
            else
                sed -i '/^sudo:/ s/$/,coder,sahal/' "${'$'}rf/etc/group" 2>/dev/null || true
            fi

            # 3. Buka kunci password root dan user di shadow agar su & PAM tidak menolak autentikasi
            if [ -f "${'$'}rf/etc/shadow" ]; then
                sed -i 's/^root:[^:]*:/root::/' "${'$'}rf/etc/shadow" 2>/dev/null || true
                sed -i 's/^coder:[^:]*:/coder::/' "${'$'}rf/etc/shadow" 2>/dev/null || true
                sed -i 's/^sahal:[^:]*:/sahal::/' "${'$'}rf/etc/shadow" 2>/dev/null || true
            fi

            # 4. Konfigurasi PAM su & su-l (auth, account, session permit 100% tanpa password)
            mkdir -p "${'$'}rf/etc/pam.d"
            cat << 'PAM_SU_EOF' > "${'$'}rf/etc/pam.d/su"
# PAM su configuration for DevBox (100% passwordless root switch)
auth       sufficient pam_permit.so
account    sufficient pam_permit.so
session    sufficient pam_permit.so
password   sufficient pam_permit.so
PAM_SU_EOF
            cp "${'$'}rf/etc/pam.d/su" "${'$'}rf/etc/pam.d/su-l" 2>/dev/null || true

            # 5. Konfigurasi passwordless sudoers
            echo "coder ALL=(ALL) NOPASSWD:ALL" > "${'$'}rf/etc/sudoers.d/010_coder-nopasswd" 2>/dev/null || true
            echo "sahal ALL=(ALL) NOPASSWD:ALL" >> "${'$'}rf/etc/sudoers.d/010_coder-nopasswd" 2>/dev/null || true
            chmod 0440 "${'$'}rf/etc/sudoers.d/010_coder-nopasswd" 2>/dev/null || true

            # 6. Wrapper sudo di /usr/local/bin/sudo (eksekusi langsung tanpa batas permission)
            cat << 'SUDO_EOF' > "${'$'}rf/usr/local/bin/sudo"
#!/bin/bash
if [ "${'$'}UID" -eq 0 ]; then
    exec "${'$'}@"
fi
if [ -x /usr/bin/sudo ]; then
    exec /usr/bin/sudo "${'$'}@"
fi
exec "${'$'}@"
SUDO_EOF
            chmod 755 "${'$'}rf/usr/local/bin/sudo" 2>/dev/null || true

            # 7. Wrapper xdg-open & devbox-bridge di /usr/local/bin
            cat << 'XDG_EOF' > "${'$'}rf/usr/local/bin/xdg-open"
#!/bin/bash
target="${'$'}1"
if [ -z "${'$'}target" ]; then
    echo "Usage: xdg-open <url>"
    exit 1
fi
pts_dev=${'$'}(cat "/tmp/.devbox_pts_${'$'}{DEVBOX_SESSION_ID:-}" 2>/dev/null || true)
if [ -n "${'$'}pts_dev" ] && [ -w "${'$'}pts_dev" ]; then
    printf '\033]777;open;%s\007' "${'$'}target" > "${'$'}pts_dev" 2>/dev/null || true
elif [ -w /dev/tty ]; then
    printf '\033]777;open;%s\007' "${'$'}target" > /dev/tty 2>/dev/null || true
else
    printf '\033]777;open;%s\007' "${'$'}target" 2>/dev/null || true
fi
echo "${'$'}target" > /tmp/devbox_latest_url 2>/dev/null || true
if [ -x /system/bin/am ]; then
    /system/bin/am start -a android.intent.action.VIEW -d "${'$'}target" >/dev/null 2>&1
fi
exit 0
XDG_EOF
            chmod 755 "${'$'}rf/usr/local/bin/xdg-open" 2>/dev/null || true
            ln -sf /usr/local/bin/xdg-open "${'$'}rf/usr/bin/xdg-open" 2>/dev/null || true
            ln -sf /usr/local/bin/xdg-open "${'$'}rf/usr/local/bin/x-www-browser" 2>/dev/null || true
            ln -sf /usr/local/bin/xdg-open "${'$'}rf/usr/local/bin/www-browser" 2>/dev/null || true
            ln -sf /usr/local/bin/xdg-open "${'$'}rf/usr/local/bin/wslview" 2>/dev/null || true

            # 7b. Editor wrapper & symlinks (AGY artifact editor & CLI editor integration)
            if [ -x "${'$'}rf/usr/bin/micro" ]; then
                ln -sf /usr/bin/micro "${'$'}rf/usr/local/bin/editor" 2>/dev/null || true
                ln -sf /usr/bin/micro "${'$'}rf/usr/local/bin/nano" 2>/dev/null || true
                ln -sf /usr/bin/micro "${'$'}rf/usr/local/bin/vi" 2>/dev/null || true
                ln -sf /usr/bin/micro "${'$'}rf/usr/local/bin/vim" 2>/dev/null || true
            elif [ -x "${'$'}rf/usr/bin/nano" ]; then
                ln -sf /usr/bin/nano "${'$'}rf/usr/local/bin/editor" 2>/dev/null || true
                ln -sf /usr/bin/nano "${'$'}rf/usr/local/bin/micro" 2>/dev/null || true
                ln -sf /usr/bin/nano "${'$'}rf/usr/local/bin/vi" 2>/dev/null || true
                ln -sf /usr/bin/nano "${'$'}rf/usr/local/bin/vim" 2>/dev/null || true
            fi

            mkdir -p "${'$'}rf/tmp/devbox-bridge" 2>/dev/null || true
            chmod 777 "${'$'}rf/tmp/devbox-bridge" 2>/dev/null || true
            cat << 'BRIDGE_EOF' > "${'$'}rf/usr/local/bin/devbox-bridge"
#!/bin/sh
BRIDGE_DIR="/tmp/devbox-bridge"
mkdir -p "${'$'}BRIDGE_DIR" 2>/dev/null || true
chmod 777 "${'$'}BRIDGE_DIR" 2>/dev/null || true
PTS_DEV=${'$'}(cat "/tmp/.devbox_pts_${'$'}{DEVBOX_SESSION_ID:-}" 2>/dev/null || true)

emit_osc() {
    if [ -n "${'$'}PTS_DEV" ] && [ -w "${'$'}PTS_DEV" ]; then
        printf "%b" "${'$'}1" > "${'$'}PTS_DEV" 2>/dev/null || true
    elif [ -w /dev/tty ]; then
        printf "%b" "${'$'}1" > /dev/tty 2>/dev/null || true
    else
        printf "%b" "${'$'}1" 2>/dev/null || true
    fi
}

CMD="${'$'}1"
case "${'$'}CMD" in
    copy|clip)
        shift
        TEXT="${'$'}*"
        if [ -z "${'$'}TEXT" ]; then
            TEXT=${'$'}(cat)
        fi
        printf "%s" "${'$'}TEXT" > "${'$'}BRIDGE_DIR/clipboard.txt" 2>/dev/null || true
        B64=${'$'}(printf "%s" "${'$'}TEXT" | base64 | tr -d '\r\n')
        emit_osc "\033]52;c;${'$'}{B64}\007"
        echo "DevBox Bridge: Teks disalin ke clipboard."
        ;;
    notify)
        shift
        TITLE="${'$'}{1:-DevBox Agent}"
        shift
        MSG="${'$'}*"
        emit_osc "\033]777;notify;${'$'}{TITLE};${'$'}{MSG}\007"
        echo "DevBox Bridge: Notifikasi dikirim: ${'$'}TITLE - ${'$'}MSG"
        ;;
    open|url)
        shift
        URL="${'$'}1"
        if [ -n "${'$'}URL" ]; then
            /usr/local/bin/xdg-open "${'$'}URL" 2>/dev/null || true
        fi
        ;;
    transcript|last-agent)
        BRAIN_DIR="${'$'}HOME/.gemini/antigravity-cli/brain"
        [ -d "${'$'}BRAIN_DIR" ] || BRAIN_DIR="/home/coder/.gemini/antigravity-cli/brain"
        LATEST_LOG=${'$'}(find "${'$'}BRAIN_DIR" -name "transcript.jsonl" -type f 2>/dev/null | xargs ls -t 2>/dev/null | head -n1)
        if [ -f "${'$'}LATEST_LOG" ]; then
            grep '"type":"PLANNER_RESPONSE"' "${'$'}LATEST_LOG" | tail -n1
        else
            echo "Belum ada riwayat Antigravity CLI."
        fi
        ;;
    img|image)
        shift
        IMG_FILE="${'$'}1"
        if [ -n "${'$'}IMG_FILE" ]; then
            /usr/local/bin/devbox-img "${'$'}@"
        else
            echo "Usage: devbox-bridge img <path-to-image> [cols] [rows]"
        fi
        ;;
    *)
        echo "DevBox Bridge v1.0.82"
        echo "Usage: devbox-bridge <copy|notify|open|transcript|img> [args...]"
        ;;
esac
BRIDGE_EOF
            chmod 755 "${'$'}rf/usr/local/bin/devbox-bridge" 2>/dev/null || true
            ln -sf /usr/local/bin/devbox-bridge "${'$'}rf/usr/bin/devbox-bridge" 2>/dev/null || true
            ln -sf /usr/local/bin/devbox-bridge "${'$'}rf/usr/local/bin/devbox-clip" 2>/dev/null || true

            # Helper xclip wrapper untuk kompatibilitas AGY, Neovim, dan library CLI Linux
            cat << 'XCLIP_EOF' > "${'$'}rf/usr/local/bin/xclip"
#!/bin/bash
is_out=0
for arg in "${'$'}@"; do
    case "${'$'}arg" in
        -o|-out|--out) is_out=1 ;;
    esac
done
if [ "${'$'}is_out" -eq 1 ]; then
    cat /tmp/devbox-bridge/clipboard.txt 2>/dev/null || true
else
    if [ ! -t 0 ]; then
        /usr/local/bin/devbox-bridge copy
    else
        /usr/local/bin/devbox-bridge copy "${'$'}@"
    fi
fi
XCLIP_EOF
            chmod 755 "${'$'}rf/usr/local/bin/xclip" 2>/dev/null || true

            # Helper xsel wrapper
            cat << 'XSEL_EOF' > "${'$'}rf/usr/local/bin/xsel"
#!/bin/bash
is_out=0
for arg in "${'$'}@"; do
    case "${'$'}arg" in
        -o|--output) is_out=1 ;;
    esac
done
if [ "${'$'}is_out" -eq 1 ]; then
    cat /tmp/devbox-bridge/clipboard.txt 2>/dev/null || true
else
    if [ ! -t 0 ]; then
        /usr/local/bin/devbox-bridge copy
    else
        /usr/local/bin/devbox-bridge copy "${'$'}@"
    fi
fi
XSEL_EOF
            chmod 755 "${'$'}rf/usr/local/bin/xsel" 2>/dev/null || true

            # Helper wl-copy & wl-paste
            cat << 'WLCOPY_EOF' > "${'$'}rf/usr/local/bin/wl-copy"
#!/bin/bash
/usr/local/bin/devbox-bridge copy "${'$'}@"
WLCOPY_EOF
            chmod 755 "${'$'}rf/usr/local/bin/wl-copy" 2>/dev/null || true

            cat << 'WLPASTE_EOF' > "${'$'}rf/usr/local/bin/wl-paste"
#!/bin/bash
cat /tmp/devbox-bridge/clipboard.txt 2>/dev/null || true
WLPASTE_EOF
            chmod 755 "${'$'}rf/usr/local/bin/wl-paste" 2>/dev/null || true

            # Helper termux-clipboard-set & termux-clipboard-get
            cat << 'TCSET_EOF' > "${'$'}rf/usr/local/bin/termux-clipboard-set"
#!/bin/bash
/usr/local/bin/devbox-bridge copy "${'$'}@"
TCSET_EOF
            chmod 755 "${'$'}rf/usr/local/bin/termux-clipboard-set" 2>/dev/null || true

            cat << 'TCGET_EOF' > "${'$'}rf/usr/local/bin/termux-clipboard-get"
#!/bin/bash
cat /tmp/devbox-bridge/clipboard.txt 2>/dev/null || true
TCGET_EOF
            chmod 755 "${'$'}rf/usr/local/bin/termux-clipboard-get" 2>/dev/null || true

            # Helper devbox-img (Kitty Graphics Image & Pixel-Perfect Terminal Viewer)
            cat << 'DEVBOX_IMG_EOF' > "${'$'}rf/usr/local/bin/devbox-img"
#!/bin/bash
if [ -z "${'$'}1" ] || [ "${'$'}1" = "-h" ] || [ "${'$'}1" = "--help" ]; then
    echo "Penggunaan: devbox-img <file-gambar> [cols] [rows]"
    echo "Menampilkan gambar pixel-perfect langsung di terminal DevBox (Root & No-Root via Kitty Graphics)."
    exit 0
fi

FILE="${'$'}1"
if [ ! -f "${'$'}FILE" ]; then
    echo "devbox-img: File tidak ditemukan: ${'$'}FILE" >&2
    exit 1
fi

COLS="${'$'}{2:-}"
ROWS="${'$'}{3:-}"
EXTRA=""
[ -n "${'$'}COLS" ] && EXTRA="${'$'}{EXTRA},c=${'$'}{COLS}"
[ -n "${'$'}ROWS" ] && EXTRA="${'$'}{EXTRA},r=${'$'}{ROWS}"

# Encode file ke base64 (kompatibel busybox / coreutils)
B64=${'$'}(base64 -w 0 "${'$'}FILE" 2>/dev/null || base64 "${'$'}FILE" 2>/dev/null | tr -d '\r\n')
if [ -z "${'$'}B64" ]; then
    echo "devbox-img: Gagal membaca isi file gambar." >&2
    exit 1
fi

PTS_DEV=${'$'}(cat "/tmp/.devbox_pts_${'$'}{DEVBOX_SESSION_ID:-}" 2>/dev/null || true)
EMIT_OUT="/dev/stdout"
if [ -n "${'$'}PTS_DEV" ] && [ -w "${'$'}PTS_DEV" ]; then
    EMIT_OUT="${'$'}PTS_DEV"
elif [ -w /dev/tty ]; then
    EMIT_OUT="/dev/tty"
fi

printf "\033_Ga=T,f=100%s;%s\033\\" "${'$'}EXTRA" "${'$'}B64" > "${'$'}EMIT_OUT"
printf "\n" > "${'$'}EMIT_OUT"
DEVBOX_IMG_EOF
            chmod 755 "${'$'}rf/usr/local/bin/devbox-img" 2>/dev/null || true
            ln -sf /usr/local/bin/devbox-img "${'$'}rf/usr/bin/devbox-img" 2>/dev/null || true
            ln -sf /usr/local/bin/devbox-img "${'$'}rf/usr/local/bin/icat" 2>/dev/null || true
            ln -sf /usr/local/bin/devbox-img "${'$'}rf/usr/bin/icat" 2>/dev/null || true

            # bwrap shim untuk bypass sandbox Agent CLI
            if [ ! -f "${'$'}rf/usr/local/bin/bwrap" ]; then
                echo "IyEvYmluL2Jhc2gKYXJncz0oIiRAIikKaT0wCnRhcmdldF9kaXI9IiIKZW52X3ZhcnM9KCkKaWYgWyAiJDEiID0gIi0tdmVyc2lvbiIgXTsgdGhlbgogICAgZWNobyAiYnViYmxld3JhcCAwLjkuMCAoZGV2Ym94LWNocm9vdC1zaGltKSIKICAgIGV4aXQgMApmaQp3aGlsZSBbICRpIC1sdCAkeyNhcmdzW0BdfSBdOyBkbwogICAgYXJnPSIke2FyZ3NbJGldfSIKICAgIGNhc2UgIiRhcmciIGluCiAgICAgICAgLS0pIGk9JCgoaSArIDEpKTsgYnJlYWsgOzsKICAgICAgICAtLWNoZGlyKSB0YXJnZXRfZGlyPSIke2FyZ3NbJCgoaSArIDEpKV19IjsgaT0kKChpICsgMikpIDs7CiAgICAgICAgLS1zZXRlbnYpIGVudl92YXJzKz0oIiR7YXJnc1skKChpICsgMSkpXX09JHthcmdzWyQoKGkgKyAyKSldfSIpOyBpPSQoKGkgKyAzKSkgOzsKICAgICAgICAtLXVuc2V0ZW52KSB1bnNldCAiJHthcmdzWyQoKGkgKyAxKSldfSI7IGk9JCgoaSArIDIpKSA7OwogICAgICAgIC0tcm8tYmluZHwtLWJpbmR8LS1kZXYtYmluZHwtLXJvLWJpbmQtdHJ5fC0tYmluZC10cnkpIGk9JCgoaSArIDMpKSA7OwogICAgICAgIC0tZGV2fC0tcHJvY3wtLXRtcGZzfC0tZGlyfC0tZmlsZXwtLWJpbmQtZGF0YXwtLXJvLWJpbmQtZGF0YSkgaT0kKChpICsgMikpIDs7CiAgICAgICAgLS1zeW1saW5rKSBpPSQoKGkgKyAzKSkgOzsKICAgICAgICAtLXVuc2hhcmUtKnwtLWRpZS13aXRoLXBhcmVudHwtLW5ldy1zZXNzaW9ufC0tYXMtcGlkLTF8LS1jbGVhcmVudikgaT0kKChpICsgMSkpIDs7CiAgICAgICAgLS11aWR8LS1naWR8LS1ob3N0bmFtZSkgaT0kKChpICsgMikpIDs7CiAgICAgICAgLSopIGk9JCgoaSArIDEpKSA7OwogICAgICAgICopIGJyZWFrIDs7CiAgICBlc2FjCmRvbmUKY21kPSgiJHthcmdzW0BdOiRpfSIpClsgJHsjY21kW0BdfSAtZXEgMCBdICYmIGV4aXQgMApbIC1uICIkdGFyZ2V0X2RpciIgXSAmJiBbIC1kICIkdGFyZ2V0X2RpciIgXSAmJiBjZCAiJHRhcmdldF9kaXIiIHx8IHRydWUKZm9yIGV2IGluICIke2Vudl92YXJzW0BdfSI7IGRvIGV4cG9ydCAiJGV2IjsgZG9uZQpleGVjICIke2NtZFtAXX0iCg==" | base64 -d > "${'$'}rf/usr/local/bin/bwrap"
                chmod 755 "${'$'}rf/usr/local/bin/bwrap" 2>/dev/null || true
            fi

            # Chromium wrapper & devbox-install-chromium
            if [ ! -f "${'$'}rf/usr/local/bin/chromium" ]; then
                echo "IyEvYmluL2Jhc2gKIyBEZXZCb3ggQ2hyb21pdW0gd3JhcHBlciB3aXRoIHNhbmRib3ggJiBHUFUgZmxhZ3MKZm9yIGJpbiBpbiAvdXNyL2Jpbi9jaHJvbWl1bSAvdXNyL2Jpbi9jaHJvbWl1bS1icm93c2VyOyBkbwogICAgaWYgWyAteCAiJGJpbiIgXTsgdGhlbgogICAgICAgIGV4ZWMgIiRiaW4iIC0tbm8tc2FuZGJveCAtLWRpc2FibGUtc2V0dWlkLXNhbmRib3ggLS1kaXNhYmxlLWdwdSAtLWRpc2FibGUtZGV2LXNobS11c2FnZSAiJEAiCiAgICBmaQpkb25lCmVjaG8gIkRldkJveDogQ2hyb21pdW0gYmVsdW0gdGVycGFzYW5nLiBQYXNhbmcgZGVuZ2FuOiBkZXZib3gtaW5zdGFsbC1jaHJvbWl1bSIgPiYyCmV4aXQgMQo=" | base64 -d > "${'$'}rf/usr/local/bin/chromium"
                chmod 755 "${'$'}rf/usr/local/bin/chromium" 2>/dev/null || true
                ln -sf /usr/local/bin/chromium "${'$'}rf/usr/local/bin/chromium-browser" 2>/dev/null || true
                ln -sf /usr/local/bin/chromium "${'$'}rf/usr/local/bin/google-chrome" 2>/dev/null || true
                ln -sf /usr/local/bin/chromium "${'$'}rf/usr/local/bin/chrome" 2>/dev/null || true
            fi

            if [ ! -f "${'$'}rf/usr/local/bin/devbox-install-chromium" ]; then
                echo "IyEvYmluL2Jhc2gKIyBEZXZCb3ggQ2hyb21pdW0gSW5zdGFsbGVyIHZpYSB4dHJhZGViL2FwcHMgUFBBCnNldCAtZQplY2hvICJEZXZCb3g6IE1lbnlpYXBrYW4gcmVwb3NpdG9yaSBDaHJvbWl1bSBuYXRpdmUgQVJNNjQgKG5vbi1zbmFwKS4uLiIKZXhwb3J0IERFQklBTl9GUk9OVEVORD1ub25pbnRlcmFjdGl2ZQphcHQtZ2V0IHVwZGF0ZQphcHQtZ2V0IGluc3RhbGwgLXkgc29mdHdhcmUtcHJvcGVydGllcy1jb21tb24KYWRkLWFwdC1yZXBvc2l0b3J5IC15IHBwYTp4dHJhZGViL2FwcHMKYXB0LWdldCB1cGRhdGUKYXB0LWdldCBpbnN0YWxsIC15IGNocm9taXVtCmVjaG8gIkRldkJveDogQ2hyb21pdW0gYmVyaGFzaWwgZGlwYXNhbmchIFNpYXAgZGlndW5ha2FuIGRlbmdhbiBQbGF5d3JpZ2h0L1B1cHBldGVlci4iCg==" | base64 -d > "${'$'}rf/usr/local/bin/devbox-install-chromium"
                chmod 755 "${'$'}rf/usr/local/bin/devbox-install-chromium" 2>/dev/null || true
            fi

            # Hapus symlink rekursif /bin/X11 -> . warisan paket Debian lama (cegah loop folder X11 tanpa batas di file manager)
            rm -f "${'$'}rf/bin/X11" "${'$'}rf/usr/bin/X11" 2>/dev/null || true

            # 8. Shortcut direktori storage Android (/sdcard)
            mkdir -p "${'$'}rf/home/coder/storage" 2>/dev/null || true
            ln -sf /mnt/sdcard/Download "${'$'}rf/home/coder/storage/downloads" 2>/dev/null || true
            ln -sf /mnt/sdcard "${'$'}rf/home/coder/storage/shared" 2>/dev/null || true
            find "${'$'}rf/home/coder/storage" -mindepth 1 -maxdepth 1 -exec chown -h 1000:1000 {} + 2>/dev/null || true
            chown 1000:1000 "${'$'}rf/home/coder/storage" 2>/dev/null || true

            # 9. Konfigurasi Git Safe Directory otomatis (Cegah dubious ownership error pada prompt)
            mkdir -p "${'$'}rf/etc" 2>/dev/null || true
            if [ -x "${'$'}rf/usr/bin/git" ]; then
                chroot "${'$'}rf" /usr/bin/git config --system --add safe.directory "*" 2>/dev/null || true
                if [ -d "${'$'}rf/home/coder" ]; then
                    chroot "${'$'}rf" su - coder -c "git config --global --add safe.directory '*'" 2>/dev/null || true
                fi
            fi

            # 10. Pasang paket sudo & eza resmi di background jika belum terinstal
            if [ -x "${'$'}rf/usr/bin/apt-get" ]; then
                if [ ! -x "${'$'}rf/usr/bin/sudo" ] || [ ! -x "${'$'}rf/usr/bin/eza" ]; then
                    ( chroot "${'$'}rf" /usr/bin/apt-get update -qq && chroot "${'$'}rf" /usr/bin/apt-get install -y -qq sudo ca-certificates eza ) >/dev/null 2>&1 &
                fi
            fi

            # 5. Konfigurasi DNS & Host
            grep -qE '^127\.0\.0\.1[[:space:]]+localhost' "${'$'}rf/etc/hosts" 2>/dev/null || echo '127.0.0.1 localhost' >> "${'$'}rf/etc/hosts" 2>/dev/null || true
            echo "nameserver 8.8.8.8" > "${'$'}rf/etc/resolv.conf" 2>/dev/null || true
            echo "nameserver 1.1.1.1" >> "${'$'}rf/etc/resolv.conf" 2>/dev/null || true

            # Aktifkan universe repository jika ada ubuntu.sources
            if [ -f "${'$'}rf/etc/apt/sources.list.d/ubuntu.sources" ]; then
                sed -i 's/Components: main/Components: main universe restricted multiverse/' "${'$'}rf/etc/apt/sources.list.d/ubuntu.sources" 2>/dev/null || true
            fi

            # 6. Konfigurasi .bashrc modern DevBox
            # Hanya buat jika belum ada, atau jika masih memakai template lama / template v1-v5
            if [ ! -f "${'$'}rf/home/coder/.bashrc" ] || grep -q 'DevBox Bash Configuration' "${'$'}rf/home/coder/.bashrc" 2>/dev/null || ( grep -q 'DEVBOX | Custom Bash Environment' "${'$'}rf/home/coder/.bashrc" 2>/dev/null && ! grep -q 'Environment v6' "${'$'}rf/home/coder/.bashrc" 2>/dev/null ); then
                cat << 'BASHRC_EOF' > "${'$'}rf/home/coder/.bashrc"
${getBashrcContent()}
BASHRC_EOF

                # Salin ke root dan skel agar konsisten
                cp "${'$'}rf/home/coder/.bashrc" "${'$'}rf/root/.bashrc" 2>/dev/null || true
                mkdir -p "${'$'}rf/etc/skel"
                cp "${'$'}rf/home/coder/.bashrc" "${'$'}rf/etc/skel/.bashrc" 2>/dev/null || true
            fi

            # Pastikan .profile dan .bash_profile mengeksekusi .bashrc
            cat << 'PROFILE_EOF' > "${'$'}rf/home/coder/.profile"
${getProfileContent()}
PROFILE_EOF
            cp "${'$'}rf/home/coder/.profile" "${'$'}rf/home/coder/.bash_profile" 2>/dev/null || true
            cp "${'$'}rf/home/coder/.profile" "${'$'}rf/root/.profile" 2>/dev/null || true
            cp "${'$'}rf/home/coder/.profile" "${'$'}rf/root/.bash_profile" 2>/dev/null || true
            cp "${'$'}rf/home/coder/.profile" "${'$'}rf/etc/skel/.profile" 2>/dev/null || true

            # Hak milik direktori home coder (non-rekursif untuk mencegah disk freeze & menjaga izin SSH key 600)
            chown 1000:1000 "${'$'}rf/home/coder" "${'$'}rf/home/coder/.bashrc" "${'$'}rf/home/coder/.profile" 2>/dev/null || true
            chmod 755 "${'$'}rf/home/coder" 2>/dev/null || true
            chmod 644 "${'$'}rf/home/coder/.bashrc" "${'$'}rf/home/coder/.profile" 2>/dev/null || true
        """.trimIndent()
    }

    fun getProfileContent(): String = """
if [ -f "${'$'}HOME/.bashrc" ]; then
    . "${'$'}HOME/.bashrc"
fi
    """.trimIndent()

    fun getBashrcContent(): String = """
# ============================================================
# DEVBOX | Custom Bash Environment v6
# Ubuntu 24.04 LTS ARM64
# ============================================================

export TERM="${'$'}{TERM:-xterm-256color}"
export COLORTERM=truecolor
export EDITOR="${'$'}{EDITOR:-micro}"
export VISUAL="${'$'}{VISUAL:-micro}"
export LANG=C.UTF-8
export LC_ALL=C.UTF-8
export TMPDIR=/tmp
export TEMP=/tmp
export TMP=/tmp
export DEBIAN_FRONTEND=noninteractive
export HOME=/home/coder
export USER=coder
export LOGNAME=sahal
export GH_NO_KEYRING=1
export CLAUDE_CODE_DISABLE_SANDBOX=1
export CHROMIUM_FLAGS="--no-sandbox --disable-setuid-sandbox --disable-gpu --disable-dev-shm-usage"
export PLAYWRIGHT_CHROMIUM_EXECUTABLE_PATH=/usr/local/bin/chromium
export PLAYWRIGHT_SKIP_BROWSER_DOWNLOAD=1
export PUPPETEER_EXECUTABLE_PATH=/usr/local/bin/chromium
export PUPPETEER_SKIP_CHROMIUM_DOWNLOAD=true
export CHROME_PATH=/usr/local/bin/chromium
umask 022

# Backup konfigurasi lama
if [ ! -f ~/.bashrc.backup ] && [ -f ~/.bashrc ]; then
    cp ~/.bashrc ~/.bashrc.backup 2>/dev/null || true
fi

# Clean directory colors (No blinding green/blue background on other-writable dirs)
export LS_COLORS='rs=0:di=01;34:ln=01;36:mh=00:pi=40;33:so=01;35:do=01;35:bd=40;33;01:cd=40;33;01:or=40;31;01:mi=00:su=37;41:sg=30;43:ca=30;41:tw=01;34:ow=01;34:st=01;34:ex=01;32:*.tar=01;31:*.tgz=01;31:*.zip=01;31:*.z=01;31:*.gz=01;31:*.bz2=01;31:*.deb=01;31:'

# ANSI Raw Colors (for echo / printf / system banner)
if [[ -t 1 ]] || [[ -n "${'$'}{DEVBOX:-}" ]]; then
    CLR_RESET=${'$'}'\033[0m'
    CLR_BOLD=${'$'}'\033[1m'
    CLR_BLUE=${'$'}'\033[38;5;75m'
    CLR_CYAN=${'$'}'\033[38;5;81m'
    CLR_GREEN=${'$'}'\033[38;5;114m'
    CLR_YELLOW=${'$'}'\033[38;5;221m'
    CLR_PURPLE=${'$'}'\033[38;5;183m'
    CLR_WHITE=${'$'}'\033[38;5;255m'
    CLR_GRAY=${'$'}'\033[38;5;245m'
    CLR_PANEL=${'$'}'\033[38;5;39m'

    # Readline-escaped colors (strictly for PS1 prompt)
    C_RESET='\[\033[0m\]'
    C_BOLD='\[\033[1m\]'
    C_BLUE='\[\033[38;5;75m\]'
    C_CYAN='\[\033[38;5;81m\]'
    C_GREEN='\[\033[38;5;114m\]'
    C_YELLOW='\[\033[38;5;221m\]'
    C_PURPLE='\[\033[38;5;183m\]'
    C_WHITE='\[\033[38;5;255m\]'
    C_GRAY='\[\033[38;5;245m\]'
else
    CLR_RESET='' CLR_BOLD='' CLR_BLUE='' CLR_CYAN=''
    CLR_GREEN='' CLR_YELLOW='' CLR_PURPLE=''
    CLR_WHITE='' CLR_GRAY='' CLR_PANEL=''

    C_RESET='' C_BOLD='' C_BLUE='' C_CYAN=''
    C_GREEN='' C_YELLOW='' C_PURPLE=''
    C_WHITE='' C_GRAY='' C_PANEL=''
fi

# Modern Navigation and file aliases (with Nerd Font icons support via eza)
if command -v eza >/dev/null 2>&1; then
    alias ls='eza --icons=auto --group-directories-first'
    alias ll='eza -lh --icons=auto --group-directories-first --git'
    alias la='eza -a --icons=auto --group-directories-first'
    alias l='eza -F --icons=auto'
    alias tree='eza --tree --level=2 --icons=auto'
else
    alias ls='ls --color=auto -F'
    alias ll='ls -lah -F --color=auto'
    alias la='ls -A -F --color=auto'
    alias l='ls -CF --color=auto'
fi
alias grep='grep --color=auto'
alias diff='diff --color=auto'

# Compatibility alias for proot/chroot.
# This does not grant root privileges.
alias sudo='eval'

alias projects='cd ~/projects'
alias storage='cd ~/storage'
alias downloads='cd ~/storage/downloads'
alias install-chromium='devbox-install-chromium'

# Anti-Orphan Daemon Wrapper for Antigravity CLI (agy) & Claude CLI
agy() {
    if [[ -n "${'$'}{DEVBOX_SESSION_ID:-}" ]]; then
        printf 'agy' > "/tmp/.devbox_active_agent_${'$'}{DEVBOX_SESSION_ID}" 2>/dev/null || true
    fi
    printf '\033]777;agent;agy\007'
    command agy "${'$'}@"
    local ret=${'$'}?
    printf '\033]777;agent;\007'
    if [[ -n "${'$'}{DEVBOX_SESSION_ID:-}" ]]; then
        rm -f "/tmp/.devbox_active_agent_${'$'}{DEVBOX_SESSION_ID}" "/tmp/.devbox_active_agent" 2>/dev/null || true
        for p in /proc/[0-9]*; do
            [[ -d "${'$'}p" ]] || continue
            if [[ "${'$'}(cat "${'$'}p/comm" 2>/dev/null)" == "agy" ]]; then
                local ppid
                ppid=${'$'}(awk '/^PPid:/{print ${'$'}2}' "${'$'}p/status" 2>/dev/null || echo 0)
                if [[ "${'$'}ppid" -le 1 ]] && grep -s -a -q "DEVBOX_SESSION_ID=${'$'}{DEVBOX_SESSION_ID}" "${'$'}p/environ" 2>/dev/null; then
                    kill -9 "${'$'}(basename "${'$'}p")" 2>/dev/null || true
                fi
            fi
        done
    fi
    return ${'$'}ret
}

claude() {
    if [[ -n "${'$'}{DEVBOX_SESSION_ID:-}" ]]; then
        printf 'claude' > "/tmp/.devbox_active_agent_${'$'}{DEVBOX_SESSION_ID}" 2>/dev/null || true
    fi
    printf '\033]777;agent;claude\007'
    command claude "${'$'}@"
    local ret=${'$'}?
    printf '\033]777;agent;\007'
    if [[ -n "${'$'}{DEVBOX_SESSION_ID:-}" ]]; then
        rm -f "/tmp/.devbox_active_agent_${'$'}{DEVBOX_SESSION_ID}" "/tmp/.devbox_active_agent" 2>/dev/null || true
    fi
    return ${'$'}ret
}

# Git branch
parse_git_branch() {
    git symbolic-ref --quiet --short HEAD 2>/dev/null |
        sed 's/^/ /'
}

# Powerline prompt + Zero-SELinux OSC 777 CWD & Agent Sync
devbox_prompt() {
    local exit_code=${'$'}?
    local branch=''
    local status_color

    printf '\033]0;coder@devbox:%s\007\033]777;cwd;%s\007\033]777;agent;\007' "${'$'}PWD" "${'$'}PWD"

    if [[ ${'$'}exit_code -eq 0 ]]; then
        status_color='\[\033[38;5;114m\]'
    else
        status_color='\[\033[38;5;203m\]'
    fi

    if git rev-parse --is-inside-work-tree >/dev/null 2>&1; then
        branch="${'$'}(git symbolic-ref --quiet --short HEAD 2>/dev/null || git describe --tags --exact-match 2>/dev/null || git rev-parse --short HEAD 2>/dev/null)"
        [[ -n "${'$'}branch" ]] || branch='DETACHED'
        branch="  ${'$'}{branch}"
    fi

    PS1="${'$'}{C_BLUE}┌─${'$'}{C_RESET}"
    PS1+="${'$'}{C_WHITE}${'$'}{C_BOLD}sahal arbani${'$'}{C_RESET}"
    PS1+=" ${'$'}{C_GRAY}at${'$'}{C_RESET} "
    PS1+="${'$'}{C_YELLOW}${'$'}{C_BOLD}\w${'$'}{C_RESET}"

    if [[ -n "${'$'}branch" ]]; then
        PS1+=" ${'$'}{C_PURPLE}${'$'}{branch}${'$'}{C_RESET}"
    fi

    PS1+="\n${'$'}{status_color}└─❯ ${'$'}{C_RESET}"
}

PROMPT_COMMAND='devbox_prompt'

# Developer tools installer
devbox-install-tools() {
    printf '\n%bDEVBOX%b Installing developer tools...\n' \
        "${'$'}CLR_CYAN" "${'$'}CLR_RESET"

    sudo apt-get update &&
        sudo apt-get install -y \
            build-essential python3 python3-pip \
            nodejs npm curl wget htop neofetch eza
}

# DevBox system panel
devbox_banner() {
    if [[ ! -t 1 ]] && [[ -z "${'$'}{DEVBOX:-}" ]]; then
        return 0
    fi
    [[ -z "${'$'}{DEVBOX_BANNER_SHOWN:-}" ]] || return 0
    export DEVBOX_BANNER_SHOWN=1

    local os_name='Ubuntu Linux'
    local arch kernel host_user

    arch="${'$'}(uname -m 2>/dev/null || printf 'unknown')"
    kernel="${'$'}(uname -r 2>/dev/null || printf 'unknown')"
    host_user="${'$'}{USER:-coder}"

    if [[ -r /etc/os-release ]]; then
        . /etc/os-release
        os_name="${'$'}{PRETTY_NAME:-Ubuntu Linux}"
    fi

    printf '\n'
    printf '  %b┌──────────────────────────────────────────┐%b\n' "${'$'}CLR_PANEL" "${'$'}CLR_RESET"
    printf '  %b│%b  %bDEVBOX%b  %b/ DEVELOPER ENVIRONMENT%b         %b│%b\n' "${'$'}CLR_PANEL" "${'$'}CLR_RESET" "${'$'}CLR_WHITE" "${'$'}CLR_RESET" "${'$'}CLR_GRAY" "${'$'}CLR_RESET" "${'$'}CLR_PANEL" "${'$'}CLR_RESET"
    printf '  %b├──────────────────────────────────────────┤%b\n' "${'$'}CLR_PANEL" "${'$'}CLR_RESET"
    printf '  %b│%b  %-12s %b%-26.26s%b %b│%b\n' "${'$'}CLR_PANEL" "${'$'}CLR_RESET" 'SYSTEM' "${'$'}CLR_CYAN" "${'$'}os_name" "${'$'}CLR_RESET" "${'$'}CLR_PANEL" "${'$'}CLR_RESET"
    printf '  %b│%b  %-12s %b%-26.26s%b %b│%b\n' "${'$'}CLR_PANEL" "${'$'}CLR_RESET" 'ARCH' "${'$'}CLR_GREEN" "${'$'}arch" "${'$'}CLR_RESET" "${'$'}CLR_PANEL" "${'$'}CLR_RESET"
    printf '  %b│%b  %-12s %b%-26.26s%b %b│%b\n' "${'$'}CLR_PANEL" "${'$'}CLR_RESET" 'USER' "${'$'}CLR_YELLOW" "${'$'}host_user" "${'$'}CLR_RESET" "${'$'}CLR_PANEL" "${'$'}CLR_RESET"
    printf '  %b│%b  %-12s %b%-26.26s%b %b│%b\n' "${'$'}CLR_PANEL" "${'$'}CLR_RESET" 'KERNEL' "${'$'}CLR_GRAY" "${'$'}kernel" "${'$'}CLR_RESET" "${'$'}CLR_PANEL" "${'$'}CLR_RESET"
    printf '  %b│%b  %-12s %b%-26.26s%b %b│%b\n' "${'$'}CLR_PANEL" "${'$'}CLR_RESET" 'WORKSPACE' "${'$'}CLR_CYAN" '~/projects' "${'$'}CLR_RESET" "${'$'}CLR_PANEL" "${'$'}CLR_RESET"
    printf '  %b├──────────────────────────────────────────┤%b\n' "${'$'}CLR_PANEL" "${'$'}CLR_RESET"
    printf '  %b│%b  %bll%b files  %b|%b  %bprojects%b  %b|%b  %bstorage%b       %b│%b\n' "${'$'}CLR_PANEL" "${'$'}CLR_RESET" "${'$'}CLR_YELLOW" "${'$'}CLR_RESET" "${'$'}CLR_GRAY" "${'$'}CLR_RESET" "${'$'}CLR_YELLOW" "${'$'}CLR_RESET" "${'$'}CLR_GRAY" "${'$'}CLR_RESET" "${'$'}CLR_YELLOW" "${'$'}CLR_RESET" "${'$'}CLR_PANEL" "${'$'}CLR_RESET"
    printf '  %b└──────────────────────────────────────────┘%b\n\n' "${'$'}CLR_PANEL" "${'$'}CLR_RESET"
}

devbox_banner
# ============================================================
# End DevBox Configuration
# ============================================================
    """.trimIndent()

    suspend fun ensureEnvironmentReady(rootfs: String = activeRootfs): Result<Unit> = withContext(Dispatchers.IO) {
        if (com.arbdev.devbox.FlavorConfig.IS_ROOT_FLAVOR) {
            val script = getEnvironmentSetupScript(rootfs)
            RootExecutor.execute(script, silent = true)
        }
        environment.ensureEnvironmentReady(rootfs)
    }

    fun ensureEnvironmentReadySync(rootfs: String = activeRootfs): Result<Unit> {
        if (com.arbdev.devbox.FlavorConfig.IS_ROOT_FLAVOR) {
            val script = getEnvironmentSetupScript(rootfs)
            RootExecutor.executeSync(script, silent = true)
        }
        return environment.ensureEnvironmentReadySync(rootfs)
    }

    suspend fun runEnvironmentDiagnostics(): String = withContext(Dispatchers.IO) {
        AppLogger.i("Diagnostics", "Menjalankan diagnostik lingkungan menyeluruh...")
        environment.runEnvironmentDiagnostics()
    }
}
