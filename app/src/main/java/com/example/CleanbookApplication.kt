package com.example

import android.app.Application

/**
 * Lightweight Application entry point:
 * - Installs global uncaught exception handler immediately so any startup error is captured & displayed.
 * - Keeps startup fast with zero heavy disk or native I/O on the Main Thread.
 */
class CleanbookApplication : Application() {

    override fun onCreate() {
        super.onCreate()
        CrashReportStore.installUncaughtExceptionHandler(this)
    }
}
