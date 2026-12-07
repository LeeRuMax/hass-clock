package io.github.leerumax.hassclock.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.leerumax.hassclock.R
import io.github.leerumax.hassclock.alarm.AlarmScheduler
import io.github.leerumax.hassclock.data.ClockState
import io.github.leerumax.hassclock.data.ClockStore
import io.github.leerumax.hassclock.model.Alarm
import io.github.leerumax.hassclock.model.SoundSource
import io.github.leerumax.hassclock.model.SpeakerType
import io.github.leerumax.hassclock.ui.components.HaCard
import io.github.leerumax.hassclock.ui.components.HaIcons
import io.github.leerumax.hassclock.ui.components.HaListTile
import io.github.leerumax.hassclock.ui.components.HaSectionHeader
import io.github.leerumax.hassclock.ui.theme.*
import kotlinx.coroutines.delay

@Composable
fun AlarmsScreen(
    state: ClockState,
    onOpenSettings: () -> Unit,
    onEditAlarm: (Alarm) -> Unit,
    onNewAlarm: () -> Unit,
) {
    val ctx = LocalContext.current
    val store = remember { ClockStore.get(ctx) }
    var nowMs by remember { mutableLongStateOf(System.currentTimeMillis()) }

    LaunchedEffect(Unit) {
        while (true) {
            nowMs = System.currentTimeMillis()
            delay(15_000L)
        }
    }

    val nextAlarm = remember(state.alarms, nowMs) { AlarmScheduler.findNextAlarm(state.alarms) }
    val wakeAlarm = state.alarms.firstOrNull { it.isBedtimeWakeAlarm }
    val otherAlarms = state.alarms.filterNot { it.isBedtimeWakeAlarm }

    Box(modifier = Modifier.fillMaxSize()) {
        LazyColumn(
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 96.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier.fillMaxSize(),
        ) {
            item {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = stringResource(R.string.tab_alarms),
                            style = MaterialTheme.typography.headlineMedium,
                            fontWeight = FontWeight.Medium,
                        )
                        val subtitle = if (nextAlarm != null) {
                            stringResource(
                                R.string.alarms_next_in,
                                AlarmScheduler.formatTimeUntil(ctx, nextAlarm.triggerMillis, nowMs),
                            )
                        } else {
                            stringResource(R.string.alarms_none_active)
                        }
                        Text(
                            text = subtitle,
                            style = MaterialTheme.typography.bodySmall,
                            color = if (nextAlarm != null) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    IconButton(onClick = onOpenSettings) {
                        Icon(
                            Icons.Default.Settings,
                            contentDescription = stringResource(R.string.common_settings),
                            tint = if (state.haConfig.isConfigured) HaBlue else MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }

            if (!state.haConfig.isConfigured) {
                item {
                    HaCard(contentPadding = PaddingValues(10.dp)) {
                        HaListTile(
                            icon = HaIcons.HomeAssistant,
                            iconTint = HaBlue,
                            title = "Home Assistant",
                            value = stringResource(R.string.common_not_connected),
                            onClick = onOpenSettings,
                        )
                    }
                }
            }

            if (wakeAlarm != null) {
                item {
                    HaSectionHeader(
                        icon = HaIcons.Bedtime,
                        title = stringResource(R.string.alarms_section_wakeup),
                        iconTint = if (wakeAlarm.enabled) SunriseAmber else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                item(key = wakeAlarm.id) {
                    AlarmCard(
                        alarm = wakeAlarm,
                        state = state,
                        nowMs = nowMs,
                        onClick = { onEditAlarm(wakeAlarm) },
                        onToggle = { enabled ->
                            store.upsertAlarm(wakeAlarm.copy(enabled = enabled, skipUntilEpochMs = 0L))
                            store.updateBedtime { it.copy(wakeAlarmEnabled = enabled) }
                            AlarmScheduler.rescheduleAll(ctx)
                        },
                        onSkipNext = { AlarmScheduler.skipNextOccurrence(ctx, wakeAlarm.id) },
                        onRestoreSkip = { AlarmScheduler.clearSkip(ctx, wakeAlarm.id) },
                    )
                }
            }

            if (otherAlarms.isNotEmpty()) {
                item {
                    HaSectionHeader(
                        icon = HaIcons.Alarm,
                        title = stringResource(R.string.alarms_section_other),
                    )
                }
                items(otherAlarms, key = { it.id }) { alarm ->
                    AlarmCard(
                        alarm = alarm,
                        state = state,
                        nowMs = nowMs,
                        onClick = { onEditAlarm(alarm) },
                        onToggle = { enabled ->
                            store.upsertAlarm(alarm.copy(enabled = enabled, skipUntilEpochMs = 0L))
                            AlarmScheduler.rescheduleAll(ctx)
                        },
                        onSkipNext = { AlarmScheduler.skipNextOccurrence(ctx, alarm.id) },
                        onRestoreSkip = { AlarmScheduler.clearSkip(ctx, alarm.id) },
                    )
                }
            }
        }

        FloatingActionButton(
            onClick = onNewAlarm,
            containerColor = MaterialTheme.colorScheme.primary,
            contentColor = MaterialTheme.colorScheme.onPrimary,
            shape = RoundedCornerShape(14.dp),
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .padding(18.dp)
                .size(56.dp),
        ) {
            Icon(Icons.Default.Add, contentDescription = stringResource(R.string.alarms_add), modifier = Modifier.size(26.dp))
        }
    }
}

private val DEFAULT_WAKE_LABELS = setOf("wake up", "wakker worden", "aufwachen", "réveil", "despertar")

private data class AlarmBadge(val icon: ImageVector, val text: String, val tint: Color)

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AlarmCard(
    alarm: Alarm,
    state: ClockState,
    nowMs: Long,
    onClick: () -> Unit,
    onToggle: (Boolean) -> Unit,
    onSkipNext: () -> Unit,
    onRestoreSkip: () -> Unit,
) {
    val ctx = LocalContext.current
    val isSkipped = alarm.enabled && alarm.skipUntilEpochMs > nowMs
    val borderColor = when {
        isSkipped -> SunriseAmber.copy(alpha = 0.65f)
        alarm.enabled -> MaterialTheme.colorScheme.primary.copy(alpha = 0.55f)
        else -> MaterialTheme.colorScheme.outline
    }
    val timeColor = when {
        isSkipped -> MaterialTheme.colorScheme.onSurface.copy(alpha = 0.58f)
        alarm.enabled -> MaterialTheme.colorScheme.onSurface
        else -> MaterialTheme.colorScheme.onSurface.copy(alpha = 0.45f)
    }

    val displayLabel = if (alarm.isBedtimeWakeAlarm && alarm.label.trim().lowercase() in DEFAULT_WAKE_LABELS) {
        stringResource(R.string.default_wake_label)
    } else {
        alarm.label
    }

    Surface(
        color = MaterialTheme.colorScheme.surfaceContainer,
        shape = RoundedCornerShape(12.dp),
        border = BorderStroke(1.dp, borderColor),
        modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).clickable { onClick() },
    ) {
        Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = AlarmScheduler.formatDaysSummary(ctx, alarm.repeatDays),
                    style = MaterialTheme.typography.bodySmall,
                    color = if (isSkipped) SunriseAmber else if (alarm.enabled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                    fontWeight = FontWeight.Medium,
                )
                if (displayLabel.isNotBlank()) {
                    Text(
                        text = "  •  $displayLabel",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            Spacer(Modifier.height(2.dp))

            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    text = alarm.formattedTime(),
                    fontSize = 44.sp,
                    fontWeight = FontWeight.Light,
                    color = timeColor,
                    modifier = Modifier.weight(1f),
                )
                Switch(
                    checked = alarm.enabled,
                    onCheckedChange = onToggle,
                )
            }

            val phoneLabel = stringResource(R.string.common_phone)
            val selectLightsLabel = stringResource(R.string.alarms_select_lights)
            val lightCount = if (alarm.wakeUpLightEnabled) {
                state.haCache.resolveLights(alarm.wakeUpAreaIds, alarm.wakeUpLightEntityIds).size
            } else 0
            val lightsCountText = if (lightCount > 0) pluralStringResource(R.plurals.count_lights, lightCount, lightCount) else ""
            val rCount = alarm.haActionsOnRing.size + alarm.haActionsOnDismiss.size
            val actionsCountText = if (rCount > 0) pluralStringResource(R.plurals.count_actions, rCount, rCount) else ""

            val badges = buildList {
                when (alarm.speakerType) {
                    SpeakerType.SPOTIFY_CONNECT -> add(
                        AlarmBadge(HaIcons.Speaker, alarm.spotifyDeviceName.ifBlank { "Spotify Connect" }, SpotifyGreen)
                    )
                    SpeakerType.HA_SPEAKER -> add(
                        AlarmBadge(HaIcons.Speaker, alarm.haSpeakerName.ifBlank { alarm.haSpeakerEntityId }, HaBlue)
                    )
                    SpeakerType.PHONE -> add(
                        AlarmBadge(HaIcons.Phone, phoneLabel, MaterialTheme.colorScheme.onSurfaceVariant)
                    )
                }
                if (alarm.soundSource == SoundSource.MUSIC_ASSISTANT && alarm.spotifyTitle.isNotBlank()) {
                    val ic = if (alarm.spotifyMediaType == "radio") HaIcons.Radio else HaIcons.MusicNote
                    add(AlarmBadge(ic, alarm.spotifyTitle, HaBlue))
                } else if (alarm.soundSource == SoundSource.SPOTIFY && alarm.spotifyTitle.isNotBlank()) {
                    add(AlarmBadge(HaIcons.MusicNote, alarm.spotifyTitle, SpotifyGreen))
                }
                if (alarm.wakeUpLightEnabled) {
                    val areaNames = state.haCache.areas.filter { it.areaId in alarm.wakeUpAreaIds }.map { it.name }
                    val targetDesc = when {
                        areaNames.isNotEmpty() -> areaNames.joinToString(", ")
                        lightCount > 0 -> lightsCountText
                        else -> selectLightsLabel
                    }
                    add(AlarmBadge(HaIcons.Lightbulb, "${alarm.wakeUpDurationMinutes}m · $targetDesc", SunriseAmber))
                }
                if (rCount > 0) {
                    add(AlarmBadge(HaIcons.Automation, actionsCountText, HaBlue))
                }
                if (alarm.skipConditionEntityId.isNotBlank() && alarm.skipConditionValue.isNotBlank()) {
                    val cName = alarm.skipConditionEntityName.ifBlank { alarm.skipConditionEntityId.substringAfter('.') }
                    add(AlarmBadge(HaIcons.SkipNext, "$cName = ${alarm.skipConditionValue}", SleepIndigo))
                }
                if (alarm.requireNfcTagId.isNotBlank()) {
                    add(AlarmBadge(HaIcons.Nfc, alarm.requireNfcTagName.ifBlank { "NFC" }, SunriseAmber))
                }
            }

            if (badges.isNotEmpty()) {
                Spacer(Modifier.height(8.dp))
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    badges.forEach { badge ->
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .background(badge.tint.copy(alpha = 0.14f))
                                .padding(horizontal = 8.dp, vertical = 4.dp),
                        ) {
                            Icon(badge.icon, contentDescription = null, tint = badge.tint, modifier = Modifier.size(13.dp))
                            Spacer(Modifier.width(4.dp))
                            Text(
                                text = badge.text,
                                fontSize = 11.sp,
                                color = badge.tint,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }

            if (alarm.enabled && (alarm.repeatDays.isNotEmpty() || isSkipped)) {
                Spacer(Modifier.height(8.dp))
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .background(
                            if (isSkipped) SunriseAmber.copy(alpha = 0.16f)
                            else MaterialTheme.colorScheme.surfaceContainerHigh
                        )
                        .clickable { if (isSkipped) onRestoreSkip() else onSkipNext() }
                        .padding(horizontal = 10.dp, vertical = 5.dp),
                ) {
                    Icon(
                        imageVector = HaIcons.SkipNext,
                        contentDescription = null,
                        tint = if (isSkipped) SunriseAmber else MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(14.dp),
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = stringResource(
                            if (isSkipped) R.string.alarms_skipped_restore else R.string.alarms_skip_next
                        ),
                        style = MaterialTheme.typography.labelSmall,
                        color = if (isSkipped) SunriseAmber else MaterialTheme.colorScheme.onSurfaceVariant,
                        fontWeight = if (isSkipped) FontWeight.Medium else FontWeight.Normal,
                    )
                }
            }
        }
    }
}
