package io.github.leerumax.hassclock

import android.app.Application
import io.github.leerumax.hassclock.compat.Tls

/**
 * Added by the Android 5.1 backport: installs the TLS compatibility layer
 * (Let's Encrypt roots + TLS 1.2) before any service, receiver or activity runs.
 */
class HassClockApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        Tls.install(this)
    }
}
