package com.arbdev.devbox

import android.app.Application
import com.arbdev.devbox.backend.DevBoxTerminalBackend
import com.arbdev.devbox.backend.backendModule
import org.koin.android.ext.koin.androidContext
import org.koin.android.ext.koin.androidLogger
import org.koin.core.context.startKoin
import org.koin.core.logger.Level
import org.koin.dsl.module

val devBoxAppModule = module {
    // Definisi dependensi Koin untuk arsitektur terstruktur & bebas memory leak
    single { com.arbdev.devbox.data.ChrootManager }
    single { com.arbdev.devbox.terminal.TerminalSessionManager }
}

class DevBoxApplication : Application() {

    companion object {
        lateinit var instance: DevBoxApplication
            private set
    }

    override fun onCreate() {
        super.onCreate()
        instance = this
        // Engine terminal (:terminal-engine) menerima backend host di sini,
        // sebelum sesi pertama bisa dibuat dari Activity/Service mana pun.
        com.arbdev.devbox.terminal.TerminalSessionManager.installBackend(DevBoxTerminalBackend)
        // File manager: muat token saja, server tetap mati sampai dinyalakan dari UI.
        com.arbdev.devbox.data.ChrootManager.init(this)
        com.arbdev.devbox.fileserver.FileServerManager.init(this)
        try {
            startKoin {
                androidLogger(Level.ERROR)
                androidContext(this@DevBoxApplication)
                modules(devBoxAppModule, backendModule)
            }
        } catch (_: Exception) {}
    }
}
