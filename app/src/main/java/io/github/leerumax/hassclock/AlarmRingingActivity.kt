package io.github.leerumax.hassclock

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.nfc.NfcAdapter
import android.nfc.Tag
import android.os.Build
import android.os.Bundle
import android.view.KeyEvent
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.core.content.ContextCompat
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.github.leerumax.hassclock.alarm.AlarmScheduler
import io.github.leerumax.hassclock.alarm.AlarmService
import io.github.leerumax.hassclock.data.ClockStore
import io.github.leerumax.hassclock.media.NowPlaying
import io.github.leerumax.hassclock.ui.screens.ClockHeader
import io.github.leerumax.hassclock.ui.screens.ClockInline
import io.github.leerumax.hassclock.ui.screens.PlayerCard
import io.github.leerumax.hassclock.ui.screens.PlayerUi
import io.github.leerumax.hassclock.ui.screens.RingingControls
import io.github.leerumax.hassclock.ui.theme.HassClockTheme
import io.github.leerumax.hassclock.util.LocaleHelper
import kotlinx.coroutines.delay
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import kotlin.time.Duration.Companion.milliseconds

class AlarmRingingActivity : ComponentActivity() {

    private var alarmId: String = ""
    private var requiredNfcTagId: String = ""
    private var nfcAdapter: NfcAdapter? = null
    private var nfcFeedback by mutableStateOf("")
    private var speakerLabelState by mutableStateOf("")

    private val closeReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                AlarmService.ACTION_SPEAKER_LABEL_UPDATED -> {
                    val next = intent.getStringExtra(AlarmService.EXTRA_SPEAKER_LABEL).orEmpty()
                    if (next.isNotBlank()) speakerLabelState = next
                }
                else -> finish()
            }
        }
    }

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(LocaleHelper.wrap(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            setShowWhenLocked(true)
            setTurnScreenOn(true)
        } else {
            // API 22–26: the manifest attributes don't exist yet, use the legacy window flags.
            @Suppress("DEPRECATION")
            window.addFlags(
                WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or
                    WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON
            )
        }
        @Suppress("DEPRECATION")
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        alarmId = intent.getStringExtra(AlarmScheduler.EXTRA_ALARM_ID) ?: ""
        speakerLabelState = intent.getStringExtra(AlarmService.EXTRA_SPEAKER_LABEL) ?: ""
        val store = ClockStore.get(this)
        val alarm = store.findAlarm(alarmId)
        val settings = store.current.settings
        requiredNfcTagId = alarm?.requireNfcTagId?.trim().orEmpty()
        nfcAdapter = runCatching { NfcAdapter.getDefaultAdapter(this) }.getOrNull()

        val filter = IntentFilter().apply {
            addAction(AlarmService.ACTION_RINGING_CLOSED)
            addAction(AlarmService.ACTION_SPEAKER_LABEL_UPDATED)
        }
        ContextCompat.registerReceiver(this, closeReceiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)

        val label = alarm?.label?.ifBlank { getString(R.string.alarm_single) } ?: getString(R.string.alarm_single)
        val canSnooze = alarm?.snoozeEnabled ?: true
        val snoozeMin = alarm?.snoozeMinutes ?: 10
        val nfcName = alarm?.requireNfcTagName?.ifBlank { requiredNfcTagId } ?: ""
        val haButtonActive = settings.buttonConfig.enabled && store.current.haConfig.isConfigured
        val haButtonLabel = alarm?.buttonNameOverride?.ifBlank { settings.buttonConfig.friendlyName }.orEmpty()
        // Shown in the player card until the service publishes real "now playing" metadata.
        val plannedSoundTitle = alarm?.let { a -> a.spotifyTitle.ifBlank { a.ringtoneTitle } }.orEmpty()
        val locale = LocaleHelper.activeLocale(this)

        setContent {
            HassClockTheme {
                var holdingBypass by remember { mutableStateOf(false) }
                var holdProgress by remember { mutableFloatStateOf(0f) }
                val nowPlaying by NowPlaying.state.collectAsState()

                // Current time (not the alarm's trigger time), refreshed on each second boundary.
                var now by remember { mutableStateOf(LocalDateTime.now()) }
                LaunchedEffect(Unit) {
                    while (true) {
                        now = LocalDateTime.now()
                        delay((1000L - (System.currentTimeMillis() % 1000L)).milliseconds)
                    }
                }
                val timeText = "%02d:%02d".format(now.hour, now.minute)
                val dateText = remember(now.toLocalDate(), locale) {
                    now.toLocalDate().format(DateTimeFormatter.ofPattern("EEE d MMM", locale))
                }

                LaunchedEffect(holdingBypass) {
                    if (holdingBypass) {
                        val totalMs = 5000L
                        val stepMs = 50L
                        var elapsed = 0L
                        while (holdingBypass && elapsed < totalMs) {
                            delay(stepMs.milliseconds)
                            elapsed += stepMs
                            holdProgress = (elapsed.toFloat() / totalMs.toFloat()).coerceIn(0f, 1f)
                        }
                        if (holdingBypass) {
                            sendServiceAction(AlarmService.ACTION_DISMISS)
                        }
                    } else {
                        holdProgress = 0f
                    }
                }

                val player = PlayerUi(
                    info = nowPlaying,
                    fallbackTitle = plannedSoundTitle,
                    speakerLabel = speakerLabelState,
                )
                val controls: @Composable (Boolean, Dp) -> Unit = { horizontal, buttonHeight ->
                    RingingControls(
                        requiredNfc = requiredNfcTagId.isNotBlank(),
                        nfcName = nfcName,
                        nfcFeedback = nfcFeedback,
                        holdProgress = holdProgress,
                        onHoldChange = { holdingBypass = it },
                        canSnooze = canSnooze,
                        snoozeMin = snoozeMin,
                        onDismiss = { sendServiceAction(AlarmService.ACTION_DISMISS) },
                        onSnooze = { sendServiceAction(AlarmService.ACTION_SNOOZE) },
                        horizontal = horizontal,
                        buttonHeight = buttonHeight,
                    )
                }

                BoxWithConstraints(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(
                            Brush.verticalGradient(
                                listOf(Color(0xFF0D1821), Color(0xFF111C26), Color(0xFF1C2733))
                            )
                        )
                        .safeDrawingPadding(),
                ) {
                    val landscape = this.maxWidth > this.maxHeight
                    if (landscape) {
                        // Landscape, two bands (height ratio 1:3):
                        //  1. current time + date side by side (no alarm label), Dismiss, Snooze;
                        //  2. the player (cover on the left, text on the right).
                        Column(modifier = Modifier.fillMaxSize().padding(horizontal = 24.dp, vertical = 12.dp)) {
                            BoxWithConstraints(
                                modifier = Modifier.weight(3f).fillMaxWidth(),
                                contentAlignment = Alignment.CenterStart,
                            ) {
                                // Cover as tall as the band (capped), text uses the remaining width.
                                val artSize = minOf(this.maxHeight, this.maxWidth * 0.4f).coerceIn(0.dp, 320.dp)
                                PlayerCard(player, artSize = artSize, horizontal = true)
                            }
                            Spacer(Modifier.height(12.dp))
                            BoxWithConstraints(
                                modifier = Modifier.weight(1f).fillMaxWidth(),
                                contentAlignment = Alignment.CenterStart,
                            ) {
                                val rowHeight = this.maxHeight
                                // Time digits sized from the band height (~62 %), kept readable on any screen.
                                val timeSize = with(LocalDensity.current) { (rowHeight * 0.62f).coerceIn(28.dp, 72.dp).toSp() }
                                val buttonHeight = rowHeight.coerceIn(44.dp, 64.dp)
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(20.dp),
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    ClockInline(
                                        timeText = timeText,
                                        dateText = dateText,
                                        timeSize = timeSize,
                                        haButtonActive = haButtonActive,
                                        haButtonLabel = haButtonLabel,
                                    )
                                    Box(Modifier.weight(1f)) { controls(true, buttonHeight) }
                                }
                            }
                        }
                    } else {
                        // Portrait: clock on top, player in the middle (cover fills the free space), buttons at the bottom.
                        Column(
                            modifier = Modifier.fillMaxSize().padding(horizontal = 24.dp, vertical = 20.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            ClockHeader(
                                label = label,
                                timeText = timeText,
                                dateText = dateText,
                                landscape = false,
                                haButtonActive = haButtonActive,
                                haButtonLabel = haButtonLabel,
                            )
                            BoxWithConstraints(
                                modifier = Modifier.weight(1f).fillMaxWidth().padding(vertical = 16.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                // Leave ~150 dp under the cover for title (2 lines) / artist / album / speaker chip.
                                // Below 56 dp the cover is hidden and only the text is shown (very small screens).
                                val art = minOf(this.maxWidth * 0.78f, this.maxHeight - 150.dp).coerceIn(0.dp, 320.dp)
                                PlayerCard(player, artSize = art, horizontal = false)
                            }
                            controls(false, 64.dp)
                        }
                    }
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        // The ringing screen is visible: the service replaces the heads-up notification by a quiet one.
        runCatching {
            startService(Intent(this, AlarmService::class.java).apply {
                action = AlarmService.ACTION_RINGING_SHOWN
                putExtra(AlarmScheduler.EXTRA_ALARM_ID, alarmId)
            })
        }
        if (requiredNfcTagId.isNotBlank()) {
            val pi = PendingIntent.getActivity(
                this,
                0,
                Intent(this, javaClass).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
                PendingIntent.FLAG_MUTABLE,
            )
            runCatching { nfcAdapter?.enableForegroundDispatch(this, pi, null, null) }
        }
    }

    override fun onPause() {
        runCatching { nfcAdapter?.disableForegroundDispatch(this) }
        super.onPause()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        val tagId = extractNfcTagHex(intent) ?: return
        if (requiredNfcTagId.isNotBlank()) {
            if (tagId.equals(requiredNfcTagId, ignoreCase = true)) {
                sendServiceAction(AlarmService.ACTION_DISMISS)
            } else {
                nfcFeedback = getString(R.string.alarm_ringing_wrong_nfc, tagId)
            }
        }
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        if (keyCode == KeyEvent.KEYCODE_VOLUME_DOWN || keyCode == KeyEvent.KEYCODE_VOLUME_UP) {
            return when (ClockStore.get(this).current.settings.volumeButtonAction) {
                "snooze" -> { sendServiceAction(AlarmService.ACTION_SNOOZE); true }
                "dismiss" -> {
                    if (requiredNfcTagId.isBlank()) {
                        sendServiceAction(AlarmService.ACTION_DISMISS)
                        true
                    } else {
                        super.onKeyDown(keyCode, event)
                    }
                }
                else -> super.onKeyDown(keyCode, event)
            }
        }
        return super.onKeyDown(keyCode, event)
    }

    private fun sendServiceAction(action: String) {
        startService(Intent(this, AlarmService::class.java).apply {
            this.action = action
            putExtra(AlarmScheduler.EXTRA_ALARM_ID, alarmId)
        })
        finish()
    }

    override fun onDestroy() {
        runCatching { unregisterReceiver(closeReceiver) }
        super.onDestroy()
    }

    companion object {
        fun extractNfcTagHex(intent: Intent?): String? {
            if (intent == null) return null
            val tag = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                intent.getParcelableExtra(NfcAdapter.EXTRA_TAG, Tag::class.java)
            } else {
                @Suppress("DEPRECATION")
                intent.getParcelableExtra(NfcAdapter.EXTRA_TAG)
            } ?: return null
            val bytes = tag.id ?: return null
            if (bytes.isEmpty()) return null
            return bytes.joinToString(":") { "%02X".format(it) }
        }
    }
}
