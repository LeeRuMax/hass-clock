package io.github.leerumax.hassclock.sleep

import io.github.leerumax.hassclock.compat.Compat
import android.app.AutomaticZenRule
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.service.notification.Condition
import android.service.notification.ZenDeviceEffects
import android.service.notification.ZenPolicy
import io.github.leerumax.hassclock.MainActivity
import io.github.leerumax.hassclock.R
import io.github.leerumax.hassclock.data.ClockStore
import io.github.leerumax.hassclock.ha.HaClient
import io.github.leerumax.hassclock.ha.HassClockBridge
import io.github.leerumax.hassclock.model.BedtimeConfig
import io.github.leerumax.hassclock.util.LocaleHelper
import io.github.leerumax.hassclock.widget.ClockWidgets
import java.util.concurrent.Executors

/**
 * Coordinates Sleep / Night Mode across three layers:
 * 1. Android Native Sleep Mode (Android 15+ AutomaticZenRule TYPE_BEDTIME with ZenDeviceEffects:
 *    DND, Grayscale, Dark Mode, Dim Wallpaper, Suppress AOD; DND fallback on older Android).
 * 2. Samsung Modes & Routines bridge: posts a silent notification with explicit keywords
 *    ("Sleep Mode ON" / "Sleep Mode OFF") so Samsung Routines can automatically toggle Samsung's
 *    built-in Sleep Mode (App restrictions + Eye Comfort Shield 100%) with zero privileged hacks,
 *    plus a direct shortcut to Samsung's Bedtime Mode settings screen.
 * 3. Home Assistant Bedtime / Wake routines (scenes, scripts, input_booleans).
 */
object SleepModeController {

    const val ROUTINE_CHANNEL_ID = "hassclock_samsung_routine_bridge_v2"
    const val SAMSUNG_SLEEP_MODE_ID = 100
    private const val ROUTINE_NOTIF_ID = 4910
    private const val RULE_PREF = "hass_clock_zen_rule_id"
    private val CONDITION_URI: Uri = Uri.parse("condition://io.github.leerumax.hassclock/bedtime")
    private val ioExecutor = Executors.newSingleThreadExecutor()

    /** Reads Samsung Modes & Routines public Settings.Global mode_id (100 = Sleep Mode, 0 = none). */
    fun isSamsungSleepModeActive(context: Context): Boolean {
        return runCatching {
            Settings.Global.getInt(context.contentResolver, "mode_id", 0) == SAMSUNG_SLEEP_MODE_ID
        }.getOrDefault(false)
    }

    /** True when either HassClock's sleep mode or (with Samsung bridge enabled) Samsung Sleep Mode is active. */
    fun isEffectiveSleepModeActive(context: Context, cfg: BedtimeConfig): Boolean {
        return cfg.sleepModeActiveNow || (cfg.samsungRoutineBridge && isSamsungSleepModeActive(context))
    }

    fun hasNotificationPolicyAccess(context: Context): Boolean = Compat.hasNotificationPolicyAccess(context)

    /** Turns off Android Do Not Disturb immediately when an alarm rings (works offline & without HA). */
    fun disableDndOnAlarm(context: Context): Boolean {
        return runCatching {
            if (!Compat.hasNotificationPolicyAccess(context)) return false
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            if (nm.currentInterruptionFilter != NotificationManager.INTERRUPTION_FILTER_ALL) {
                nm.setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_ALL)
            }
            true
        }.getOrDefault(false)
    }

    fun openNotificationPolicySettings(context: Context) {
        // API 22 has no per-app DND access screen: fall back to the Sound & notification settings.
        val action = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS
        } else {
            Settings.ACTION_SOUND_SETTINGS
        }
        val i = Intent(action).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        runCatching { context.startActivity(i) }
    }

    fun isSamsungRoutinesInstalled(context: Context): Boolean {
        return runCatching {
            context.packageManager.getPackageInfo("com.samsung.android.app.routines", 0)
            true
        }.getOrDefault(false)
    }

    fun openSamsungSleepMode(context: Context): Boolean {
        val intents = listOf(
            Intent("com.samsung.android.app.routines.LAUNCH_BEDTIME_MODE").apply {
                setPackage("com.samsung.android.app.routines")
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            },
            Intent("android.settings.BEDTIME_SETTINGS").apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            },
            context.packageManager.getLaunchIntentForPackage("com.samsung.android.app.routines")?.apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            },
        ).filterNotNull()
        for (i in intents) {
            if (runCatching { context.startActivity(i); true }.getOrDefault(false)) return true
        }
        return false
    }

    fun openSamsungRoutinesTab(context: Context): Boolean {
        val intents = listOf(
            Intent("com.samsung.android.app.routines.action.LAUNCH_ROUTINE_TAB").apply {
                setPackage("com.samsung.android.app.routines")
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            },
            context.packageManager.getLaunchIntentForPackage("com.samsung.android.app.routines")?.apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            },
        ).filterNotNull()
        for (i in intents) {
            if (runCatching { context.startActivity(i); true }.getOrDefault(false)) return true
        }
        return false
    }

    fun setSleepMode(context: Context, enable: Boolean, runHaActions: Boolean = true) {
        val appCtx = context.applicationContext
        val store = ClockStore.get(appCtx)
        val cfg = store.current.bedtime
        store.setSleepModeActive(enable)

        applyAndroidBedtimeMode(appCtx, cfg, enable)
        HassClockBridge.pushEvent(appCtx, if (enable) "bedtime_on" else "bedtime_off")

        if (cfg.samsungRoutineBridge) {
            postSamsungRoutineBridgeNotification(appCtx, enable)
        }

        if (runHaActions) {
            val actions = if (enable) cfg.haBedtimeActions else cfg.haWakeActions
            val haCfg = store.current.haConfig
            val settings = store.current.settings
            if (actions.isNotEmpty() && haCfg.isConfigured) {
                ioExecutor.execute {
                    val allowed = !settings.homeOnlyExternalSpeakers ||
                        HaClient.isUserAtHome(haCfg, settings.personEntityId, homeOnlyExternal = true)
                    if (allowed) {
                        HaClient.executeActions(haCfg, actions, allowExternal = !settings.homeOnlyExternalSpeakers)
                    }
                }
            }
        }

        ClockWidgets.updateAll(appCtx)
    }

    private fun applyAndroidBedtimeMode(context: Context, cfg: BedtimeConfig, enable: Boolean) {
        if (!Compat.hasNotificationPolicyAccess(context)) return
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM) { // Android 15+ (API 35+)
            runCatching {
                val prefs = context.getSharedPreferences("hass_clock_zen", Context.MODE_PRIVATE)
                var ruleId = prefs.getString(RULE_PREF, null)
                val existing = ruleId?.let { nm.getAutomaticZenRule(it) }

                val zenPolicy = ZenPolicy.Builder()
                    .disallowAllSounds()
                    .allowAlarms(true)
                    .allowMedia(true)
                    .allowPriorityChannels(true)
                    .build()

                val effects = ZenDeviceEffects.Builder()
                    .setShouldDisplayGrayscale(cfg.enableGrayscale)
                    .setShouldUseNightMode(cfg.enableDarkMode)
                    .setShouldDimWallpaper(cfg.enableDimWallpaper)
                    .setShouldSuppressAmbientDisplay(cfg.suppressAmbientDisplay)
                    .build()

                val filter = if (cfg.enableDnd) {
                    NotificationManager.INTERRUPTION_FILTER_PRIORITY
                } else {
                    NotificationManager.INTERRUPTION_FILTER_ALL
                }

                val lctx = LocaleHelper.localizedContext(context)
                val rule = AutomaticZenRule.Builder(lctx.getString(R.string.sleep_zen_rule_name), CONDITION_URI)
                    .setType(AutomaticZenRule.TYPE_BEDTIME)
                    .setInterruptionFilter(filter)
                    .setZenPolicy(zenPolicy)
                    .setDeviceEffects(effects)
                    .setConfigurationActivity(ComponentName(context, MainActivity::class.java))
                    .setManualInvocationAllowed(true)
                    .setEnabled(true)
                    .build()

                if (existing == null) {
                    ruleId = nm.addAutomaticZenRule(rule)
                    prefs.edit().putString(RULE_PREF, ruleId).apply()
                } else {
                    nm.updateAutomaticZenRule(ruleId!!, rule)
                }

                if (ruleId != null) {
                    val cond = Condition(
                        CONDITION_URI,
                        lctx.getString(if (enable) R.string.sleep_zen_active else R.string.sleep_zen_off),
                        if (enable) Condition.STATE_TRUE else Condition.STATE_FALSE,
                    )
                    nm.setAutomaticZenRuleState(ruleId, cond)
                }
            }.onFailure {
                // Fallback to classic DND if OEM restricts AutomaticZenRule updates
                applyLegacyDnd(nm, cfg, enable)
            }
        } else {
            applyLegacyDnd(nm, cfg, enable)
        }
    }

    private fun applyLegacyDnd(nm: NotificationManager, cfg: BedtimeConfig, enable: Boolean) {
        if (!cfg.enableDnd) return
        runCatching {
            nm.setInterruptionFilter(
                if (enable) NotificationManager.INTERRUPTION_FILTER_PRIORITY
                else NotificationManager.INTERRUPTION_FILTER_ALL
            )
        }
    }

    private fun postSamsungRoutineBridgeNotification(context: Context, enable: Boolean) {
        val lctx = LocaleHelper.localizedContext(context)
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        // IMPORTANCE_DEFAULT with sound=null & vibration=false keeps the notification completely silent
        // while ensuring Samsung Modes & Routines reliably receives the "Notification received" trigger.
        Compat.createChannel(context) {
            NotificationChannel(
                ROUTINE_CHANNEL_ID,
                lctx.getString(R.string.sleep_samsung_channel_name),
                NotificationManager.IMPORTANCE_DEFAULT,
            ).apply {
                setSound(null, null)
                enableVibration(false)
                setShowBadge(false)
                description = lctx.getString(R.string.sleep_samsung_channel_desc)
            }
        }

        val pi = PendingIntent.getActivity(
            context,
            4911,
            Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        // Keep exact English trigger keywords in title so Samsung Modes & Routines rules always match
        val title = if (enable) "Sleep Mode ON" else "Sleep Mode OFF"
        val text = lctx.getString(
            if (enable) R.string.sleep_samsung_bedtime_started else R.string.sleep_samsung_wakeup
        )

        val builder = Compat.notificationBuilder(context, ROUTINE_CHANNEL_ID, NotificationManager.IMPORTANCE_DEFAULT)
            .setSmallIcon(R.drawable.ic_notif_alarm)
            .setContentTitle(title)
            .setContentText(text)
            .setContentIntent(pi)
            .setOnlyAlertOnce(false)
            .setAutoCancel(true)
        // setTimeoutAfter is API 26. Pre-Oreo, the notification simply stays until auto-cancel/next post.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) builder.setTimeoutAfter(8_000L)
        val notif = builder.build()

        runCatching {
            nm.cancel(ROUTINE_NOTIF_ID)
            nm.notify(ROUTINE_NOTIF_ID, notif)
        }
    }
}
