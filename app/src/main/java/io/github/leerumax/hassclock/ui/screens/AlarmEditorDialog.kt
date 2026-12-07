package io.github.leerumax.hassclock.ui.screens

import android.app.Activity
import android.content.Intent
import android.media.RingtoneManager
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.leerumax.hassclock.MainActivity
import io.github.leerumax.hassclock.R
import io.github.leerumax.hassclock.alarm.AlarmPreviewPlayer
import io.github.leerumax.hassclock.alarm.AlarmScheduler
import io.github.leerumax.hassclock.data.ClockState
import io.github.leerumax.hassclock.data.ClockStore
import io.github.leerumax.hassclock.model.*
import io.github.leerumax.hassclock.spotify.SpotifyClient
import io.github.leerumax.hassclock.ui.components.*
import io.github.leerumax.hassclock.ui.theme.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.UUID

@Composable
fun AlarmEditorDialog(
    initial: Alarm,
    isNew: Boolean,
    state: ClockState,
    onDismiss: () -> Unit,
    onDelete: (() -> Unit)?,
    onSave: (Alarm) -> Unit,
) {
    val ctx = LocalContext.current
    val caps = remember(state) { AppCapabilities.from(state) }
    val defaultWakeText = stringResource(R.string.default_wake_label)
    var alarm by remember {
        mutableStateOf(
            if (initial.isBedtimeWakeAlarm && initial.label.trim().lowercase() in setOf("wake up", "wakker worden", "aufwachen", "réveil", "despertar")) {
                initial.copy(label = defaultWakeText)
            } else initial
        )
    }
    var showSpeakerPicker by remember { mutableStateOf(false) }
    var showSpotifyPicker by remember { mutableStateOf(false) }
    var showMaPicker by remember { mutableStateOf(false) }
    var showLightPicker by remember { mutableStateOf(false) }
    var showRoutinePickerForRing by remember { mutableStateOf<Boolean?>(null) }
    var showConditionPicker by remember { mutableStateOf(false) }
    var showNfcScanDialog by remember { mutableStateOf(false) }
    var showButtonOverridePicker by remember { mutableStateOf(false) }
    var previewPlaying by remember { mutableStateOf(false) }
    var previewStatus by remember { mutableStateOf("") }
    var previewIsWarning by remember { mutableStateOf(false) }
    var maDraft by remember {
        mutableStateOf(
            if (initial.soundSource == SoundSource.MUSIC_ASSISTANT && initial.spotifyUri.isNotBlank()) {
                Triple(initial.spotifyTitle, initial.spotifyUri, initial.spotifyMediaType)
            } else null
        )
    }
    var spDraft by remember {
        mutableStateOf(
            if (initial.soundSource == SoundSource.SPOTIFY && ClockMath.isSpotifyUri(initial.spotifyUri)) {
                Triple(initial.spotifyTitle, ClockMath.toSpotifyAppUri(initial.spotifyUri), initial.spotifyMediaType)
            } else null
        )
    }

    DisposableEffect(Unit) {
        onDispose { AlarmPreviewPlayer.stop(ctx) }
    }

    val ringtoneLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { res ->
        if (res.resultCode == Activity.RESULT_OK) {
            @Suppress("DEPRECATION")
            val uri: Uri? = res.data?.getParcelableExtra(RingtoneManager.EXTRA_RINGTONE_PICKED_URI)
            if (uri != null) {
                val title = runCatching { RingtoneManager.getRingtone(ctx, uri)?.getTitle(ctx) }.getOrNull() ?: ctx.getString(R.string.alarm_single)
                alarm = alarm.copy(soundSource = SoundSource.SYSTEM_ALARM, ringtoneUri = uri.toString(), ringtoneTitle = title)
            }
        }
    }

    Surface(
        color = MaterialTheme.colorScheme.background,
        modifier = Modifier.fillMaxSize().systemBarsPadding(),
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            HaTopBar(
                title = stringResource(if (isNew) R.string.alarm_new else R.string.alarm_single),
                onBack = onDismiss,
                actionLabel = stringResource(R.string.common_save),
                onAction = { onSave(alarm) },
            )

            Column(
                modifier = Modifier
                    .weight(1f)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                // Time & repeat days card (keyboard-free stepper!)
                HaCard {
                    HaTimeStepper(
                        hour = alarm.hour,
                        minute = alarm.minute,
                        onChange = { h, m -> alarm = alarm.copy(hour = h, minute = m) },
                    )
                    Spacer(Modifier.height(10.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        for (day in 1..7) {
                            val selected = day in alarm.repeatDays
                            Box(
                                contentAlignment = Alignment.Center,
                                modifier = Modifier
                                    .size(38.dp)
                                    .clip(CircleShape)
                                    .background(
                                        if (selected) MaterialTheme.colorScheme.primary
                                        else MaterialTheme.colorScheme.surfaceContainerHigh
                                    )
                                    .clickable {
                                        val next = if (selected) alarm.repeatDays - day else alarm.repeatDays + day
                                        alarm = alarm.copy(repeatDays = next)
                                    },
                            ) {
                                Text(
                                    text = AlarmScheduler.dayShortLabel(ctx, day),
                                    fontSize = 13.sp,
                                    color = if (selected) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
                                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                                )
                            }
                        }
                    }
                    Spacer(Modifier.height(12.dp))
                    OutlinedTextField(
                        value = alarm.label,
                        onValueChange = { alarm = alarm.copy(label = it) },
                        label = { Text(stringResource(R.string.common_name)) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }

                // Speaker & Volume
                HaSectionHeader(icon = HaIcons.Speaker, title = stringResource(R.string.editor_speaker_volume))
                HaCard {
                    val spLabel = when (alarm.speakerType) {
                        SpeakerType.SPOTIFY_CONNECT -> "${alarm.spotifyDeviceName.ifBlank { "Spotify Connect" }} · Spotify"
                        SpeakerType.HA_SPEAKER -> alarm.haSpeakerName.ifBlank { alarm.haSpeakerEntityId }
                        SpeakerType.PHONE -> stringResource(R.string.common_this_phone)
                    }
                    HaListTile(
                        icon = if (alarm.speakerType == SpeakerType.PHONE) HaIcons.Phone else HaIcons.Speaker,
                        iconTint = if (alarm.speakerType == SpeakerType.SPOTIFY_CONNECT) SpotifyGreen else HaBlue,
                        title = stringResource(R.string.common_speaker),
                        value = spLabel,
                        onClick = { showSpeakerPicker = true },
                    )
                    Spacer(Modifier.height(10.dp))
                    HaTileSlider(
                        value = alarm.volumePercent,
                        min = 10,
                        max = 100,
                        accent = HaBlue,
                        label = stringResource(R.string.editor_volume),
                        onValueChange = { alarm = alarm.copy(volumePercent = it) },
                    )
                    Spacer(Modifier.height(12.dp))
                    Text(
                        stringResource(R.string.editor_fade_in),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(bottom = 6.dp),
                    )
                    HaSegmentedRow(
                        options = listOf(
                            SegmentOption(0, stringResource(R.string.common_off)),
                            SegmentOption(15, "15s"),
                            SegmentOption(30, "30s"),
                            SegmentOption(60, "60s"),
                        ),
                        selected = alarm.fadeInSeconds,
                        onSelect = { alarm = alarm.copy(fadeInSeconds = it) },
                    )
                }

                // Sound & Music
                HaSectionHeader(icon = HaIcons.MusicNote, title = stringResource(R.string.editor_sound_music))
                HaCard {
                    HaSegmentedRow(
                        options = listOf(
                            SegmentOption(SoundSource.SYSTEM_ALARM, stringResource(R.string.common_phone)),
                            SegmentOption(
                                SoundSource.MUSIC_ASSISTANT,
                                stringResource(R.string.editor_source_ma),
                                enabled = caps.hasMusicAssistant || alarm.soundSource == SoundSource.MUSIC_ASSISTANT,
                            ),
                            SegmentOption(SoundSource.SPOTIFY, "Spotify"),
                        ),
                        selected = alarm.soundSource,
                        onSelect = { next ->
                            if (next == alarm.soundSource) return@HaSegmentedRow
                            previewStatus = ""
                            previewIsWarning = false
                            if (alarm.soundSource == SoundSource.MUSIC_ASSISTANT && alarm.spotifyUri.isNotBlank()) {
                                maDraft = Triple(alarm.spotifyTitle, alarm.spotifyUri, alarm.spotifyMediaType)
                            } else if (alarm.soundSource == SoundSource.SPOTIFY && ClockMath.isSpotifyUri(alarm.spotifyUri)) {
                                spDraft = Triple(alarm.spotifyTitle, ClockMath.toSpotifyAppUri(alarm.spotifyUri), alarm.spotifyMediaType)
                            }
                            alarm = when (next) {
                                SoundSource.SPOTIFY -> {
                                    val converted = ClockMath.toSpotifyAppUri(alarm.spotifyUri)
                                    val draft = spDraft
                                    when {
                                        draft != null -> alarm.copy(
                                            soundSource = next,
                                            spotifyTitle = draft.first,
                                            spotifyUri = draft.second,
                                            spotifyMediaType = draft.third,
                                        )
                                        converted.isNotBlank() -> alarm.copy(soundSource = next, spotifyUri = converted)
                                        else -> alarm.copy(soundSource = next, spotifyTitle = "", spotifyUri = "", spotifyMediaType = "playlist")
                                    }
                                }
                                SoundSource.MUSIC_ASSISTANT -> {
                                    val draft = maDraft
                                    if (draft != null) {
                                        alarm.copy(
                                            soundSource = next,
                                            spotifyTitle = draft.first,
                                            spotifyUri = draft.second,
                                            spotifyMediaType = draft.third,
                                        )
                                    } else {
                                        alarm.copy(soundSource = next)
                                    }
                                }
                                SoundSource.SYSTEM_ALARM -> alarm.copy(soundSource = next)
                            }
                        },
                    )
                    Spacer(Modifier.height(10.dp))

                    when (alarm.soundSource) {
                        SoundSource.SYSTEM_ALARM -> {
                            HaListTile(
                                icon = HaIcons.Alarm,
                                iconTint = HaBlue,
                                title = stringResource(R.string.editor_ringtone),
                                value = alarm.ringtoneTitle.ifBlank { stringResource(R.string.common_default) },
                                onClick = {
                                    val i = Intent(RingtoneManager.ACTION_RINGTONE_PICKER).apply {
                                        putExtra(RingtoneManager.EXTRA_RINGTONE_TYPE, RingtoneManager.TYPE_ALARM)
                                        putExtra(RingtoneManager.EXTRA_RINGTONE_SHOW_DEFAULT, true)
                                        putExtra(RingtoneManager.EXTRA_RINGTONE_SHOW_SILENT, false)
                                        if (alarm.ringtoneUri.isNotBlank()) {
                                            putExtra(RingtoneManager.EXTRA_RINGTONE_EXISTING_URI, Uri.parse(alarm.ringtoneUri))
                                        }
                                    }
                                    runCatching { ringtoneLauncher.launch(i) }
                                },
                            )
                        }
                        SoundSource.MUSIC_ASSISTANT -> {
                            HaListTile(
                                icon = if (alarm.spotifyMediaType == "radio") HaIcons.Radio else HaIcons.MusicNote,
                                iconTint = HaBlue,
                                title = "Music Assistant",
                                value = alarm.spotifyTitle.ifBlank { alarm.spotifyUri.ifBlank { stringResource(R.string.common_choose) } },
                                onClick = { showMaPicker = true },
                            )
                            if (alarm.spotifyMediaType != "radio") {
                                HaSwitchRow(
                                    title = stringResource(R.string.editor_shuffle),
                                    checked = alarm.spotifyShuffle,
                                    onCheckedChange = { alarm = alarm.copy(spotifyShuffle = it) },
                                )
                                HaSwitchRow(
                                    title = stringResource(R.string.editor_radio_mode),
                                    checked = alarm.musicRadioMode,
                                    onCheckedChange = { alarm = alarm.copy(musicRadioMode = it) },
                                )
                            }
                        }
                        SoundSource.SPOTIFY -> {
                            HaListTile(
                                icon = HaIcons.MusicNote,
                                iconTint = SpotifyGreen,
                                title = "Spotify",
                                value = alarm.spotifyTitle.ifBlank { alarm.spotifyUri.ifBlank { stringResource(R.string.common_choose) } },
                                onClick = { showSpotifyPicker = true },
                            )
                            HaSwitchRow(
                                title = stringResource(R.string.editor_shuffle),
                                checked = alarm.spotifyShuffle,
                                onCheckedChange = { alarm = alarm.copy(spotifyShuffle = it) },
                            )
                        }
                    }

                    HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp), color = MaterialTheme.colorScheme.outline)
                    HaSwitchRow(
                        title = stringResource(R.string.editor_vibrate),
                        checked = alarm.vibrate,
                        onCheckedChange = { alarm = alarm.copy(vibrate = it) },
                    )
                    Spacer(Modifier.height(6.dp))
                    OutlinedButton(
                        onClick = {
                            if (previewPlaying) {
                                AlarmPreviewPlayer.stop(ctx)
                                previewPlaying = false
                                previewStatus = ""
                                previewIsWarning = false
                            } else {
                                previewStatus = ""
                                previewIsWarning = false
                                AlarmPreviewPlayer.start(ctx, alarm) { playing, status, isWarn ->
                                    previewPlaying = playing
                                    if (status.isNotBlank()) {
                                        previewStatus = status
                                        previewIsWarning = isWarn
                                    }
                                }
                            }
                        },
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier.fillMaxWidth().height(44.dp),
                    ) {
                        Icon(
                            imageVector = if (previewPlaying) HaIcons.Stop else HaIcons.Play,
                            contentDescription = null,
                            tint = if (previewPlaying) HaError else HaBlue,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            stringResource(if (previewPlaying) R.string.editor_stop_preview else R.string.editor_test_sound)
                        )
                    }
                    if (previewStatus.isNotBlank()) {
                        Spacer(Modifier.height(6.dp))
                        Text(
                            text = previewStatus,
                            style = MaterialTheme.typography.bodySmall,
                            color = if (previewIsWarning) SunriseAmber else MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }

                // Wake-up Light (greyed out when no HA lights)
                HaSectionHeader(
                    icon = HaIcons.Lightbulb,
                    title = stringResource(R.string.editor_wakeup_light),
                    iconTint = if (caps.hasLights) SunriseAmber else MaterialTheme.colorScheme.onSurfaceVariant,
                    trailingBadge = if (!caps.hasLights) {
                        stringResource(if (!caps.haConnected) R.string.common_no_ha else R.string.editor_no_lights)
                    } else "",
                )
                HaCard(enabled = caps.hasLights) {
                    HaSwitchRow(
                        title = stringResource(R.string.editor_sunrise_lights),
                        checked = caps.hasLights && alarm.wakeUpLightEnabled,
                        enabled = caps.hasLights,
                        onCheckedChange = { alarm = alarm.copy(wakeUpLightEnabled = it) },
                    )
                    if (caps.hasLights && alarm.wakeUpLightEnabled) {
                        Spacer(Modifier.height(6.dp))
                        val resolvedLights = state.haCache.resolveLightObjects(alarm.wakeUpAreaIds, alarm.wakeUpLightEntityIds)
                        val touchedAreaNames = state.haCache.areas.filter { area ->
                            area.areaId in alarm.wakeUpAreaIds || area.lights.any { it.entityId in alarm.wakeUpLightEntityIds }
                        }.map { it.name }
                        val resolvedCountText = if (resolvedLights.isNotEmpty()) {
                            pluralStringResource(R.plurals.count_lights, resolvedLights.size, resolvedLights.size)
                        } else ""
                        val lightSummary = when {
                            resolvedLights.isEmpty() -> stringResource(R.string.editor_none_selected)
                            touchedAreaNames.isNotEmpty() -> "${touchedAreaNames.joinToString(", ")} ($resolvedCountText)"
                            else -> resolvedCountText
                        }
                        HaListTile(
                            icon = HaIcons.Lightbulb,
                            iconTint = SunriseAmber,
                            title = stringResource(R.string.editor_rooms_lights),
                            value = lightSummary,
                            onClick = { showLightPicker = true },
                        )
                        Spacer(Modifier.height(10.dp))
                        Text(
                            stringResource(R.string.editor_duration),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(bottom = 6.dp),
                        )
                        HaSegmentedRow(
                            options = listOf(5, 10, 15, 20, 30).map { SegmentOption(it, "${it}m") },
                            selected = alarm.wakeUpDurationMinutes,
                            onSelect = { alarm = alarm.copy(wakeUpDurationMinutes = it) },
                        )
                        Spacer(Modifier.height(12.dp))
                        HaTileSlider(
                            value = alarm.wakeUpTargetBrightnessPct,
                            min = 10,
                            max = 100,
                            accent = SunriseAmber,
                            label = stringResource(R.string.editor_brightness),
                            onValueChange = { alarm = alarm.copy(wakeUpTargetBrightnessPct = it) },
                        )

                        val hasColorLights = resolvedLights.any { it.supportsColor }
                        val ctOnlyLights = resolvedLights.filter { !it.supportsColor && it.supportsColorTemp }
                        val hasUnsyncedLights = resolvedLights.any { !it.capabilitiesSynced }
                        val showColorTempControls = resolvedLights.isEmpty() || ctOnlyLights.isNotEmpty() || hasUnsyncedLights

                        if (hasColorLights) {
                            Spacer(Modifier.height(12.dp))
                            Text(
                                stringResource(R.string.editor_color_lights_sunrise),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Spacer(Modifier.height(6.dp))
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(8.dp)
                                    .clip(RoundedCornerShape(4.dp))
                                    .background(
                                        Brush.horizontalGradient(
                                            ClockMath.SUNRISE_RGB_STOPS.map { (r, g, b) -> Color(r, g, b) }
                                        )
                                    ),
                            )
                        }

                        if (showColorTempControls) {
                            Spacer(Modifier.height(10.dp))
                            HaSwitchRow(
                                title = stringResource(R.string.editor_change_color_temp),
                                checked = alarm.wakeUpWarmToCool,
                                onCheckedChange = { alarm = alarm.copy(wakeUpWarmToCool = it) },
                            )
                            if (alarm.wakeUpWarmToCool) {
                                Spacer(Modifier.height(6.dp))
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(6.dp)
                                        .clip(RoundedCornerShape(3.dp))
                                        .background(
                                            Brush.horizontalGradient(
                                                listOf(
                                                    kelvinPreviewColor(alarm.wakeUpStartKelvin),
                                                    kelvinPreviewColor((alarm.wakeUpStartKelvin + alarm.wakeUpEndKelvin) / 2),
                                                    kelvinPreviewColor(alarm.wakeUpEndKelvin),
                                                )
                                            )
                                        ),
                                )
                                Spacer(Modifier.height(10.dp))
                                HaTileSlider(
                                    value = alarm.wakeUpStartKelvin,
                                    min = 1800,
                                    max = 6500,
                                    step = 100,
                                    suffix = " K",
                                    accent = kelvinPreviewColor(alarm.wakeUpStartKelvin),
                                    label = stringResource(R.string.editor_start_warmth),
                                    onValueChange = { alarm = alarm.copy(wakeUpStartKelvin = it) },
                                )
                                Spacer(Modifier.height(10.dp))
                                HaTileSlider(
                                    value = alarm.wakeUpEndKelvin,
                                    min = 1800,
                                    max = 6500,
                                    step = 100,
                                    suffix = " K",
                                    accent = kelvinPreviewColor(alarm.wakeUpEndKelvin),
                                    label = stringResource(R.string.editor_end_warmth),
                                    onValueChange = { alarm = alarm.copy(wakeUpEndKelvin = it) },
                                )
                                if (ctOnlyLights.isNotEmpty()) {
                                    val minSupported = ctOnlyLights.minOf { it.minColorTempKelvin }
                                    val maxSupported = ctOnlyLights.maxOf { it.maxColorTempKelvin }
                                    Spacer(Modifier.height(4.dp))
                                    Text(
                                        stringResource(R.string.editor_white_lights_support, minSupported, maxSupported),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                        }
                    }
                }

                // Home Assistant Actions (greyed out when no HA routines)
                HaSectionHeader(
                    icon = HaIcons.Automation,
                    title = stringResource(R.string.editor_ha_actions),
                    iconTint = if (caps.hasHaRoutines) HaBlue else MaterialTheme.colorScheme.onSurfaceVariant,
                    trailingBadge = if (!caps.hasHaRoutines) {
                        stringResource(if (!caps.haConnected) R.string.common_no_ha else R.string.common_none)
                    } else "",
                )
                HaCard(enabled = caps.hasHaRoutines) {
                    HaListTile(
                        icon = HaIcons.Alarm,
                        iconTint = HaBlue,
                        title = stringResource(R.string.editor_on_ring),
                        value = if (alarm.haActionsOnRing.isEmpty()) stringResource(R.string.common_none)
                        else alarm.haActionsOnRing.joinToString(", ") { it.friendlyName },
                        enabled = caps.hasHaRoutines,
                        onClick = { showRoutinePickerForRing = true },
                    )
                    HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp), color = MaterialTheme.colorScheme.outline)
                    HaListTile(
                        icon = HaIcons.CheckCircle,
                        iconTint = HaBlue,
                        title = stringResource(R.string.editor_on_dismiss),
                        value = if (alarm.haActionsOnDismiss.isEmpty()) stringResource(R.string.common_none)
                        else alarm.haActionsOnDismiss.joinToString(", ") { it.friendlyName },
                        enabled = caps.hasHaRoutines,
                        onClick = { showRoutinePickerForRing = false },
                    )
                }

                // Snooze
                HaSectionHeader(icon = HaIcons.Snooze, title = stringResource(R.string.editor_snooze))
                HaCard {
                    HaSwitchRow(
                        title = stringResource(R.string.editor_snooze),
                        checked = alarm.snoozeEnabled,
                        onCheckedChange = { alarm = alarm.copy(snoozeEnabled = it) },
                    )
                    if (alarm.snoozeEnabled) {
                        Spacer(Modifier.height(6.dp))
                        HaSegmentedRow(
                            options = listOf(5, 10, 15).map { SegmentOption(it, stringResource(R.string.duration_minutes_full, it)) },
                            selected = alarm.snoozeMinutes,
                            onSelect = { alarm = alarm.copy(snoozeMinutes = it) },
                        )
                    }
                }

                // Smart skip, NFC & physical HA button
                HaSectionHeader(icon = HaIcons.Shield, title = stringResource(R.string.editor_smart_skip_dismiss))
                HaCard {
                    val condVal = if (alarm.skipConditionEntityId.isNotBlank() && alarm.skipConditionValue.isNotBlank()) {
                        "${alarm.skipConditionEntityName.ifBlank { alarm.skipConditionEntityId }} = ${alarm.skipConditionValue}"
                    } else {
                        stringResource(R.string.common_off)
                    }
                    HaListTile(
                        icon = HaIcons.SkipNext,
                        iconTint = if (alarm.skipConditionEntityId.isNotBlank()) SleepIndigo else MaterialTheme.colorScheme.onSurfaceVariant,
                        title = stringResource(R.string.editor_auto_skip_ha),
                        value = condVal,
                        enabled = caps.hasConditions || alarm.skipConditionEntityId.isNotBlank(),
                        onClick = { showConditionPicker = true },
                    )
                    HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp), color = MaterialTheme.colorScheme.outline)
                    HaListTile(
                        icon = HaIcons.Nfc,
                        iconTint = if (alarm.requireNfcTagId.isNotBlank()) SunriseAmber else MaterialTheme.colorScheme.onSurfaceVariant,
                        title = stringResource(R.string.editor_nfc_tag),
                        value = if (alarm.requireNfcTagId.isNotBlank()) {
                            alarm.requireNfcTagName.ifBlank { alarm.requireNfcTagId }
                        } else stringResource(R.string.common_off),
                        onClick = { showNfcScanDialog = true },
                    )
                    if (caps.hasButtons || alarm.buttonEntityIdOverride.isNotBlank()) {
                        HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp), color = MaterialTheme.colorScheme.outline)
                        HaListTile(
                            icon = HaIcons.ButtonTap,
                            iconTint = if (alarm.buttonEntityIdOverride.isNotBlank()) HaBlue else MaterialTheme.colorScheme.onSurfaceVariant,
                            title = stringResource(R.string.editor_physical_ha_button),
                            value = alarm.buttonNameOverride.ifBlank { alarm.buttonEntityIdOverride }
                                .ifBlank { stringResource(R.string.common_default) },
                            onClick = { showButtonOverridePicker = true },
                        )
                    }
                }

                if (onDelete != null && !alarm.isBedtimeWakeAlarm) {
                    OutlinedButton(
                        onClick = onDelete,
                        shape = RoundedCornerShape(12.dp),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.error.copy(alpha = 0.5f)),
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error),
                        modifier = Modifier.fillMaxWidth().height(48.dp),
                    ) {
                        Text(stringResource(R.string.editor_delete_alarm))
                    }
                }

                Spacer(Modifier.height(20.dp))
            }
        }
    }

    if (showSpeakerPicker) {
        SpeakerPickerDialog(
            state = state,
            currentType = alarm.speakerType,
            currentSpotifyDeviceId = alarm.spotifyDeviceId,
            currentHaEntityId = alarm.haSpeakerEntityId,
            onSelectPhone = {
                alarm = alarm.copy(
                    speakerType = SpeakerType.PHONE,
                    spotifyDeviceId = "", spotifyDeviceName = "",
                    haSpeakerEntityId = "", haSpeakerName = "", haSpeakerIsMusicAssistant = false,
                )
                showSpeakerPicker = false
            },
            onSelectSpotifyConnect = { dev ->
                alarm = alarm.copy(
                    speakerType = SpeakerType.SPOTIFY_CONNECT,
                    spotifyDeviceId = dev.id,
                    spotifyDeviceName = dev.name,
                    haSpeakerEntityId = "", haSpeakerName = "", haSpeakerIsMusicAssistant = false,
                )
                showSpeakerPicker = false
            },
            onSelectHa = { sp ->
                alarm = alarm.copy(
                    speakerType = SpeakerType.HA_SPEAKER,
                    spotifyDeviceId = "", spotifyDeviceName = "",
                    haSpeakerEntityId = sp.entityId,
                    haSpeakerName = sp.name,
                    haSpeakerIsMusicAssistant = sp.isMusicAssistant,
                )
                showSpeakerPicker = false
            },
            onDismiss = { showSpeakerPicker = false },
        )
    }

    if (showSpotifyPicker) {
        SpotifyPickerDialog(
            state = state,
            currentUri = alarm.spotifyUri,
            currentTitle = alarm.spotifyTitle,
            onSelect = { title, uri, type ->
                val canonical = ClockMath.toSpotifyAppUri(uri).ifBlank { uri }
                spDraft = Triple(title, canonical, type)
                alarm = alarm.copy(soundSource = SoundSource.SPOTIFY, spotifyTitle = title, spotifyUri = canonical, spotifyMediaType = type)
                showSpotifyPicker = false
            },
            onDismiss = { showSpotifyPicker = false },
        )
    }

    if (showMaPicker) {
        MusicAssistantPickerDialog(
            state = state,
            currentUri = alarm.spotifyUri,
            currentTitle = alarm.spotifyTitle,
            onSelect = { title, uri, type ->
                maDraft = Triple(title, uri, type)
                alarm = alarm.copy(soundSource = SoundSource.MUSIC_ASSISTANT, spotifyTitle = title, spotifyUri = uri, spotifyMediaType = type)
                showMaPicker = false
            },
            onDismiss = { showMaPicker = false },
        )
    }

    if (showLightPicker) {
        RoomLightPickerDialog(
            cache = state.haCache,
            selectedAreaIds = alarm.wakeUpAreaIds,
            selectedLightIds = alarm.wakeUpLightEntityIds,
            onConfirm = { areas, lights ->
                alarm = alarm.copy(wakeUpAreaIds = areas, wakeUpLightEntityIds = lights)
                showLightPicker = false
            },
            onDismiss = { showLightPicker = false },
        )
    }

    showRoutinePickerForRing?.let { forRing ->
        HaRoutinePickerDialog(
            targets = state.haCache.routineTargets,
            selected = if (forRing) alarm.haActionsOnRing else alarm.haActionsOnDismiss,
            onConfirm = { actions ->
                alarm = if (forRing) alarm.copy(haActionsOnRing = actions) else alarm.copy(haActionsOnDismiss = actions)
                showRoutinePickerForRing = null
            },
            onDismiss = { showRoutinePickerForRing = null },
        )
    }

    if (showConditionPicker) {
        SkipConditionPickerDialog(
            entities = state.haCache.conditionEntities,
            currentEntityId = alarm.skipConditionEntityId,
            currentEntityName = alarm.skipConditionEntityName,
            currentValue = alarm.skipConditionValue,
            onConfirm = { eid, name, expected ->
                alarm = alarm.copy(
                    skipConditionEntityId = eid,
                    skipConditionEntityName = name,
                    skipConditionValue = expected,
                )
                showConditionPicker = false
            },
            onClear = {
                alarm = alarm.copy(skipConditionEntityId = "", skipConditionEntityName = "", skipConditionValue = "")
                showConditionPicker = false
            },
            onDismiss = { showConditionPicker = false },
        )
    }

    if (showNfcScanDialog) {
        NfcTagScanDialog(
            currentTagId = alarm.requireNfcTagId,
            currentTagName = alarm.requireNfcTagName,
            onSave = { tagId, tagName ->
                alarm = alarm.copy(requireNfcTagId = tagId, requireNfcTagName = tagName)
                showNfcScanDialog = false
            },
            onClear = {
                alarm = alarm.copy(requireNfcTagId = "", requireNfcTagName = "")
                showNfcScanDialog = false
            },
            onDismiss = { showNfcScanDialog = false },
        )
    }

    if (showButtonOverridePicker) {
        HaEntitySinglePickerDialog(
            title = stringResource(R.string.editor_physical_ha_button),
            icon = HaIcons.ButtonTap,
            items = state.haCache.buttonEntities,
            selectedEntityId = alarm.buttonEntityIdOverride,
            noneLabel = stringResource(R.string.editor_default_settings),
            onSelect = { picked ->
                alarm = alarm.copy(
                    buttonEntityIdOverride = picked?.entityId.orEmpty(),
                    buttonNameOverride = picked?.name.orEmpty(),
                )
                showButtonOverridePicker = false
            },
            onDismiss = { showButtonOverridePicker = false },
        )
    }
}

@Composable
fun SpeakerPickerDialog(
    state: ClockState,
    currentType: SpeakerType,
    currentSpotifyDeviceId: String,
    currentHaEntityId: String,
    onSelectPhone: () -> Unit,
    onSelectSpotifyConnect: (SpotifyDevice) -> Unit,
    onSelectHa: (HaSpeaker) -> Unit,
    onDismiss: () -> Unit,
) {
    val ctx = LocalContext.current
    val store = remember { ClockStore.get(ctx) }
    val scope = rememberCoroutineScope()
    var query by remember { mutableStateOf("") }
    var showOtherPlayers by remember { mutableStateOf(false) }
    var refreshingSp by remember { mutableStateOf(false) }
    var spDevices by remember { mutableStateOf(state.haCache.spotifyDevices) }

    LaunchedEffect(state.spotifyConfig.isConnected) {
        if (state.spotifyConfig.isConnected) {
            refreshingSp = true
            val found = withContext(Dispatchers.IO) {
                SpotifyClient.getDevices(state.spotifyConfig) { u -> store.updateSpotifyConfig { u } }
            }
            if (found.isNotEmpty()) {
                spDevices = found
                store.updateSpotifyCache(devices = found)
            }
            refreshingSp = false
        }
    }

    val q = query.trim()
    val allHa = remember(state.haCache.speakers, q) {
        if (q.isEmpty()) state.haCache.speakers
        else state.haCache.speakers.filter {
            it.name.contains(q, true) || it.entityId.contains(q, true) || it.areaName.contains(q, true)
        }
    }
    val groups = remember(allHa) { allHa.filter { it.isGroup } }
    val roomSpeakers = remember(allHa) { allHa.filter { !it.isGroup && it.deviceClass != "tv" && !it.entityId.startsWith("media_player.spotify_") } }
    val otherPlayers = remember(allHa) { allHa.filter { !it.isGroup && (it.deviceClass == "tv" || it.entityId.startsWith("media_player.spotify_")) } }
    val filteredSp = remember(spDevices, q) {
        if (q.isEmpty()) spDevices else spDevices.filter { it.name.contains(q, true) }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.common_speaker)) },
        text = {
            Column(modifier = Modifier.heightIn(max = 460.dp)) {
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    placeholder = { Text(stringResource(R.string.common_filter_hint)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(8.dp))
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    // Phone
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.fillMaxWidth().clickable { onSelectPhone() }.padding(vertical = 8.dp),
                    ) {
                        RadioButton(selected = currentType == SpeakerType.PHONE, onClick = onSelectPhone)
                        Spacer(Modifier.width(8.dp))
                        Icon(HaIcons.Phone, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(stringResource(R.string.common_this_phone), fontWeight = FontWeight.Medium)
                    }

                    // Spotify Connect
                    HorizontalDivider(modifier = Modifier.padding(vertical = 6.dp), color = MaterialTheme.colorScheme.outline)
                    if (state.spotifyConfig.isConnected) {
                        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                            Icon(HaIcons.MusicNote, contentDescription = null, tint = SpotifyGreen, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Spotify Connect", style = MaterialTheme.typography.labelLarge, color = SpotifyGreen, modifier = Modifier.weight(1f))
                            TextButton(
                                enabled = !refreshingSp,
                                onClick = {
                                    refreshingSp = true
                                    scope.launch {
                                        val found = withContext(Dispatchers.IO) {
                                            SpotifyClient.getDevices(state.spotifyConfig) { u -> store.updateSpotifyConfig { u } }
                                        }
                                        spDevices = found
                                        store.updateSpotifyCache(devices = found)
                                        refreshingSp = false
                                    }
                                },
                            ) {
                                Text(if (refreshingSp) "..." else stringResource(R.string.common_refresh_short))
                            }
                        }
                        if (filteredSp.isEmpty()) {
                            Text(stringResource(R.string.picker_no_active_devices), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        } else {
                            val activeSuffix = " · " + stringResource(R.string.common_active_lower)
                            filteredSp.forEach { dev ->
                                val selected = currentType == SpeakerType.SPOTIFY_CONNECT && currentSpotifyDeviceId == dev.id
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    modifier = Modifier.fillMaxWidth().clickable { onSelectSpotifyConnect(dev) }.padding(vertical = 6.dp),
                                ) {
                                    RadioButton(selected = selected, onClick = { onSelectSpotifyConnect(dev) })
                                    Spacer(Modifier.width(8.dp))
                                    Column {
                                        Text(dev.name, fontWeight = FontWeight.Medium)
                                        Text(dev.type + if (dev.isActive) activeSuffix else "", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    }
                                }
                            }
                        }
                    } else {
                        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.alpha(0.45f).padding(vertical = 4.dp)) {
                            Icon(HaIcons.MusicNote, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Spotify Connect", style = MaterialTheme.typography.labelLarge, modifier = Modifier.weight(1f))
                            Text(stringResource(R.string.common_not_connected), style = MaterialTheme.typography.labelSmall)
                        }
                    }

                    // HA Speaker Groups
                    HorizontalDivider(modifier = Modifier.padding(vertical = 6.dp), color = MaterialTheme.colorScheme.outline)
                    if (groups.isNotEmpty()) {
                        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(vertical = 4.dp)) {
                            Icon(HaIcons.SpeakerGroup, contentDescription = null, tint = HaBlue, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(stringResource(R.string.picker_speaker_groups), style = MaterialTheme.typography.labelLarge, color = HaBlue)
                        }
                        groups.forEach { sp ->
                            HaSpeakerRow(sp, currentType == SpeakerType.HA_SPEAKER && currentHaEntityId == sp.entityId) { onSelectHa(sp) }
                        }
                    } else {
                        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.alpha(0.45f).padding(vertical = 4.dp)) {
                            Icon(HaIcons.SpeakerGroup, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(stringResource(R.string.picker_speaker_groups), style = MaterialTheme.typography.labelLarge, modifier = Modifier.weight(1f))
                            Text(stringResource(R.string.common_none), style = MaterialTheme.typography.labelSmall)
                        }
                    }

                    // HA Room Speakers
                    HorizontalDivider(modifier = Modifier.padding(vertical = 6.dp), color = MaterialTheme.colorScheme.outline)
                    if (roomSpeakers.isNotEmpty()) {
                        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(vertical = 4.dp)) {
                            Icon(HaIcons.Speaker, contentDescription = null, tint = HaBlue, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(stringResource(R.string.common_speakers), style = MaterialTheme.typography.labelLarge, color = HaBlue)
                        }
                        roomSpeakers.forEach { sp ->
                            HaSpeakerRow(sp, currentType == SpeakerType.HA_SPEAKER && currentHaEntityId == sp.entityId) { onSelectHa(sp) }
                        }
                    } else {
                        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.alpha(0.45f).padding(vertical = 4.dp)) {
                            Icon(HaIcons.Speaker, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(stringResource(R.string.common_speakers), style = MaterialTheme.typography.labelLarge, modifier = Modifier.weight(1f))
                            Text(stringResource(R.string.common_none), style = MaterialTheme.typography.labelSmall)
                        }
                    }

                    // Other media players
                    if (otherPlayers.isNotEmpty()) {
                        HorizontalDivider(modifier = Modifier.padding(vertical = 6.dp), color = MaterialTheme.colorScheme.outline)
                        TextButton(onClick = { showOtherPlayers = !showOtherPlayers }) {
                            Text(stringResource(R.string.common_other_count, otherPlayers.size))
                        }
                        if (showOtherPlayers) {
                            otherPlayers.forEach { sp ->
                                HaSpeakerRow(sp, currentType == SpeakerType.HA_SPEAKER && currentHaEntityId == sp.entityId) { onSelectHa(sp) }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.common_close)) }
        },
    )
}

@Composable
private fun HaSpeakerRow(sp: HaSpeaker, selected: Boolean, onClick: () -> Unit) {
    val offlineLabel = stringResource(R.string.common_offline)
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth().clickable { onClick() }.padding(vertical = 6.dp),
    ) {
        RadioButton(selected = selected, onClick = onClick)
        Spacer(Modifier.width(8.dp))
        Column(modifier = Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(sp.name, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                if (sp.isMusicAssistant) {
                    Spacer(Modifier.width(6.dp))
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(4.dp))
                            .background(HaBlue.copy(alpha = 0.18f))
                            .padding(horizontal = 5.dp, vertical = 1.dp),
                    ) {
                        Text("MA", fontSize = 10.sp, fontWeight = FontWeight.SemiBold, color = HaBlue)
                    }
                }
            }
            Text(
                text = buildString {
                    if (sp.areaName.isNotBlank()) append("${sp.areaName} • ")
                    append(sp.entityId.removePrefix("media_player."))
                    if (sp.state == "unavailable") append(" • $offlineLabel")
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
fun SpotifyPickerDialog(
    state: ClockState,
    currentUri: String,
    currentTitle: String,
    onSelect: (title: String, uri: String, mediaType: String) -> Unit,
    onDismiss: () -> Unit,
) {
    val ctx = LocalContext.current
    val store = remember { ClockStore.get(ctx) }
    val scope = rememberCoroutineScope()

    var activeTab by remember { mutableIntStateOf(0) }
    var search by remember { mutableStateOf("") }
    var customUri by remember { mutableStateOf(currentUri) }
    var customTitle by remember { mutableStateOf(currentTitle) }
    var items by remember { mutableStateOf(state.haCache.cachedPlaylists) }
    var loading by remember { mutableStateOf(false) }

    val spCfg = state.spotifyConfig

    fun loadTab(tab: Int) {
        if (!spCfg.isConnected) return
        loading = true
        scope.launch {
            val loaded = withContext(Dispatchers.IO) {
                val cb: (SpotifyConfig) -> Unit = { u -> store.updateSpotifyConfig { u } }
                when (tab) {
                    0 -> SpotifyClient.getUserPlaylists(spCfg, cb).also { store.updateSpotifyCache(playlists = it) }
                    1 -> SpotifyClient.getRecentlyPlayed(spCfg, cb)
                    2 -> SpotifyClient.getSavedAlbums(spCfg, cb)
                    3 -> SpotifyClient.getSavedTracks(spCfg, cb)
                    else -> SpotifyClient.search(spCfg, search, cb)
                }
            }
            items = loaded
            loading = false
        }
    }

    LaunchedEffect(spCfg.isConnected, activeTab) {
        if (spCfg.isConnected && activeTab != 4) loadTab(activeTab)
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(HaIcons.MusicNote, contentDescription = null, tint = SpotifyGreen, modifier = Modifier.size(20.dp))
                Spacer(Modifier.width(8.dp))
                Text("Spotify")
            }
        },
        text = {
            Column(modifier = Modifier.heightIn(max = 460.dp)) {
                if (spCfg.isConnected) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    ) {
                        listOf(
                            stringResource(R.string.picker_playlists),
                            stringResource(R.string.picker_recent),
                            stringResource(R.string.picker_albums),
                            stringResource(R.string.picker_liked),
                            stringResource(R.string.common_search),
                        ).forEachIndexed { idx, lbl ->
                            FilterChip(selected = activeTab == idx, onClick = { activeTab = idx }, label = { Text(lbl, maxLines = 1) })
                        }
                    }

                    if (activeTab == 4) {
                        Spacer(Modifier.height(6.dp))
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            OutlinedTextField(
                                value = search,
                                onValueChange = { search = it },
                                placeholder = { Text(stringResource(R.string.common_search_hint)) },
                                singleLine = true,
                                modifier = Modifier.weight(1f),
                            )
                            Spacer(Modifier.width(6.dp))
                            Button(onClick = { loadTab(4) }) { Text(stringResource(R.string.common_go)) }
                        }
                    }

                    if (loading) LinearProgressIndicator(modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp))

                    Column(modifier = Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState())) {
                        items.take(40).forEach { item ->
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(8.dp))
                                    .clickable { onSelect(item.title, item.uri, item.mediaType) }
                                    .padding(vertical = 8.dp, horizontal = 6.dp),
                            ) {
                                Text(item.title, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(item.subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
                            }
                        }
                        HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp), color = MaterialTheme.colorScheme.outline)
                        PasteSpotifyLinkBox(customUri, { customUri = it }, customTitle, { customTitle = it })
                    }
                } else {
                    Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                        if (spCfg.clientId.isNotBlank()) {
                            Button(
                                onClick = {
                                    val verifier = SpotifyClient.generateCodeVerifier()
                                    val st = UUID.randomUUID().toString()
                                    store.updateSpotifyConfig { it.copy(pendingVerifier = verifier, pendingState = st) }
                                    val authUri = SpotifyClient.buildAuthorizeUri(spCfg.clientId, verifier, st)
                                    runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW, authUri)) }
                                    onDismiss()
                                },
                                colors = ButtonDefaults.buttonColors(containerColor = SpotifyGreen),
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Text(stringResource(R.string.settings_spotify_sign_in))
                            }
                            Spacer(Modifier.height(10.dp))
                        }
                        PasteSpotifyLinkBox(customUri, { customUri = it }, customTitle, { customTitle = it })
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    val norm = ClockMath.normalizeSpotifyUri(customUri)
                    if (norm.isNotBlank()) onSelect(customTitle.ifBlank { norm }, norm, "playlist")
                    else onDismiss()
                },
            ) {
                Text(stringResource(R.string.common_use))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.common_cancel)) }
        },
    )
}

@Composable
private fun PasteSpotifyLinkBox(
    uri: String,
    onUriChange: (String) -> Unit,
    title: String,
    onTitleChange: (String) -> Unit,
) {
    OutlinedTextField(
        value = uri,
        onValueChange = onUriChange,
        label = { Text("Spotify URI / URL") },
        singleLine = true,
        modifier = Modifier.fillMaxWidth(),
    )
    Spacer(Modifier.height(6.dp))
    OutlinedTextField(
        value = title,
        onValueChange = onTitleChange,
        label = { Text(stringResource(R.string.common_name)) },
        singleLine = true,
        modifier = Modifier.fillMaxWidth(),
    )
}

@Composable
fun RoomLightPickerDialog(
    cache: HaCache,
    selectedAreaIds: List<String>,
    selectedLightIds: List<String>,
    onConfirm: (areaIds: List<String>, lightIds: List<String>) -> Unit,
    onDismiss: () -> Unit,
) {
    val areasSet = remember { mutableStateListOf<String>().apply { addAll(selectedAreaIds) } }
    val lightsSet = remember { mutableStateListOf<String>().apply { addAll(selectedLightIds) } }
    val expanded = remember { mutableStateMapOf<String, Boolean>() }
    val otherLabel = stringResource(R.string.common_other)

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(HaIcons.Lightbulb, contentDescription = null, tint = SunriseAmber, modifier = Modifier.size(20.dp))
                Spacer(Modifier.width(8.dp))
                Text(stringResource(R.string.editor_rooms_lights))
            }
        },
        text = {
            if (cache.areas.isEmpty() && cache.ungroupedLights.isEmpty()) {
                Text(stringResource(R.string.editor_no_lights))
            } else {
                val selectionSummary = buildList {
                    cache.areas.forEach { area ->
                        val count = if (area.areaId in areasSet) area.lights.size else area.lights.count { it.entityId in lightsSet }
                        if (count > 0) add("${area.name} ($count)")
                    }
                    val otherCount = cache.ungroupedLights.count { it.entityId in lightsSet }
                    if (otherCount > 0) add("$otherLabel ($otherCount)")
                }
                Column(modifier = Modifier.heightIn(max = 460.dp)) {
                    if (selectionSummary.isNotEmpty()) {
                        Surface(
                            color = SunriseAmber.copy(alpha = 0.14f),
                            shape = RoundedCornerShape(8.dp),
                            border = BorderStroke(1.dp, SunriseAmber.copy(alpha = 0.4f)),
                            modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
                        ) {
                            Text(
                                text = "${stringResource(R.string.picker_selected)}: ${selectionSummary.joinToString(" · ")}",
                                style = MaterialTheme.typography.bodySmall,
                                color = SunriseAmber,
                                fontWeight = FontWeight.Medium,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                            )
                        }
                    }
                    Column(modifier = Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState())) {
                        cache.areas.forEach { area ->
                            val areaChecked = area.areaId in areasSet
                            val selectedInArea = if (areaChecked) area.lights.size else area.lights.count { it.entityId in lightsSet }
                            val areaState = when {
                                areaChecked || (area.lights.isNotEmpty() && selectedInArea == area.lights.size) -> ToggleableState.On
                                selectedInArea > 0 -> ToggleableState.Indeterminate
                                else -> ToggleableState.Off
                            }
                            val isOpen = expanded[area.areaId] == true
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { expanded[area.areaId] = !isOpen }
                                    .padding(vertical = 4.dp),
                            ) {
                                TriStateCheckbox(
                                    state = areaState,
                                    onClick = {
                                        val areaLightIds = area.lights.map { it.entityId }.toSet()
                                        if (areaState == ToggleableState.On) {
                                            areasSet.remove(area.areaId)
                                            lightsSet.removeAll { it in areaLightIds }
                                        } else {
                                            if (area.areaId !in areasSet) areasSet.add(area.areaId)
                                            lightsSet.removeAll { it in areaLightIds }
                                        }
                                    },
                                )
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = area.name,
                                        fontWeight = if (selectedInArea > 0) FontWeight.SemiBold else FontWeight.Medium,
                                        color = if (selectedInArea > 0) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.9f),
                                    )
                                    val subText = if (selectedInArea > 0) {
                                        stringResource(R.string.picker_selected_of, selectedInArea, area.lights.size)
                                    } else {
                                        pluralStringResource(R.plurals.count_lights, area.lights.size, area.lights.size)
                                    }
                                    Text(
                                        text = subText,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = if (selectedInArea > 0) SunriseAmber else MaterialTheme.colorScheme.onSurfaceVariant,
                                        fontWeight = if (selectedInArea > 0) FontWeight.Medium else FontWeight.Normal,
                                    )
                                }
                                if (selectedInArea > 0 && !isOpen) {
                                    Surface(
                                        color = SunriseAmber.copy(alpha = 0.18f),
                                        shape = RoundedCornerShape(10.dp),
                                        modifier = Modifier.padding(end = 8.dp),
                                    ) {
                                        Text(
                                            text = "$selectedInArea/${area.lights.size}",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = SunriseAmber,
                                            fontWeight = FontWeight.SemiBold,
                                            modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
                                        )
                                    }
                                }
                                Text(if (isOpen) "▲" else "▼", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            if (isOpen) {
                                area.lights.forEach { light ->
                                    val lChecked = areaChecked || light.entityId in lightsSet
                                    val toggleLight = {
                                        if (areaChecked) {
                                            areasSet.remove(area.areaId)
                                            area.lights.filter { it.entityId != light.entityId }.forEach {
                                                if (it.entityId !in lightsSet) lightsSet.add(it.entityId)
                                            }
                                        } else if (light.entityId in lightsSet) {
                                            lightsSet.remove(light.entityId)
                                        } else {
                                            lightsSet.add(light.entityId)
                                        }
                                    }
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        modifier = Modifier.fillMaxWidth().padding(start = 28.dp).clickable { toggleLight() },
                                    ) {
                                        Checkbox(checked = lChecked, onCheckedChange = { toggleLight() })
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(light.name, style = MaterialTheme.typography.bodyMedium)
                                            lightCapabilitySubtitle(light)?.let { sub ->
                                                Text(sub, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                            }
                                        }
                                    }
                                }
                            }
                            HorizontalDivider(color = MaterialTheme.colorScheme.outline)
                        }
                        if (cache.ungroupedLights.isNotEmpty()) {
                            Text(
                                otherLabel,
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.padding(top = 8.dp),
                            )
                            cache.ungroupedLights.forEach { light ->
                                val ck = light.entityId in lightsSet
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    modifier = Modifier.fillMaxWidth().clickable {
                                        if (ck) lightsSet.remove(light.entityId) else lightsSet.add(light.entityId)
                                    },
                                ) {
                                    Checkbox(checked = ck, onCheckedChange = { if (it) lightsSet.add(light.entityId) else lightsSet.remove(light.entityId) })
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(light.name, style = MaterialTheme.typography.bodyMedium)
                                        lightCapabilitySubtitle(light)?.let { sub ->
                                            Text(sub, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            Button(onClick = { onConfirm(areasSet.toList(), lightsSet.toList()) }) { Text(stringResource(R.string.common_apply)) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.common_cancel)) }
        },
    )
}

@Composable
fun HaRoutinePickerDialog(
    targets: List<HaRoutineTarget>,
    selected: List<HaEntityAction>,
    onConfirm: (List<HaEntityAction>) -> Unit,
    onDismiss: () -> Unit,
) {
    var query by remember { mutableStateOf("") }
    val chosen = remember { mutableStateMapOf<String, HaEntityAction>().apply { selected.forEach { put(it.entityId, it) } } }
    val q = query.trim()
    val filtered = remember(targets, q) {
        if (q.isEmpty()) targets
        else targets.filter { it.name.contains(q, true) || it.entityId.contains(q, true) }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(HaIcons.Automation, contentDescription = null, tint = HaBlue, modifier = Modifier.size(20.dp))
                Spacer(Modifier.width(8.dp))
                Text(stringResource(R.string.editor_ha_actions))
            }
        },
        text = {
            Column(modifier = Modifier.heightIn(max = 440.dp)) {
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    placeholder = { Text(stringResource(R.string.common_filter_hint)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(8.dp))
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    filtered.take(80).forEach { target ->
                        val cur = chosen[target.entityId]
                        val toggle = {
                            if (cur == null) chosen[target.entityId] = HaEntityAction(target.entityId, target.name, "turn_on")
                            else chosen.remove(target.entityId)
                        }
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.fillMaxWidth().clickable { toggle() }.padding(vertical = 4.dp),
                        ) {
                            Checkbox(
                                checked = cur != null,
                                onCheckedChange = { toggle() },
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Text(target.name, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(target.entityId, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                            if (cur != null && target.domain == "input_boolean") {
                                FilterChip(
                                    selected = cur.action == "turn_off",
                                    onClick = {
                                        val nextAct = if (cur.action == "turn_on") "turn_off" else "turn_on"
                                        chosen[target.entityId] = cur.copy(action = nextAct)
                                    },
                                    label = {
                                        Text(
                                            stringResource(if (cur.action == "turn_on") R.string.common_on_upper else R.string.common_off_upper),
                                            maxLines = 1,
                                        )
                                    },
                                )
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            Button(onClick = { onConfirm(chosen.values.toList()) }) { Text(stringResource(R.string.common_apply)) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.common_cancel)) }
        },
    )
}

@Composable
fun HaEntitySinglePickerDialog(
    title: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    items: List<HaRoutineTarget>,
    selectedEntityId: String,
    noneLabel: String,
    onSelect: (HaRoutineTarget?) -> Unit,
    onDismiss: () -> Unit,
) {
    var query by remember { mutableStateOf("") }
    val q = query.trim()
    val filtered = remember(items, q) {
        if (q.isEmpty()) items
        else items.filter { it.name.contains(q, true) || it.entityId.contains(q, true) }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(icon, contentDescription = null, tint = HaBlue, modifier = Modifier.size(20.dp))
                Spacer(Modifier.width(8.dp))
                Text(title)
            }
        },
        text = {
            Column(modifier = Modifier.heightIn(max = 440.dp)) {
                if (items.size > 6) {
                    OutlinedTextField(
                        value = query,
                        onValueChange = { query = it },
                        placeholder = { Text(stringResource(R.string.common_filter_hint)) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Spacer(Modifier.height(8.dp))
                }
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.fillMaxWidth().clickable { onSelect(null) }.padding(vertical = 6.dp),
                    ) {
                        RadioButton(selected = selectedEntityId.isBlank(), onClick = { onSelect(null) })
                        Spacer(Modifier.width(8.dp))
                        Text(noneLabel, style = MaterialTheme.typography.bodyMedium)
                    }
                    filtered.take(80).forEach { item ->
                        val isSel = selectedEntityId.equals(item.entityId, ignoreCase = true)
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.fillMaxWidth().clickable { onSelect(item) }.padding(vertical = 6.dp),
                        ) {
                            RadioButton(selected = isSel, onClick = { onSelect(item) })
                            Spacer(Modifier.width(8.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(item.name, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(item.entityId, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.common_close)) }
        },
    )
}

@Composable
private fun SkipConditionPickerDialog(
    entities: List<HaRoutineTarget>,
    currentEntityId: String,
    currentEntityName: String,
    currentValue: String,
    onConfirm: (entityId: String, entityName: String, expectedValue: String) -> Unit,
    onClear: () -> Unit,
    onDismiss: () -> Unit,
) {
    var query by remember { mutableStateOf("") }
    var pickedId by remember { mutableStateOf(currentEntityId) }
    var pickedName by remember { mutableStateOf(currentEntityName) }
    var expected by remember { mutableStateOf(currentValue.ifBlank { "on" }) }

    val q = query.trim()
    val filtered = remember(entities, q) {
        val base = if (q.isEmpty()) entities
        else entities.filter { it.name.contains(q, true) || it.entityId.contains(q, true) }
        base.sortedWith(
            compareBy<HaRoutineTarget> {
                when (it.domain) {
                    "input_select" -> 0
                    "input_boolean" -> 1
                    "calendar" -> 2
                    else -> 3
                }
            }.thenBy { it.name.lowercase() }
        )
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(HaIcons.SkipNext, contentDescription = null, tint = SleepIndigo, modifier = Modifier.size(20.dp))
                Spacer(Modifier.width(8.dp))
                Text(stringResource(R.string.editor_auto_skip_ha))
            }
        },
        text = {
            Column(modifier = Modifier.heightIn(max = 480.dp)) {
                OutlinedTextField(
                    value = expected,
                    onValueChange = { expected = it },
                    label = { Text(stringResource(R.string.picker_skip_when_state)) },
                    placeholder = { Text(stringResource(R.string.picker_skip_placeholder)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(6.dp))
                Row(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                ) {
                    val presets = listOf(
                        "on",
                        "off",
                        stringResource(R.string.picker_skip_preset_vacation),
                        stringResource(R.string.picker_skip_preset_away),
                    )
                    presets.forEach { preset ->
                        FilterChip(
                            selected = expected.equals(preset, ignoreCase = true),
                            onClick = { expected = preset },
                            label = { Text(preset, maxLines = 1) },
                        )
                    }
                }
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    placeholder = { Text(stringResource(R.string.picker_filter_entity)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(6.dp))
                Column(modifier = Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState())) {
                    filtered.take(80).forEach { ent ->
                        val isSel = pickedId == ent.entityId
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    pickedId = ent.entityId
                                    pickedName = ent.name
                                }
                                .padding(vertical = 4.dp),
                        ) {
                            RadioButton(selected = isSel, onClick = { pickedId = ent.entityId; pickedName = ent.name })
                            Spacer(Modifier.width(6.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(ent.name, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(ent.entityId, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            Button(
                enabled = pickedId.isNotBlank() && expected.isNotBlank(),
                onClick = { onConfirm(pickedId, pickedName.ifBlank { pickedId }, expected.trim()) },
            ) {
                Text(stringResource(R.string.common_apply))
            }
        },
        dismissButton = {
            Row {
                if (currentEntityId.isNotBlank()) {
                    TextButton(onClick = onClear) { Text(stringResource(R.string.common_clear)) }
                }
                TextButton(onClick = onDismiss) { Text(stringResource(R.string.common_cancel)) }
            }
        },
    )
}

@Composable
private fun NfcTagScanDialog(
    currentTagId: String,
    currentTagName: String,
    onSave: (tagId: String, tagName: String) -> Unit,
    onClear: () -> Unit,
    onDismiss: () -> Unit,
) {
    val ctx = LocalContext.current
    var scannedId by remember { mutableStateOf(currentTagId) }
    var tagName by remember { mutableStateOf(currentTagName) }

    DisposableEffect(Unit) {
        val activity = ctx as? MainActivity
        activity?.setNfcScanListener { hex ->
            scannedId = hex
        }
        onDispose {
            activity?.setNfcScanListener(null)
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(HaIcons.Nfc, contentDescription = null, tint = SunriseAmber, modifier = Modifier.size(20.dp))
                Spacer(Modifier.width(8.dp))
                Text(stringResource(R.string.editor_nfc_dialog_title))
            }
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Surface(
                    color = if (scannedId.isNotBlank()) HaBlue.copy(alpha = 0.14f) else MaterialTheme.colorScheme.surfaceContainerHigh,
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        modifier = Modifier.padding(14.dp),
                    ) {
                        Icon(
                            HaIcons.Nfc,
                            contentDescription = null,
                            tint = if (scannedId.isNotBlank()) HaBlue else SunriseAmber,
                            modifier = Modifier.size(30.dp),
                        )
                        Spacer(Modifier.height(6.dp))
                        Text(
                            text = if (scannedId.isNotBlank()) scannedId else stringResource(R.string.picker_nfc_hold),
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Medium,
                        )
                    }
                }
                OutlinedTextField(
                    value = tagName,
                    onValueChange = { tagName = it },
                    label = { Text(stringResource(R.string.picker_nfc_tag_name)) },
                    placeholder = { Text(stringResource(R.string.picker_nfc_tag_placeholder)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = {
            Button(
                enabled = scannedId.isNotBlank(),
                onClick = { onSave(scannedId, tagName.trim()) },
            ) {
                Text(stringResource(R.string.common_save))
            }
        },
        dismissButton = {
            Row {
                if (currentTagId.isNotBlank()) {
                    TextButton(onClick = onClear) { Text(stringResource(R.string.common_clear)) }
                }
                TextButton(onClick = onDismiss) { Text(stringResource(R.string.common_cancel)) }
            }
        },
    )
}

private fun kelvinPreviewColor(kelvin: Int): Color {
    val t = ((kelvin.coerceIn(1800, 6500) - 1800f) / (6500f - 1800f)).coerceIn(0f, 1f)
    // Warm candlelight amber (#FF8C2E) -> soft warm white (#FFD699) -> crisp daylight (#B8DCFF)
    return if (t < 0.5f) {
        val f = t / 0.5f
        Color(
            red = 1.0f,
            green = 0.55f + (0.84f - 0.55f) * f,
            blue = 0.18f + (0.60f - 0.18f) * f,
        )
    } else {
        val f = (t - 0.5f) / 0.5f
        Color(
            red = 1.0f + (0.68f - 1.0f) * f,
            green = 0.84f + (0.86f - 0.84f) * f,
            blue = 0.60f + (1.0f - 0.60f) * f,
        )
    }
}

@Composable
private fun lightCapabilitySubtitle(light: HaLight): String? {
    if (!light.capabilitiesSynced) return null
    return when {
        light.supportsColor -> stringResource(R.string.light_cap_color)
        light.supportsColorTemp -> stringResource(R.string.light_cap_tunable_white, light.minColorTempKelvin, light.maxColorTempKelvin)
        else -> stringResource(R.string.light_cap_dimmable)
    }
}
