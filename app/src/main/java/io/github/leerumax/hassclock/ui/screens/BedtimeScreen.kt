package io.github.leerumax.hassclock.ui.screens

import android.os.Build
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.leerumax.hassclock.R
import io.github.leerumax.hassclock.alarm.AlarmScheduler
import io.github.leerumax.hassclock.data.ClockState
import io.github.leerumax.hassclock.data.ClockStore
import io.github.leerumax.hassclock.ha.HaClient
import io.github.leerumax.hassclock.model.Alarm
import io.github.leerumax.hassclock.model.AppCapabilities
import io.github.leerumax.hassclock.model.ClockMath
import io.github.leerumax.hassclock.model.SpeakerType
import io.github.leerumax.hassclock.sleep.SleepModeController
import io.github.leerumax.hassclock.spotify.SpotifyClient
import io.github.leerumax.hassclock.ui.components.*
import io.github.leerumax.hassclock.ui.theme.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun BedtimeScreen(
    state: ClockState,
    onOpenSettings: () -> Unit,
    onEditWakeAlarm: (Alarm) -> Unit,
) {
    val ctx = LocalContext.current
    val store = remember { ClockStore.get(ctx) }
    val scope = rememberCoroutineScope()
    val cfg = state.bedtime
    val wakeAlarm = state.alarms.firstOrNull { it.id == cfg.wakeAlarmId }

    var routinePickerForBedtime by remember { mutableStateOf<Boolean?>(null) }
    var showSleepSoundPicker by remember { mutableStateOf(false) }
    var showSleepMaPicker by remember { mutableStateOf(false) }
    var showSleepSpeakerPicker by remember { mutableStateOf(false) }

    val resumeTick = rememberResumeTick()
    var sleepToggleTick by remember { mutableIntStateOf(0) }
    val hasDndPerm = remember(resumeTick) { SleepModeController.hasNotificationPolicyAccess(ctx) }
    val hasSamsungRoutines = remember { SleepModeController.isSamsungRoutinesInstalled(ctx) }
    val sleepActive = remember(resumeTick, sleepToggleTick, cfg.sleepModeActiveNow, cfg.samsungRoutineBridge) {
        SleepModeController.isEffectiveSleepModeActive(ctx, cfg)
    }
    val caps = remember(state) { AppCapabilities.from(state) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 32.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    stringResource(R.string.tab_bedtime),
                    style = MaterialTheme.typography.headlineMedium,
                    fontWeight = FontWeight.Medium,
                )
                Text(
                    stringResource(if (sleepActive) R.string.bedtime_sleep_active else R.string.bedtime_subtitle),
                    style = MaterialTheme.typography.bodySmall,
                    color = if (sleepActive) HaBlue else MaterialTheme.colorScheme.onSurfaceVariant,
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

        // Instant Sleep Mode card
        HaCard {
            Row(verticalAlignment = Alignment.CenterVertically) {
                HaIconBadge(icon = HaIcons.Bedtime, tint = if (sleepActive) HaBlue else SleepIndigo)
                Spacer(Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(stringResource(R.string.bedtime_sleep_mode), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Medium)
                    Text(
                        stringResource(if (sleepActive) R.string.common_on else R.string.common_off),
                        style = MaterialTheme.typography.bodySmall,
                        color = if (sleepActive) HaBlue else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Button(
                    shape = RoundedCornerShape(10.dp),
                    onClick = {
                        SleepModeController.setSleepMode(ctx, enable = !sleepActive, runHaActions = true)
                        sleepToggleTick++
                    },
                ) {
                    Text(stringResource(if (sleepActive) R.string.bedtime_turn_off else R.string.bedtime_turn_on))
                }
            }
        }

        // Circular 24h schedule card
        HaCard {
            HaSwitchRow(
                title = stringResource(R.string.bedtime_schedule),
                checked = cfg.enabled,
                onCheckedChange = { en ->
                    store.updateBedtime { it.copy(enabled = en) }
                    AlarmScheduler.rescheduleAll(ctx)
                },
            )
            Spacer(Modifier.height(4.dp))
            Box(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                BedtimeArcSlider(
                    bedtimeHour = cfg.bedtimeHour,
                    bedtimeMinute = cfg.bedtimeMinute,
                    wakeHour = cfg.wakeHour,
                    wakeMinute = cfg.wakeMinute,
                    onTimesChanged = { bh, bm, wh, wm ->
                        store.updateBedtime {
                            it.copy(bedtimeHour = bh, bedtimeMinute = bm, wakeHour = wh, wakeMinute = wm)
                        }
                        AlarmScheduler.rescheduleAll(ctx)
                    },
                )
            }
            Spacer(Modifier.height(12.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                for (day in 1..7) {
                    val selected = day in cfg.activeDays
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .size(36.dp)
                            .clip(CircleShape)
                            .background(if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceContainerHigh)
                            .clickable {
                                val next = if (selected) cfg.activeDays - day else cfg.activeDays + day
                                store.updateBedtime { it.copy(activeDays = next) }
                                AlarmScheduler.rescheduleAll(ctx)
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

            HorizontalDivider(modifier = Modifier.padding(vertical = 10.dp), color = MaterialTheme.colorScheme.outline)

            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.weight(1f).clickable { wakeAlarm?.let(onEditWakeAlarm) }) {
                    Text(stringResource(R.string.bedtime_wake_alarm), fontWeight = FontWeight.Medium)
                    Text(
                        "%02d:%02d".format(cfg.wakeHour, cfg.wakeMinute),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
                Switch(
                    checked = cfg.wakeAlarmEnabled,
                    onCheckedChange = { en ->
                        store.updateBedtime { it.copy(wakeAlarmEnabled = en) }
                        AlarmScheduler.rescheduleAll(ctx)
                    },
                )
            }
        }

        // Phone Sleep Mode effects
        HaSectionHeader(icon = HaIcons.Phone, title = stringResource(R.string.bedtime_phone_sleep))
        HaCard {
            // API 22: no app-level DND access exists, so there is nothing to grant.
            if (!hasDndPerm && Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                HaListTile(
                    icon = HaIcons.Shield,
                    iconTint = SunriseAmber,
                    title = stringResource(R.string.bedtime_dnd_access),
                    value = stringResource(R.string.bedtime_tap_to_grant),
                    onClick = { SleepModeController.openNotificationPolicySettings(ctx) },
                )
                HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp), color = MaterialTheme.colorScheme.outline)
            }
            HaSwitchRow(stringResource(R.string.bedtime_dnd), cfg.enableDnd) { v ->
                store.updateBedtime { it.copy(enableDnd = v) }
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM) {
                HaSwitchRow(stringResource(R.string.bedtime_grayscale), cfg.enableGrayscale) { v ->
                    store.updateBedtime { it.copy(enableGrayscale = v) }
                }
                HaSwitchRow(stringResource(R.string.bedtime_dark_mode), cfg.enableDarkMode) { v ->
                    store.updateBedtime { it.copy(enableDarkMode = v) }
                }
                HaSwitchRow(stringResource(R.string.bedtime_dim_wallpaper), cfg.enableDimWallpaper) { v ->
                    store.updateBedtime { it.copy(enableDimWallpaper = v) }
                }
                HaSwitchRow(stringResource(R.string.bedtime_suppress_aod), cfg.suppressAmbientDisplay) { v ->
                    store.updateBedtime { it.copy(suppressAmbientDisplay = v) }
                }
            }
        }

        // Samsung Modes & Routines (only shown if installed on Samsung devices)
        if (hasSamsungRoutines) {
            HaSectionHeader(icon = HaIcons.Automation, title = stringResource(R.string.bedtime_samsung_routines))
            HaCard {
                HaSwitchRow(
                    title = stringResource(R.string.bedtime_send_routine_notif),
                    checked = cfg.samsungRoutineBridge,
                    onCheckedChange = { v -> store.updateBedtime { it.copy(samsungRoutineBridge = v) } },
                )
                Spacer(Modifier.height(6.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        shape = RoundedCornerShape(10.dp),
                        onClick = { SleepModeController.openSamsungSleepMode(ctx) },
                        modifier = Modifier.weight(1f),
                    ) {
                        Text(stringResource(R.string.bedtime_open_samsung_sleep), maxLines = 1, softWrap = false)
                    }
                    OutlinedButton(
                        shape = RoundedCornerShape(10.dp),
                        onClick = { SleepModeController.openSamsungRoutinesTab(ctx) },
                        modifier = Modifier.weight(1f),
                    ) {
                        Text(stringResource(R.string.bedtime_open_samsung_routines), maxLines = 1, softWrap = false)
                    }
                }
            }
        }

        // Home Assistant Sleep Actions (greyed out when no HA routines)
        HaSectionHeader(
            icon = HaIcons.HomeAssistant,
            title = stringResource(R.string.editor_ha_actions),
            iconTint = if (caps.hasHaRoutines) HaBlue else MaterialTheme.colorScheme.onSurfaceVariant,
            trailingBadge = if (!caps.hasHaRoutines) {
                stringResource(if (!caps.haConnected) R.string.common_no_ha else R.string.common_none)
            } else "",
        )
        HaCard(enabled = caps.hasHaRoutines) {
            HaListTile(
                icon = HaIcons.Bedtime,
                iconTint = SleepIndigo,
                title = stringResource(R.string.bedtime_at_bedtime),
                value = if (cfg.haBedtimeActions.isEmpty()) stringResource(R.string.common_none)
                else cfg.haBedtimeActions.joinToString(", ") { it.friendlyName },
                enabled = caps.hasHaRoutines,
                onClick = { routinePickerForBedtime = true },
            )
            HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp), color = MaterialTheme.colorScheme.outline)
            HaListTile(
                icon = HaIcons.Alarm,
                iconTint = SunriseAmber,
                title = stringResource(R.string.bedtime_at_wakeup),
                value = if (cfg.haWakeActions.isEmpty()) stringResource(R.string.common_none)
                else cfg.haWakeActions.joinToString(", ") { it.friendlyName },
                enabled = caps.hasHaRoutines,
                onClick = { routinePickerForBedtime = false },
            )
        }

        // Sleep Sounds (Music Assistant / Spotify)
        HaSectionHeader(icon = HaIcons.MusicNote, title = stringResource(R.string.bedtime_sleep_sounds))
        HaCard {
            HaListTile(
                icon = HaIcons.MusicNote,
                iconTint = HaBlue,
                title = cfg.sleepSoundTitle.ifBlank { stringResource(R.string.bedtime_choose_audio) },
                value = cfg.sleepSoundSpeakerName.ifBlank { stringResource(R.string.common_phone) },
                onClick = { if (caps.hasMusicAssistant) showSleepMaPicker = true else showSleepSoundPicker = true },
            )
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(
                    enabled = caps.hasMusicAssistant,
                    shape = RoundedCornerShape(10.dp),
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp),
                    onClick = { showSleepMaPicker = true },
                    modifier = Modifier.weight(1f),
                ) {
                    Text("Music Assistant", fontSize = 13.sp, maxLines = 1, softWrap = false)
                }
                OutlinedButton(
                    shape = RoundedCornerShape(10.dp),
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp),
                    onClick = { showSleepSoundPicker = true },
                    modifier = Modifier.weight(1f),
                ) {
                    Text("Spotify", fontSize = 13.sp, maxLines = 1, softWrap = false)
                }
            }
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(
                    shape = RoundedCornerShape(10.dp),
                    onClick = { showSleepSpeakerPicker = true },
                    modifier = Modifier.weight(1f),
                ) {
                    Text(stringResource(R.string.common_speaker))
                }
                Button(
                    enabled = cfg.sleepSoundUri.isNotBlank(),
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.weight(1f),
                    onClick = {
                        val spUri = ClockMath.toSpotifyAppUri(cfg.sleepSoundUri)
                        when (cfg.sleepSoundSpeakerType) {
                            SpeakerType.SPOTIFY_CONNECT -> {
                                scope.launch {
                                    val res = withContext(Dispatchers.IO) {
                                        SpotifyClient.playOnConnectDeviceDetailed(
                                            state.spotifyConfig, cfg.sleepSoundSpotifyDeviceId, cfg.sleepSoundSpeakerName, spUri, 35, false
                                        ) { u -> store.updateSpotifyConfig { u } }
                                    }
                                    Toast.makeText(
                                        ctx,
                                        if (res.ok) cfg.sleepSoundSpeakerName else res.error.ifBlank { ctx.getString(R.string.common_speaker_unavailable) },
                                        Toast.LENGTH_SHORT,
                                    ).show()
                                }
                            }
                            SpeakerType.HA_SPEAKER -> {
                                scope.launch {
                                    val res = withContext(Dispatchers.IO) {
                                        HaClient.playOnHaSpeakerDetailed(
                                            state.haConfig, cfg.sleepSoundSpeakerEntityId, cfg.sleepSoundSpeakerIsMa,
                                            cfg.sleepSoundUri, cfg.sleepSoundMediaType,
                                        )
                                    }
                                    Toast.makeText(
                                        ctx,
                                        if (res.ok) cfg.sleepSoundSpeakerName else res.errorMessage.ifBlank { ctx.getString(R.string.common_ha_unreachable) },
                                        Toast.LENGTH_SHORT,
                                    ).show()
                                }
                            }
                            SpeakerType.PHONE -> {
                                if (spUri.isNotBlank()) {
                                    runCatching {
                                        ctx.startActivity(
                                            android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(spUri))
                                                .setPackage("com.spotify.music")
                                        )
                                    }
                                } else {
                                    Toast.makeText(ctx, ctx.getString(R.string.bedtime_select_ha_speaker_first), Toast.LENGTH_SHORT).show()
                                }
                            }
                        }
                    },
                ) {
                    Text(stringResource(R.string.common_play))
                }
            }
        }
    }

    routinePickerForBedtime?.let { forBed ->
        HaRoutinePickerDialog(
            targets = state.haCache.routineTargets,
            selected = if (forBed) cfg.haBedtimeActions else cfg.haWakeActions,
            onConfirm = { actions ->
                store.updateBedtime {
                    if (forBed) it.copy(haBedtimeActions = actions) else it.copy(haWakeActions = actions)
                }
                routinePickerForBedtime = null
            },
            onDismiss = { routinePickerForBedtime = null },
        )
    }

    if (showSleepSoundPicker) {
        SpotifyPickerDialog(
            state = state,
            currentUri = cfg.sleepSoundUri,
            currentTitle = cfg.sleepSoundTitle,
            onSelect = { title, uri, type ->
                store.updateBedtime { it.copy(sleepSoundTitle = title, sleepSoundUri = uri, sleepSoundMediaType = type) }
                showSleepSoundPicker = false
            },
            onDismiss = { showSleepSoundPicker = false },
        )
    }

    if (showSleepMaPicker) {
        MusicAssistantPickerDialog(
            state = state,
            currentUri = cfg.sleepSoundUri,
            currentTitle = cfg.sleepSoundTitle,
            onSelect = { title, uri, type ->
                store.updateBedtime { it.copy(sleepSoundTitle = title, sleepSoundUri = uri, sleepSoundMediaType = type) }
                showSleepMaPicker = false
            },
            onDismiss = { showSleepMaPicker = false },
        )
    }

    if (showSleepSpeakerPicker) {
        SpeakerPickerDialog(
            state = state,
            currentType = cfg.sleepSoundSpeakerType,
            currentSpotifyDeviceId = cfg.sleepSoundSpotifyDeviceId,
            currentHaEntityId = cfg.sleepSoundSpeakerEntityId,
            onSelectPhone = {
                store.updateBedtime {
                    it.copy(
                        sleepSoundSpeakerType = SpeakerType.PHONE,
                        sleepSoundSpotifyDeviceId = "", sleepSoundSpeakerEntityId = "", sleepSoundSpeakerName = "", sleepSoundSpeakerIsMa = false,
                    )
                }
                showSleepSpeakerPicker = false
            },
            onSelectSpotifyConnect = { dev ->
                store.updateBedtime {
                    it.copy(
                        sleepSoundSpeakerType = SpeakerType.SPOTIFY_CONNECT,
                        sleepSoundSpotifyDeviceId = dev.id, sleepSoundSpeakerEntityId = "", sleepSoundSpeakerName = dev.name, sleepSoundSpeakerIsMa = false,
                    )
                }
                showSleepSpeakerPicker = false
            },
            onSelectHa = { sp ->
                store.updateBedtime {
                    it.copy(
                        sleepSoundSpeakerType = SpeakerType.HA_SPEAKER,
                        sleepSoundSpotifyDeviceId = "", sleepSoundSpeakerEntityId = sp.entityId, sleepSoundSpeakerName = sp.name, sleepSoundSpeakerIsMa = sp.isMusicAssistant,
                    )
                }
                showSleepSpeakerPicker = false
            },
            onDismiss = { showSleepSpeakerPicker = false },
        )
    }
}
