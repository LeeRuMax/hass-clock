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
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.leerumax.hassclock.alarm.AlarmScheduler
import io.github.leerumax.hassclock.alarm.AlarmService
import io.github.leerumax.hassclock.data.ClockStore
import io.github.leerumax.hassclock.ui.components.HaIcons
import io.github.leerumax.hassclock.ui.theme.HaBlue
import io.github.leerumax.hassclock.ui.theme.HaError
import io.github.leerumax.hassclock.ui.theme.HassClockTheme
import io.github.leerumax.hassclock.ui.theme.SunriseAmber
import io.github.leerumax.hassclock.util.LocaleHelper
import kotlinx.coroutines.delay
import java.time.LocalDate
import java.time.LocalTime
import java.time.format.DateTimeFormatter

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
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(closeReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            @Suppress("DEPRECATION")
            registerReceiver(closeReceiver, filter)
        }

        val nowTime = LocalTime.now()
        val timeText = alarm?.formattedTime() ?: "%02d:%02d".format(nowTime.hour, nowTime.minute)
        val dateText = LocalDate.now().format(DateTimeFormatter.ofPattern("EEE d MMM", LocaleHelper.activeLocale(this)))
        val label = alarm?.label?.ifBlank { getString(R.string.alarm_single) } ?: getString(R.string.alarm_single)
        val canSnooze = alarm?.snoozeEnabled ?: true
        val snoozeMin = alarm?.snoozeMinutes ?: 10
        val nfcName = alarm?.requireNfcTagName?.ifBlank { requiredNfcTagId } ?: ""
        val haButtonActive = settings.buttonConfig.enabled && store.current.haConfig.isConfigured
        val haButtonLabel = alarm?.buttonNameOverride?.ifBlank { settings.buttonConfig.friendlyName }.orEmpty()

        setContent {
            HassClockTheme {
                var holdingBypass by remember { mutableStateOf(false) }
                var holdProgress by remember { mutableFloatStateOf(0f) }

                LaunchedEffect(holdingBypass) {
                    if (holdingBypass) {
                        val totalMs = 5000L
                        val stepMs = 50L
                        var elapsed = 0L
                        while (holdingBypass && elapsed < totalMs) {
                            delay(stepMs)
                            elapsed += stepMs
                            holdProgress = (elapsed.toFloat() / totalMs.toFloat()).coerceIn(0f, 1f)
                        }
                        if (holdingBypass && elapsed >= totalMs) {
                            sendServiceAction(AlarmService.ACTION_DISMISS)
                        }
                    } else {
                        holdProgress = 0f
                    }
                }

                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(
                            Brush.verticalGradient(
                                listOf(Color(0xFF0D1821), Color(0xFF111C26), Color(0xFF1C2733))
                            )
                        )
                        .systemBarsPadding()
                        .padding(28.dp),
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        modifier = Modifier.align(Alignment.TopCenter).padding(top = 56.dp),
                    ) {
                        Text(label, style = MaterialTheme.typography.headlineSmall, color = Color.White.copy(alpha = 0.9f))
                        Spacer(Modifier.height(8.dp))
                        Text(timeText, fontSize = 84.sp, fontWeight = FontWeight.Light, color = Color.White)
                        Text(dateText, style = MaterialTheme.typography.titleMedium, color = Color.White.copy(alpha = 0.72f))
                        if (speakerLabelState.isNotBlank()) {
                            Spacer(Modifier.height(14.dp))
                            Surface(
                                color = HaBlue.copy(alpha = 0.18f),
                                shape = RoundedCornerShape(10.dp),
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp),
                                ) {
                                    Icon(HaIcons.Speaker, contentDescription = null, tint = HaBlue, modifier = Modifier.size(16.dp))
                                    Spacer(Modifier.width(6.dp))
                                    Text(text = speakerLabelState, color = Color.White)
                                }
                            }
                        }
                        if (haButtonActive) {
                            Spacer(Modifier.height(8.dp))
                            Surface(
                                color = Color.White.copy(alpha = 0.08f),
                                shape = RoundedCornerShape(8.dp),
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
                                ) {
                                    Icon(HaIcons.HomeAssistant, contentDescription = null, tint = HaBlue, modifier = Modifier.size(14.dp))
                                    Spacer(Modifier.width(6.dp))
                                    Text(
                                        text = haButtonLabel.ifBlank { stringResource(R.string.alarm_ringing_ha_button_active) },
                                        style = MaterialTheme.typography.labelMedium,
                                        color = Color.White.copy(alpha = 0.8f),
                                    )
                                }
                            }
                        }
                    }

                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(14.dp),
                        modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(bottom = 36.dp),
                    ) {
                        if (requiredNfcTagId.isNotBlank()) {
                            Surface(
                                color = SunriseAmber.copy(alpha = 0.16f),
                                shape = RoundedCornerShape(14.dp),
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Column(
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
                                ) {
                                    Text(
                                        text = stringResource(R.string.alarm_ringing_scan_nfc),
                                        style = MaterialTheme.typography.titleMedium,
                                        fontWeight = FontWeight.SemiBold,
                                        color = SunriseAmber,
                                    )
                                    Spacer(Modifier.height(2.dp))
                                    Text(
                                        text = nfcName,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = Color.White.copy(alpha = 0.85f),
                                    )
                                    if (nfcFeedback.isNotBlank()) {
                                        Spacer(Modifier.height(4.dp))
                                        Text(
                                            text = nfcFeedback,
                                            style = MaterialTheme.typography.labelMedium,
                                            color = HaError,
                                        )
                                    }
                                }
                            }

                            // 5-second hold emergency dismiss so the user is never locked out away from home
                            Surface(
                                shape = RoundedCornerShape(14.dp),
                                color = Color.White.copy(alpha = 0.10f),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(54.dp)
                                    .pointerInput(Unit) {
                                        awaitEachGesture {
                                            awaitFirstDown(requireUnconsumed = false)
                                            holdingBypass = true
                                            waitForUpOrCancellation()
                                            holdingBypass = false
                                        }
                                    },
                            ) {
                                Box(Modifier.fillMaxSize()) {
                                    if (holdProgress > 0f) {
                                        Box(
                                            Modifier
                                                .fillMaxHeight()
                                                .fillMaxWidth(holdProgress)
                                                .background(HaBlue.copy(alpha = 0.45f))
                                        )
                                    }
                                    Text(
                                        text = stringResource(R.string.alarm_ringing_hold_emergency),
                                        style = MaterialTheme.typography.labelLarge,
                                        color = Color.White.copy(alpha = 0.85f),
                                        modifier = Modifier.align(Alignment.Center),
                                    )
                                }
                            }
                        } else {
                            Button(
                                onClick = { sendServiceAction(AlarmService.ACTION_DISMISS) },
                                shape = RoundedCornerShape(14.dp),
                                colors = ButtonDefaults.buttonColors(containerColor = HaBlue, contentColor = Color(0xFF001E2E)),
                                modifier = Modifier.fillMaxWidth().height(64.dp),
                            ) {
                                Text(stringResource(R.string.alarm_ringing_dismiss), fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
                            }
                        }

                        if (canSnooze) {
                            OutlinedButton(
                                onClick = { sendServiceAction(AlarmService.ACTION_SNOOZE) },
                                shape = RoundedCornerShape(14.dp),
                                colors = ButtonDefaults.outlinedButtonColors(contentColor = Color.White),
                                modifier = Modifier.fillMaxWidth().height(56.dp),
                            ) {
                                Text(stringResource(R.string.alarm_ringing_snooze_min, snoozeMin), fontSize = 16.sp)
                            }
                        }
                    }
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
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
