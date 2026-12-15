package com.arbdev.devbox.fileserver

import android.content.Context
import com.arbdev.devbox.FlavorConfig
import com.arbdev.devbox.data.ChrootManager
import com.arbdev.devbox.data.RootExecutor
import com.arbdev.devbox.util.AppLogger
import java.io.File
import java.io.IOException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Pengelola lifecycle server file manager + MCP.
 *
 * - Default MATI setiap app start; hanya nyala dari UI DevBox.
 * - Port 18080 di 127.0.0.1. Port layanan DevBox yang sudah ada:
 *   code-server 8080, preview dev server 3000/5173/8000. 18080 tidak
 *   bertabrakan dengan semuanya.
 * - Cakupan: <rootfs aktif>/home/coder. Flavor root memakai
 *   RootShellFileBackend (rootfs /data/local tidak terjangkau uid app),
 *   flavor noroot memakai DirectFileBackend (rootfs di filesDir).
 * - Token disimpan di SharedPreferences app-private, tidak pernah
 *   dicetak ke log.
 */
object FileServerManager {

    const val PORT = 18080
    private const val PREFS_NAME = "devbox_file_server"
    private const val KEY_TOKEN = "key_token"

    data class State(
        val isRunning: Boolean = false,
        val isStarting: Boolean = false,
        val port: Int = PORT,
        val homePath: String = "",
        val token: String = "",
        val error: String? = null
    )

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state.asStateFlow()

    @Volatile
    private var server: HttpFileServer? = null

    @Volatile
    private var currentToken: String = ""

    fun homeDir(): File = File(ChrootManager.activeRootfs, "home/coder")

    /** Muat token tersimpan atau buat baru. Dipanggil sekali saat app start. */
    fun init(context: Context) {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val saved = prefs.getString(KEY_TOKEN, null)
        currentToken = if (!saved.isNullOrBlank() && saved.length >= 32) {
            saved
        } else {
            TokenAuth.generateToken().also { generated ->
                prefs.edit().putString(KEY_TOKEN, generated).apply()
            }
        }
        _state.value = _state.value.copy(
            token = currentToken,
            homePath = homeDir().absolutePath
        )
    }

    /** Token baru; token lama dan semua sesi web langsung tidak berlaku. */
    fun regenerateToken(context: Context) {
        val generated = TokenAuth.generateToken()
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit().putString(KEY_TOKEN, generated).apply()
        currentToken = generated
        server?.invalidateSessions()
        _state.value = _state.value.copy(token = generated)
        AppLogger.i("FileServer", "Token file manager diganti")
    }

    /**
     * Nyalakan server. Mengembalikan pesan error yang siap ditampilkan,
     * atau null bila berhasil. Tidak pernah melempar ke UI.
     */
    suspend fun start(context: Context): String? {
        if (server?.isRunning == true) return null
        if (currentToken.isBlank()) init(context)
        _state.value = _state.value.copy(isStarting = true, error = null)
        try {
            val home = homeDir()
            val backend: FileBackend = if (FlavorConfig.IS_ROOT_FLAVOR) {
                if (!RootExecutor.isRootAvailable()) {
                    return fail("Akses root belum diberikan. File manager flavor root membutuhkan root untuk membaca home rootfs.")
                }
                RootShellFileBackend(home)
            } else {
                DirectFileBackend(home)
            }
            val scope = HomeScope(home, backend)
            if (!scope.homeExists()) {
                return fail(
                    "Folder home rootfs belum ada: ${home.absolutePath}. " +
                        "Pasang rootfs DevBox dulu, server tidak dialihkan ke folder lain."
                )
            }
            val stagingDir = File(context.cacheDir, "file_server_staging")
            val newServer = HttpFileServer(
                port = PORT,
                scope = scope,
                backend = backend,
                tokenProvider = { currentToken },
                stagingDir = stagingDir,
                log = { message -> AppLogger.i("FileServer", message) }
            )
            try {
                newServer.start()
            } catch (e: IOException) {
                return fail(
                    "Gagal bind 127.0.0.1:$PORT (${e.message ?: "port dipakai proses lain"}). " +
                        "Matikan layanan yang memakai port itu lalu coba lagi."
                )
            }
            server = newServer
            _state.value = _state.value.copy(
                isRunning = true,
                isStarting = false,
                homePath = home.absolutePath,
                error = null
            )
            return null
        } catch (e: Exception) {
            AppLogger.e("FileServer", "Gagal menyalakan file server", e)
            return fail("Gagal menyalakan server: ${e.message ?: e.javaClass.simpleName}")
        }
    }

    fun stop() {
        server?.stop()
        server = null
        _state.value = _state.value.copy(isRunning = false, isStarting = false)
    }

    private fun fail(message: String): String {
        _state.value = _state.value.copy(
            isRunning = false,
            isStarting = false,
            homePath = homeDir().absolutePath,
            error = message
        )
        return message
    }
}
