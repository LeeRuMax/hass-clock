package io.github.leerumax.hassclock.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.leerumax.hassclock.R
import io.github.leerumax.hassclock.alarm.TimerService
import io.github.leerumax.hassclock.data.ClockState
import io.github.leerumax.hassclock.data.ClockStore
import io.github.leerumax.hassclock.ha.HassClockBridge
import io.github.leerumax.hassclock.model.TimerItem
import io.github.leerumax.hassclock.model.VoiceAnnounceMode
import io.github.leerumax.hassclock.ui.components.HaIcons
import io.github.leerumax.hassclock.ui.theme.HaBlue
import io.github.leerumax.hassclock.ui.theme.SunriseAmber
import kotlinx.coroutines.delay

@Composable
fun TimersScreen(
    state: ClockState,
    onOpenSettings: () -> Unit,
) {
    val ctx = LocalContext.current
    val store = remember { ClockStore.get(ctx) }
    var nowMs by remember { mutableLongStateOf(System.currentTimeMillis()) }
    var showAddDialog by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        while (true) {
            nowMs = System.currentTimeMillis()
            delay(200L)
        }
    }

    val voiceReady = state.voiceConfig.isReady
    val voiceLabel = when (state.voiceConfig.mode) {
        VoiceAnnounceMode.WEBHOOK -> stringResource(R.string.timers_voice_webhook)
        VoiceAnnounceMode.HA_SATELLITE -> stringResource(R.string.timers_voice_satellite)
        VoiceAnnounceMode.HA_TTS -> stringResource(R.string.timers_voice_tts)
        VoiceAnnounceMode.OFF -> stringResource(R.string.timers_voice_phone_only)
    }

    Box(modifier = Modifier.fillMaxSize()) {
        Column(modifier = Modifier.fillMaxSize().padding(horizontal = 16.dp, vertical = 12.dp)) {
            Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(modifier = Modifier.weight(1f).clickable { onOpenSettings() }) {
                    Text(
                        stringResource(R.string.tab_timers),
                        style = MaterialTheme.typography.headlineMedium,
                        fontWeight = FontWeight.Medium,
                    )
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            imageVector = if (voiceReady) HaIcons.Voice else HaIcons.Phone,
                            contentDescription = null,
                            tint = if (voiceReady) HaBlue else MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(14.dp),
                        )
                        Spacer(Modifier.width(5.dp))
                        Text(
                            text = voiceLabel,
                            style = MaterialTheme.typography.bodySmall,
                            color = if (voiceReady) HaBlue else MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                IconButton(onClick = onOpenSettings) {
                    Icon(
                        Icons.Default.Settings,
                        contentDescription = stringResource(R.string.common_settings),
                        tint = if (state.haConfig.isConfigured) HaBlue else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            Spacer(Modifier.height(10.dp))

            LazyVerticalGrid(
                columns = GridCells.Fixed(2),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
                contentPadding = PaddingValues(bottom = 104.dp),
                modifier = Modifier.weight(1f),
            ) {
                items(state.timers, key = { it.id }) { timer ->
                    TimerCard(
                        timer = timer,
                        nowMs = nowMs,
                        voiceConfigured = voiceReady,
                        onToggleRun = {
                            val now = System.currentTimeMillis()
                            store.updateTimers { list ->
                                list.map { t ->
                                    if (t.id != timer.id) t
                                    else if (t.ringing) t.copy(ringing = false, running = false, remainingMs = t.totalMs, voiceAnnounced = false)
                                    else if (t.running) t.copy(running = false, remainingMs = t.currentRemainingMs(now))
                                    else {
                                        val rem = t.remainingMs.takeIf { it > 0L } ?: t.totalMs
                                        t.copy(running = true, remainingMs = rem, endEpochMs = now + rem, ringing = false, voiceAnnounced = false)
                                    }
                                }
                            }
                            TimerService.sync(ctx)
                            HassClockBridge.pushEventDebounced(ctx, "sync")
                        },
                        onToggleVoice = {
                            store.updateTimers { list ->
                                list.map { t -> if (t.id == timer.id) t.copy(announceViaVoice = !t.announceViaVoice) else t }
                            }
                            HassClockBridge.pushEventDebounced(ctx, "sync")
                        },
                        onAddMinute = {
                            val now = System.currentTimeMillis()
                            store.updateTimers { list ->
                                list.map { t ->
                                    if (t.id != timer.id) t
                                    else if (t.ringing) t.copy(ringing = false, running = true, remainingMs = 60_000L, endEpochMs = now + 60_000L, voiceAnnounced = false)
                                    else if (t.running) t.copy(endEpochMs = t.endEpochMs + 60_000L, totalMs = t.totalMs + 60_000L)
                                    else t.copy(remainingMs = t.remainingMs + 60_000L, totalMs = t.totalMs + 60_000L)
                                }
                            }
                            TimerService.sync(ctx)
                            HassClockBridge.pushEventDebounced(ctx, "sync")
                        },
                        onReset = {
                            store.updateTimers { list ->
                                list.map { t ->
                                    if (t.id != timer.id) t
                                    else t.copy(running = false, ringing = false, remainingMs = t.totalMs, endEpochMs = 0L, voiceAnnounced = false)
                                }
                            }
                            TimerService.sync(ctx)
                            HassClockBridge.pushEventDebounced(ctx, "sync")
                        },
                        onDelete = {
                            store.updateTimers { list -> list.filterNot { it.id == timer.id } }
                            TimerService.sync(ctx)
                            HassClockBridge.pushEventDebounced(ctx, "sync")
                        },
                    )
                }
            }
        }

        FloatingActionButton(
            onClick = { showAddDialog = true },
            containerColor = MaterialTheme.colorScheme.primary,
            contentColor = MaterialTheme.colorScheme.onPrimary,
            shape = RoundedCornerShape(14.dp),
            modifier = Modifier.align(Alignment.BottomEnd).padding(18.dp).size(56.dp),
        ) {
            Icon(Icons.Default.Add, contentDescription = stringResource(R.string.timers_new), modifier = Modifier.size(26.dp))
        }
    }

    if (showAddDialog) {
        NewTimerDialog(
            defaultVoiceAnnounce = state.voiceConfig.announceTimersByDefault && voiceReady,
            voiceConfigured = voiceReady,
            onAdd = { label, totalMs, announce ->
                val now = System.currentTimeMillis()
                store.updateTimers {
                    it + TimerItem(
                        label = label,
                        totalMs = totalMs,
                        remainingMs = totalMs,
                        running = true,
                        endEpochMs = now + totalMs,
                        announceViaVoice = announce,
                    )
                }
                TimerService.sync(ctx)
                HassClockBridge.pushEventDebounced(ctx, "sync")
                showAddDialog = false
            },
            onDismiss = { showAddDialog = false },
        )
    }
}

@Composable
private fun TimerCard(
    timer: TimerItem,
    nowMs: Long,
    voiceConfigured: Boolean,
    onToggleRun: () -> Unit,
    onToggleVoice: () -> Unit,
    onAddMinute: () -> Unit,
    onReset: () -> Unit,
    onDelete: () -> Unit,
) {
    val remMs = timer.currentRemainingMs(nowMs)
    val progress = if (timer.totalMs > 0L) (remMs.toFloat() / timer.totalMs.toFloat()).coerceIn(0f, 1f) else 0f
    val remSec = (remMs + 999L) / 1000L
    val ringColor = when {
        timer.ringing -> SunriseAmber
        timer.running -> MaterialTheme.colorScheme.primary
        else -> MaterialTheme.colorScheme.primary.copy(alpha = 0.45f)
    }
    val trackColor = MaterialTheme.colorScheme.outline
    val borderColor = if (timer.ringing) SunriseAmber else if (timer.running) MaterialTheme.colorScheme.primary.copy(alpha = 0.5f) else MaterialTheme.colorScheme.outline

    Surface(
        color = MaterialTheme.colorScheme.surfaceContainer,
        shape = RoundedCornerShape(12.dp),
        border = BorderStroke(1.dp, borderColor),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier.padding(10.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                Text(
                    text = timer.label.ifBlank { TimerService.formatDuration(timer.totalMs / 1000L) },
                    style = MaterialTheme.typography.titleSmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                if (voiceConfigured) {
                    IconButton(onClick = onToggleVoice, modifier = Modifier.size(28.dp)) {
                        Icon(
                            imageVector = if (timer.announceViaVoice) HaIcons.Voice else HaIcons.Phone,
                            contentDescription = null,
                            tint = if (timer.announceViaVoice) HaBlue else MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(16.dp),
                        )
                    }
                }
                IconButton(onClick = onDelete, modifier = Modifier.size(26.dp)) {
                    Icon(Icons.Default.Close, contentDescription = stringResource(R.string.common_delete), modifier = Modifier.size(15.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }

            Spacer(Modifier.height(4.dp))

            Box(contentAlignment = Alignment.Center, modifier = Modifier.size(124.dp)) {
                Canvas(modifier = Modifier.fillMaxSize()) {
                    val stroke = Stroke(width = 6.dp.toPx(), cap = StrokeCap.Round)
                    drawArc(color = trackColor, startAngle = -90f, sweepAngle = 360f, useCenter = false, style = stroke)
                    drawArc(color = ringColor, startAngle = -90f, sweepAngle = 360f * progress, useCenter = false, style = stroke)
                }
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(
                        text = if (timer.ringing) "00:00" else TimerService.formatDuration(remSec),
                        fontSize = 24.sp,
                        fontWeight = FontWeight.Light,
                    )
                    Spacer(Modifier.height(4.dp))
                    FilledTonalIconButton(onClick = onToggleRun, modifier = Modifier.size(34.dp)) {
                        when {
                            timer.ringing -> Icon(HaIcons.Stop, contentDescription = stringResource(R.string.common_stop), modifier = Modifier.size(18.dp))
                            timer.running -> Icon(HaIcons.Pause, contentDescription = stringResource(R.string.common_pause), modifier = Modifier.size(18.dp))
                            else -> Icon(Icons.Default.PlayArrow, contentDescription = stringResource(R.string.common_start), modifier = Modifier.size(20.dp))
                        }
                    }
                }
            }

            Spacer(Modifier.height(4.dp))
            Row(horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                TextButton(onClick = onAddMinute, contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp)) {
                    Text("+1m", fontSize = 12.sp)
                }
                IconButton(onClick = onReset, modifier = Modifier.size(30.dp)) {
                    Icon(Icons.Default.Refresh, contentDescription = stringResource(R.string.common_reset), modifier = Modifier.size(17.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
}

@Composable
private fun NewTimerDialog(
    defaultVoiceAnnounce: Boolean,
    voiceConfigured: Boolean,
    onAdd: (label: String, totalMs: Long, announceViaVoice: Boolean) -> Unit,
    onDismiss: () -> Unit,
) {
    var hours by remember { mutableStateOf("0") }
    var minutes by remember { mutableStateOf("5") }
    var seconds by remember { mutableStateOf("0") }
    var label by remember { mutableStateOf("") }
    var announce by remember { mutableStateOf(defaultVoiceAnnounce) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.timers_new)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    for ((lbl, m) in listOf("1m" to 1, "5m" to 5, "15m" to 15, "30m" to 30)) {
                        AssistChip(
                            onClick = { hours = "0"; minutes = "$m"; seconds = "0" },
                            label = { Text(lbl, maxLines = 1) },
                        )
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = hours,
                        onValueChange = { hours = it.filter(Char::isDigit).take(2) },
                        label = { Text(stringResource(R.string.timers_hrs)) },
                        singleLine = true,
                        modifier = Modifier.weight(1f),
                    )
                    OutlinedTextField(
                        value = minutes,
                        onValueChange = { minutes = it.filter(Char::isDigit).take(2) },
                        label = { Text(stringResource(R.string.timers_min)) },
                        singleLine = true,
                        modifier = Modifier.weight(1f),
                    )
                    OutlinedTextField(
                        value = seconds,
                        onValueChange = { seconds = it.filter(Char::isDigit).take(2) },
                        label = { Text(stringResource(R.string.timers_sec)) },
                        singleLine = true,
                        modifier = Modifier.weight(1f),
                    )
                }
                OutlinedTextField(
                    value = label,
                    onValueChange = { label = it },
                    label = { Text(stringResource(R.string.common_name)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth().alpha(if (voiceConfigured) 1f else 0.45f),
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            stringResource(R.string.timers_announce_speaker),
                            style = MaterialTheme.typography.bodyMedium,
                        )
                        if (!voiceConfigured) {
                            Text(
                                stringResource(R.string.timers_not_configured),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    Switch(
                        checked = voiceConfigured && announce,
                        enabled = voiceConfigured,
                        onCheckedChange = { announce = it },
                    )
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    val totalSec = (hours.toLongOrNull() ?: 0L) * 3600L +
                        (minutes.toLongOrNull() ?: 0L) * 60L +
                        (seconds.toLongOrNull() ?: 0L)
                    if (totalSec > 0L) {
                        onAdd(label.ifBlank { TimerService.formatDuration(totalSec) }, totalSec * 1000L, announce)
                    }
                },
            ) {
                Text(stringResource(R.string.common_start))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.common_cancel)) }
        },
    )
}
