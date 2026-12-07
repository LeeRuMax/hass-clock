package io.github.leerumax.hassclock.compat

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Vibrator

/**
 * Android 5.1 (API 22) backport helpers.
 *
 * Every call site that used an API newer than Lollipop MR1 goes through here so the
 * version checks live in one place. On API 26+ behaviour is identical to upstream.
 */
object Compat {

    /** Notification channels only exist on API 26+. Below that this is a no-op. */
    fun createChannel(context: Context, channel: () -> NotificationChannel) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.createNotificationChannel(channel())
        }
    }

    /**
     * Notification.Builder(context, channelId) is API 26. On older releases the channel
     * importance is emulated with the legacy priority (PRIORITY_MAX for IMPORTANCE_HIGH).
     *
     * @param importance a NotificationManager.IMPORTANCE_* value matching the channel.
     */
    @Suppress("DEPRECATION")
    fun notificationBuilder(context: Context, channelId: String, importance: Int): Notification.Builder {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            return Notification.Builder(context, channelId)
        }
        val b = Notification.Builder(context)
        when {
            importance >= NotificationManager.IMPORTANCE_HIGH ->
                b.setPriority(Notification.PRIORITY_MAX)
            importance == NotificationManager.IMPORTANCE_DEFAULT ->
                b.setPriority(Notification.PRIORITY_DEFAULT)
            importance == NotificationManager.IMPORTANCE_LOW ->
                b.setPriority(Notification.PRIORITY_LOW)
            else ->
                b.setPriority(Notification.PRIORITY_MIN)
        }
        return b
    }

    /** Notification.Action.Builder(Icon, …) is API 23; the int-icon overload exists since API 20. */
    @Suppress("DEPRECATION")
    fun action(title: CharSequence, pi: PendingIntent): Notification.Action =
        Notification.Action.Builder(0, title, pi).build()

    /** startForegroundService() is API 26; before that a plain startService() is correct. */
    fun startForegroundService(context: Context, intent: Intent) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            context.startForegroundService(intent)
        } else {
            context.startService(intent)
        }
    }

    /**
     * Starts a (foreground) service from an alarm BroadcastReceiver while holding a short
     * wake lock, so the CPU cannot go back to sleep between onReceive() returning and the
     * service acquiring its own wake lock (classic pre-Oreo "wakeful receiver" pattern).
     */
    fun startWakefulService(context: Context, intent: Intent, tag: String) {
        runCatching {
            val pm = context.getSystemService(Context.POWER_SERVICE) as android.os.PowerManager
            pm.newWakeLock(android.os.PowerManager.PARTIAL_WAKE_LOCK, "HassClock:$tag").acquire(30_000L)
        }
        startForegroundService(context, intent)
    }

    /** stopForeground(int) is API 24. */
    @Suppress("DEPRECATION")
    fun stopForegroundRemove(service: Service) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            service.stopForeground(Service.STOP_FOREGROUND_REMOVE)
        } else {
            service.stopForeground(true)
        }
    }

    // Note: PendingIntent.FLAG_IMMUTABLE (API 23) / FLAG_MUTABLE (API 31) are compile-time
    // int constants occupying bits unused on API 22, so the platform simply ignores them.

    /**
     * setExactAndAllowWhileIdle / setAndAllowWhileIdle are API 23 (Doze). On API 22 there
     * is no Doze, so setExact / set wake the device just as reliably.
     */
    fun setExactAllowWhileIdle(am: AlarmManager, type: Int, triggerAtMs: Long, pi: PendingIntent) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            am.setExactAndAllowWhileIdle(type, triggerAtMs, pi)
        } else {
            am.setExact(type, triggerAtMs, pi)
        }
    }

    fun setAllowWhileIdle(am: AlarmManager, type: Int, triggerAtMs: Long, pi: PendingIntent) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            am.setAndAllowWhileIdle(type, triggerAtMs, pi)
        } else {
            am.set(type, triggerAtMs, pi)
        }
    }

    /** VibrationEffect is API 26; the long[] + repeat overload exists since API 1. */
    @Suppress("DEPRECATION")
    fun vibrateWaveform(v: Vibrator, pattern: LongArray, repeat: Int) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            v.vibrate(android.os.VibrationEffect.createWaveform(pattern, repeat))
        } else {
            v.vibrate(pattern, repeat)
        }
    }

    @Suppress("DEPRECATION")
    fun vibrateOneShot(v: Vibrator, ms: Long) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            v.vibrate(android.os.VibrationEffect.createOneShot(ms, android.os.VibrationEffect.DEFAULT_AMPLITUDE))
        } else {
            v.vibrate(ms)
        }
    }

    /** Do-Not-Disturb access via NotificationManager is API 23+. */
    fun hasNotificationPolicyAccess(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return false
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        return nm.isNotificationPolicyAccessGranted
    }
}
