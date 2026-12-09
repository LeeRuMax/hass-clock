package io.github.leerumax.hassclock.util

import android.content.Context
import android.net.wifi.WifiManager
import android.os.Build
import android.os.PowerManager
import android.util.Log
import io.github.leerumax.hassclock.ha.HaClient
import io.github.leerumax.hassclock.model.HaConfig

/**
 * Keeps CPU & Wi-Fi awake across Android Doze / Sleep Mode transitions right before and during
 * Home Assistant wake-up lights, alarms, and dismiss actions.
 */
object NetworkWakeHelper {

    private const val TAG = "NetworkWakeHelper"

    @Suppress("DEPRECATION")
    fun acquireWifiLock(context: Context, tag: String): WifiManager.WifiLock? {
        return runCatching {
            val wm = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
                ?: return null
            val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                WifiManager.WIFI_MODE_FULL_LOW_LATENCY
            } else {
                WifiManager.WIFI_MODE_FULL_HIGH_PERF
            }
            wm.createWifiLock(mode, tag).apply {
                setReferenceCounted(false)
                acquire()
            }
        }.getOrNull()
    }

    fun releaseQuietly(wifiLock: WifiManager.WifiLock?) {
        runCatching {
            if (wifiLock != null && wifiLock.isHeld) wifiLock.release()
        }
    }

    fun releaseQuietly(wakeLock: PowerManager.WakeLock?) {
        runCatching {
            if (wakeLock != null && wakeLock.isHeld) wakeLock.release()
        }
    }

    /**
     * Silently wakes CPU + Wi-Fi and verifies local Home Assistant reachability ~60 seconds before
     * a wake-up light or alarm triggers so the LAN route is already warm when the alarm fires.
     */
    fun warmUpForHa(context: Context, haConfig: HaConfig): Boolean {
        if (!haConfig.isConfigured || haConfig.localUrls().isEmpty()) return false
        val appCtx = context.applicationContext
        val pm = appCtx.getSystemService(Context.POWER_SERVICE) as? PowerManager
        val cpuLock = runCatching {
            pm?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "HassClock:NetWarmup")?.apply {
                setReferenceCounted(false)
                acquire(25_000L)
            }
        }.getOrNull()
        val wifiLock = acquireWifiLock(appCtx, "HassClock:NetWarmupWifi")
        return try {
            val ok = HaClient.isLocalReachable(haConfig, attempts = 4, retryDelayMs = 1500L)
            Log.i(TAG, "Pre-alarm HA network warmup finished: localOk=$ok")
            ok
        } finally {
            releaseQuietly(wifiLock)
            releaseQuietly(cpuLock)
        }
    }
}
