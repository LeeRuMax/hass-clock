package io.github.leerumax.hassclock.ui.screens

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Build
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.leerumax.hassclock.BuildConfig
import io.github.leerumax.hassclock.R
import io.github.leerumax.hassclock.alarm.AlarmScheduler
import io.github.leerumax.hassclock.data.BackupManager
import io.github.leerumax.hassclock.data.ClockState
import io.github.leerumax.hassclock.data.ClockStore
import io.github.leerumax.hassclock.ha.HaClient
import io.github.leerumax.hassclock.ha.HaDiscovery
import io.github.leerumax.hassclock.ha.HassClockBridge
import io.github.leerumax.hassclock.ha.VoiceAnnouncer
import io.github.leerumax.hassclock.model.AppCapabilities
import io.github.leerumax.hassclock.model.AwayFallbackMode
import io.github.leerumax.hassclock.model.ButtonPressAction
import io.github.leerumax.hassclock.model.SpotifyConfig
import io.github.leerumax.hassclock.model.VoiceAnnounceMode
import io.github.leerumax.hassclock.sleep.SleepModeController
import io.github.leerumax.hassclock.spotify.SpotifyClient
import io.github.leerumax.hassclock.ui.components.*
import io.github.leerumax.hassclock.ui.theme.*
import io.github.leerumax.hassclock.util.LocaleHelper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.LocalDate
import java.util.UUID

@Composable
fun SettingsDialog(
    state: ClockState,
    onDismiss: () -> Unit,
) {
    val ctx = LocalContext.current
    val store = remember { ClockStore.get(ctx) }
    val scope = rememberCoroutineScope()
    val resumeTick = rememberResumeTick()
    val caps = remember(state) { AppCapabilities.from(state) }

    var localUrl by remember { mutableStateOf(state.haConfig.localUrl) }
    var fallbackUrl by remember { mutableStateOf(state.haConfig.fallbackLocalUrl) }
    var externalUrl by remember { mutableStateOf(state.haConfig.externalUrl) }
    var token by remember { mutableStateOf(state.haConfig.token) }
    var showToken by remember { mutableStateOf(false) }

    var spotifyClientId by remember { mutableStateOf(state.spotifyConfig.clientId) }
    var spotifyStatus by remember { mutableStateOf("") }

    var voiceMode by remember { mutableStateOf(state.voiceConfig.mode) }
    var webhookUrl by remember { mutableStateOf(state.voiceConfig.webhookUrl) }
    var webhookFallback by remember { mutableStateOf(state.voiceConfig.webhookFallbackUrl) }
    var webhookHeader by remember { mutableStateOf(state.voiceConfig.webhookHeaderName) }
    var webhookKey by remember { mutableStateOf(state.voiceConfig.webhookHeaderKey) }
    var voiceStatus by remember { mutableStateOf("") }

    var nextAlarmWebhook by remember { mutableStateOf(state.settings.nextAlarmWebhookUrl) }
    var includeSecretsInBackup by remember { mutableStateOf(false) }
    var backupStatus by remember { mutableStateOf("") }

    var showPersonPicker by remember { mutableStateOf(false) }
    var showButtonPicker by remember { mutableStateOf(false) }
    var showDateTimePicker by remember { mutableStateOf(false) }
    var showAwaySpotifyPicker by remember { mutableStateOf(false) }
    var showLanguagePicker by remember { mutableStateOf(false) }

    var syncing by remember { mutableStateOf(false) }
    var statusMsg by remember { mutableStateOf("") }
    var statusIsError by remember { mutableStateOf(false) }
    var discovering by remember { mutableStateOf(false) }
    val discovered = remember { mutableStateListOf<Pair<String, String>>() }
    val currentLangTag = remember(resumeTick, state.settings.appLanguage) {
        LocaleHelper.getSelectedLanguageTag(ctx)
    }

    val discovery = remember { HaDiscovery(ctx) }
    DisposableEffect(Unit) { onDispose { discovery.stop() } }

    val exportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/json")
    ) { uri ->
        if (uri != null) {
            val ok = runCatching {
                val json = BackupManager.exportToJson(store.current, includeSecrets = includeSecretsInBackup)
                ctx.contentResolver.openOutputStream(uri)?.use { it.write(json.toByteArray(Charsets.UTF_8)) }
                true
            }.getOrDefault(false)
            backupStatus = ctx.getString(
                if (ok) R.string.settings_backup_exported else R.string.settings_export_failed
            )
        }
    }

    val importLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            val raw = runCatching {
                ctx.contentResolver.openInputStream(uri)?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }
            }.getOrNull()
            if (raw != null) {
                val res = BackupManager.importFromJson(raw, store)
                if (res.ok) {
                    val refreshed = store.current
                    localUrl = refreshed.haConfig.localUrl
                    fallbackUrl = refreshed.haConfig.fallbackLocalUrl
                    externalUrl = refreshed.haConfig.externalUrl
                    token = refreshed.haConfig.token
                    nextAlarmWebhook = refreshed.settings.nextAlarmWebhookUrl
                    AlarmScheduler.rescheduleAll(ctx)
                    if (LocaleHelper.normalizeTag(refreshed.settings.appLanguage) != currentLangTag) {
                        LocaleHelper.applyLanguage(ctx, refreshed.settings.appLanguage)
                    }
                    backupStatus = ctx.getString(
                        R.string.settings_backup_restored,
                        res.alarmCount,
                        res.timerCount,
                    )
                } else {
                    backupStatus = if (res.invalidFile) ctx.getString(R.string.settings_invalid_backup) else res.error
                }
            } else {
                backupStatus = ctx.getString(R.string.settings_file_unreadable)
            }
        }
    }

    Surface(
        color = MaterialTheme.colorScheme.background,
        modifier = Modifier.fillMaxSize().systemBarsPadding(),
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            HaTopBar(
                title = stringResource(R.string.common_settings),
                onBack = onDismiss,
            )

            Column(
                verticalArrangement = Arrangement.spacedBy(12.dp),
                modifier = Modifier
                    .weight(1f)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 12.dp),
            ) {
                // 1. HOME ASSISTANT
                HaSectionHeader(
                    icon = HaIcons.HomeAssistant,
                    title = "Home Assistant",
                    iconTint = if (caps.haConnected) HaBlue else MaterialTheme.colorScheme.onSurfaceVariant,
                    trailingBadge = if (state.haConfig.haVersion.isNotBlank()) "v${state.haConfig.haVersion}" else "",
                )
                HaCard {
                    OutlinedTextField(
                        value = localUrl,
                        onValueChange = { localUrl = it },
                        label = { Text(stringResource(R.string.settings_ha_local_url)) },
                        placeholder = { Text("http://homeassistant.local:8123") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(
                        value = fallbackUrl,
                        onValueChange = { fallbackUrl = it },
                        label = { Text(stringResource(R.string.settings_ha_backup_url_opt)) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(
                        value = externalUrl,
                        onValueChange = { externalUrl = it },
                        label = { Text(stringResource(R.string.settings_ha_external_url_opt)) },
                        placeholder = { Text("https://...") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(
                        value = token,
                        onValueChange = { token = it },
                        label = { Text("Long-Lived Access Token") },
                        singleLine = true,
                        visualTransformation = if (showToken) VisualTransformation.None else PasswordVisualTransformation(),
                        trailingIcon = {
                            TextButton(onClick = { showToken = !showToken }) {
                                Text(stringResource(if (showToken) R.string.settings_hide else R.string.settings_show))
                            }
                        },
                        modifier = Modifier.fillMaxWidth(),
                    )

                    if (discovered.isNotEmpty()) {
                        Spacer(Modifier.height(6.dp))
                        discovered.forEach { (url, name) ->
                            AssistChip(onClick = { localUrl = url }, label = { Text("$name ($url)", maxLines = 1) })
                        }
                    }

                    Spacer(Modifier.height(10.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(
                            enabled = !discovering,
                            shape = RoundedCornerShape(10.dp),
                            onClick = {
                                discovering = true
                                discovered.clear()
                                discovery.start(
                                    onFound = { url, name ->
                                        if (discovered.none { it.first == url }) discovered.add(url to name)
                                    },
                                    onDone = { discovering = false },
                                )
                            },
                        ) {
                            Text(if (discovering) "..." else stringResource(R.string.settings_scan))
                        }
                        Button(
                            enabled = !syncing,
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier.weight(1f),
                            onClick = {
                                val nextCfg = store.updateHaConfig {
                                    it.copy(
                                        localUrl = localUrl.trim(),
                                        fallbackLocalUrl = fallbackUrl.trim(),
                                        externalUrl = externalUrl.trim(),
                                        token = token.trim(),
                                    )
                                }
                                syncing = true
                                statusIsError = false
                                statusMsg = ctx.getString(R.string.settings_syncing)
                                scope.launch {
                                    val res = withContext(Dispatchers.IO) { HaClient.testAndSync(nextCfg, state.haCache) }
                                    syncing = false
                                    if (res.ok && res.cache != null) {
                                        val finalExt = externalUrl.trim().ifBlank { res.discoveredExternalUrl }
                                        if (finalExt != externalUrl) externalUrl = finalExt
                                        store.updateHaConfig {
                                            it.copy(
                                                externalUrl = finalExt,
                                                lastKnownWorkingUrl = res.workingUrl,
                                                haVersion = res.version,
                                                lastSyncEpochMs = System.currentTimeMillis(),
                                            )
                                        }
                                        store.updateHaCache(res.cache)
                                        statusIsError = false
                                        statusMsg = ctx.getString(R.string.settings_synced_ha, res.version)
                                    } else {
                                        statusIsError = true
                                        statusMsg = res.error
                                    }
                                }
                            },
                        ) {
                            Text(stringResource(if (syncing) R.string.settings_syncing_short else R.string.settings_sync))
                        }
                    }

                    if (statusMsg.isNotEmpty()) {
                        Spacer(Modifier.height(6.dp))
                        Text(
                            text = statusMsg,
                            style = MaterialTheme.typography.bodySmall,
                            color = if (!statusIsError) HaBlue else MaterialTheme.colorScheme.error,
                        )
                    }

                    HorizontalDivider(modifier = Modifier.padding(vertical = 10.dp), color = MaterialTheme.colorScheme.outline)

                    val noneText = stringResource(R.string.common_none)
                    CapabilityLine(
                        available = caps.hasLights,
                        label = stringResource(R.string.settings_cap_lights),
                        value = if (caps.hasLights) {
                            "${pluralStringResource(R.plurals.count_rooms, caps.roomCount, caps.roomCount)} · ${pluralStringResource(R.plurals.count_lights, caps.lightCount, caps.lightCount)}"
                        } else noneText,
                    )
                    CapabilityLine(
                        available = caps.hasHaSpeakers,
                        label = stringResource(R.string.common_speakers),
                        value = if (caps.hasHaSpeakers) {
                            "${caps.haSpeakerCount} · ${pluralStringResource(R.plurals.count_groups, caps.haSpeakerGroupCount, caps.haSpeakerGroupCount)}"
                        } else noneText,
                    )
                    CapabilityLine(
                        available = caps.hasMusicAssistant,
                        label = "Music Assistant",
                        value = if (caps.hasMusicAssistant) {
                            "${caps.maSpeakerCount} · ${pluralStringResource(R.plurals.count_groups, caps.maSpeakerGroupCount, caps.maSpeakerGroupCount)}"
                        } else stringResource(R.string.settings_cap_not_found),
                    )
                    CapabilityLine(
                        available = caps.hasHaRoutines,
                        label = stringResource(R.string.settings_cap_actions),
                        value = if (caps.hasHaRoutines) "${caps.haRoutineCount}" else noneText,
                    )
                    CapabilityLine(
                        available = caps.hasRoomPresence,
                        label = stringResource(R.string.settings_cap_room_detection),
                        value = if (caps.hasRoomPresence) "${caps.roomPresenceCount}" else noneText,
                    )
                    CapabilityLine(
                        available = caps.hasVoiceTimerReady,
                        label = stringResource(R.string.settings_cap_timer_voice),
                        value = stringResource(if (caps.hasVoiceTimerReady) R.string.common_active else R.string.common_off),
                    )
                    CapabilityLine(
                        available = caps.hasExternalUrl,
                        label = stringResource(R.string.settings_cap_external_url),
                        value = if (caps.hasExternalUrl) stringResource(R.string.settings_cap_configured) else noneText,
                    )
                    CapabilityLine(
                        available = caps.hasButtons,
                        label = stringResource(R.string.settings_cap_physical_buttons),
                        value = if (caps.hasButtons) "${state.haCache.buttonEntities.size}" else noneText,
                    )
                    CapabilityLine(
                        available = caps.spotifyConnected,
                        label = "Spotify Direct",
                        value = if (caps.spotifyConnected) {
                            state.spotifyConfig.userDisplayName.ifBlank { stringResource(R.string.common_connected) }
                        } else stringResource(R.string.settings_cap_not_signed_in),
                    )
                }

                // 2. HOME PRESENCE & AWAY FALLBACK
                HaSectionHeader(
                    icon = HaIcons.Person,
                    title = stringResource(R.string.settings_home_away),
                    iconTint = HaBlue,
                )
                HaCard {
                    val personName = state.haCache.persons
                        .firstOrNull { it.entityId == state.settings.personEntityId }?.name
                        ?: state.settings.personEntityId.ifBlank { stringResource(R.string.common_none) }
                    HaListTile(
                        icon = HaIcons.Person,
                        iconTint = if (state.settings.personEntityId.isNotBlank()) HaBlue else MaterialTheme.colorScheme.onSurfaceVariant,
                        title = stringResource(R.string.settings_person),
                        value = personName,
                        enabled = caps.hasPersons || state.settings.personEntityId.isNotBlank(),
                        onClick = { showPersonPicker = true },
                    )
                    HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp), color = MaterialTheme.colorScheme.outline)
                    HaSwitchRow(
                        title = stringResource(R.string.settings_home_only),
                        checked = state.settings.homeOnlyExternalSpeakers,
                        onCheckedChange = { v -> store.updateSettings { it.copy(homeOnlyExternalSpeakers = v) } },
                    )
                    Spacer(Modifier.height(8.dp))
                    Text(
                        stringResource(R.string.settings_away_fallback),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(bottom = 6.dp),
                    )
                    HaSegmentedRow(
                        options = listOf(
                            SegmentOption(AwayFallbackMode.MUSIC_PHONE_THEN_RINGTONE, stringResource(R.string.settings_away_music_radio)),
                            SegmentOption(AwayFallbackMode.PHONE_RINGTONE, stringResource(R.string.editor_ringtone)),
                        ),
                        selected = state.settings.awayFallbackMode,
                        onSelect = { m -> store.updateSettings { it.copy(awayFallbackMode = m) } },
                    )
                    if (state.settings.awayFallbackMode == AwayFallbackMode.MUSIC_PHONE_THEN_RINGTONE &&
                        (caps.spotifyConnected || state.settings.awayFallbackSpotifyUri.isNotBlank())
                    ) {
                        HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp), color = MaterialTheme.colorScheme.outline)
                        HaListTile(
                            icon = HaIcons.MusicNote,
                            iconTint = SpotifyGreen,
                            title = stringResource(R.string.settings_away_spotify),
                            value = state.settings.awayFallbackSpotifyTitle.ifBlank {
                                state.settings.awayFallbackSpotifyUri.ifBlank { stringResource(R.string.common_none) }
                            },
                            onClick = { showAwaySpotifyPicker = true },
                        )
                    }
                }

                // 3. PHYSICAL HA BUTTONS (SNOOZE & DISMISS)
                val btnCfg = state.settings.buttonConfig
                HaSectionHeader(
                    icon = HaIcons.ButtonTap,
                    title = stringResource(R.string.editor_physical_ha_button),
                    iconTint = if (btnCfg.enabled) HaBlue else MaterialTheme.colorScheme.onSurfaceVariant,
                    trailingBadge = if (!caps.haConnected) stringResource(R.string.common_no_ha) else "",
                )
                HaCard(enabled = caps.haConnected) {
                    HaSwitchRow(
                        title = stringResource(R.string.settings_btn_control_alarms),
                        checked = caps.haConnected && btnCfg.enabled,
                        enabled = caps.haConnected,
                        onCheckedChange = { v ->
                            store.updateSettings { it.copy(buttonConfig = it.buttonConfig.copy(enabled = v)) }
                            HassClockBridge.pushEventDebounced(ctx, "sync")
                        },
                    )
                    if (caps.haConnected && btnCfg.enabled) {
                        Spacer(Modifier.height(6.dp))
                        HaListTile(
                            icon = HaIcons.ButtonTap,
                            iconTint = HaBlue,
                            title = stringResource(R.string.settings_btn_entity),
                            value = btnCfg.friendlyName.ifBlank { btnCfg.entityId }
                                .ifBlank { stringResource(R.string.settings_btn_event_only) },
                            onClick = { showButtonPicker = true },
                        )
                        Spacer(Modifier.height(10.dp))
                        val pressOpts = listOf(
                            SegmentOption(ButtonPressAction.OFF, stringResource(R.string.common_off)),
                            SegmentOption(ButtonPressAction.SNOOZE, stringResource(R.string.editor_snooze_short)),
                            SegmentOption(ButtonPressAction.SNOOZE_SHORT, "5m"),
                            SegmentOption(ButtonPressAction.DISMISS, stringResource(R.string.common_stop)),
                        )
                        Text(stringResource(R.string.settings_btn_single_press), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(bottom = 4.dp))
                        HaSegmentedRow(
                            options = pressOpts,
                            selected = btnCfg.singleAction,
                            onSelect = { a ->
                                store.updateSettings { it.copy(buttonConfig = it.buttonConfig.copy(singleAction = a)) }
                                HassClockBridge.pushEventDebounced(ctx, "sync")
                            },
                        )
                        Spacer(Modifier.height(8.dp))
                        Text(stringResource(R.string.settings_btn_double_press), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(bottom = 4.dp))
                        HaSegmentedRow(
                            options = pressOpts,
                            selected = btnCfg.doubleAction,
                            onSelect = { a ->
                                store.updateSettings { it.copy(buttonConfig = it.buttonConfig.copy(doubleAction = a)) }
                                HassClockBridge.pushEventDebounced(ctx, "sync")
                            },
                        )
                        Spacer(Modifier.height(8.dp))
                        Text(stringResource(R.string.settings_btn_long_press), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(bottom = 4.dp))
                        HaSegmentedRow(
                            options = pressOpts,
                            selected = btnCfg.longAction,
                            onSelect = { a ->
                                store.updateSettings { it.copy(buttonConfig = it.buttonConfig.copy(longAction = a)) }
                                HassClockBridge.pushEventDebounced(ctx, "sync")
                            },
                        )
                        Spacer(Modifier.height(6.dp))
                        HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp), color = MaterialTheme.colorScheme.outline)
                        HaSwitchRow(
                            title = stringResource(R.string.settings_btn_control_timers),
                            checked = btnCfg.controlTimers,
                            onCheckedChange = { v ->
                                store.updateSettings { it.copy(buttonConfig = it.buttonConfig.copy(controlTimers = v)) }
                                HassClockBridge.pushEventDebounced(ctx, "sync")
                            },
                        )
                    }
                }

                // 4. SPOTIFY DIRECT
                HaSectionHeader(
                    icon = HaIcons.MusicNote,
                    title = "Spotify Direct",
                    iconTint = if (caps.spotifyConnected) SpotifyGreen else MaterialTheme.colorScheme.onSurfaceVariant,
                    trailingBadge = stringResource(if (caps.spotifyConnected) R.string.common_connected else R.string.common_optional),
                )
                HaCard {
                    OutlinedTextField(
                        value = spotifyClientId,
                        onValueChange = {
                            spotifyClientId = it
                            store.updateSpotifyConfig { cur -> cur.copy(clientId = it.trim()) }
                        },
                        label = { Text("Client ID") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Spacer(Modifier.height(6.dp))
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable {
                                val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                cm.setPrimaryClip(ClipData.newPlainText("Redirect URI", SpotifyClient.REDIRECT_URI))
                                Toast.makeText(ctx, ctx.getString(R.string.common_copied), Toast.LENGTH_SHORT).show()
                            }
                            .padding(vertical = 4.dp),
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Redirect URI", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Text(SpotifyClient.REDIRECT_URI, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                        }
                        Icon(HaIcons.Copy, contentDescription = stringResource(R.string.common_copy), tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(18.dp))
                    }
                    Spacer(Modifier.height(8.dp))

                    if (state.spotifyConfig.isConnected) {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(
                                shape = RoundedCornerShape(10.dp),
                                modifier = Modifier.weight(1f),
                                onClick = {
                                    spotifyStatus = "..."
                                    scope.launch {
                                        val (pl, devs) = withContext(Dispatchers.IO) {
                                            val cb: (SpotifyConfig) -> Unit = { u -> store.updateSpotifyConfig { u } }
                                            SpotifyClient.getUserPlaylists(state.spotifyConfig, cb) to SpotifyClient.getDevices(state.spotifyConfig, cb)
                                        }
                                        store.updateSpotifyCache(playlists = pl, devices = devs)
                                        spotifyStatus = ctx.getString(R.string.settings_spotify_refreshed, pl.size, devs.size)
                                    }
                                },
                            ) {
                                Text(stringResource(R.string.common_refresh))
                            }
                            OutlinedButton(
                                shape = RoundedCornerShape(10.dp),
                                onClick = {
                                    store.updateSpotifyConfig {
                                        it.copy(accessToken = "", refreshToken = "", expiresAtEpochMs = 0L, userDisplayName = "")
                                    }
                                    spotifyStatus = ""
                                },
                            ) {
                                Text(stringResource(R.string.settings_spotify_sign_out))
                            }
                        }
                    } else {
                        Button(
                            enabled = spotifyClientId.isNotBlank(),
                            shape = RoundedCornerShape(10.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = SpotifyGreen, contentColor = MaterialTheme.colorScheme.onPrimary),
                            modifier = Modifier.fillMaxWidth(),
                            onClick = {
                                val cid = spotifyClientId.trim()
                                val verifier = SpotifyClient.generateCodeVerifier()
                                val st = UUID.randomUUID().toString()
                                store.updateSpotifyConfig {
                                    it.copy(clientId = cid, pendingVerifier = verifier, pendingState = st)
                                }
                                val uri = SpotifyClient.buildAuthorizeUri(cid, verifier, st)
                                runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW, uri)) }
                            },
                        ) {
                            Text(stringResource(R.string.settings_spotify_sign_in))
                        }
                    }

                    if (spotifyStatus.isNotEmpty()) {
                        Spacer(Modifier.height(6.dp))
                        Text(spotifyStatus, style = MaterialTheme.typography.bodySmall, color = SpotifyGreen)
                    }
                }

                // 5. TIMER VOICE ANNOUNCEMENTS (100% generic — zero personal assistant names!)
                HaSectionHeader(
                    icon = HaIcons.Voice,
                    title = stringResource(R.string.settings_timer_voice_section),
                    iconTint = if (caps.hasVoiceTimerReady) HaBlue else MaterialTheme.colorScheme.onSurfaceVariant,
                )
                HaCard {
                    HaSegmentedRow(
                        options = listOf(
                            SegmentOption(VoiceAnnounceMode.OFF, stringResource(R.string.common_off)),
                            SegmentOption(VoiceAnnounceMode.WEBHOOK, "Webhook"),
                            SegmentOption(VoiceAnnounceMode.HA_SATELLITE, "Satellite", enabled = caps.hasAssistSatellites),
                            SegmentOption(VoiceAnnounceMode.HA_TTS, "HA TTS", enabled = caps.hasTtsEngines),
                        ),
                        selected = voiceMode,
                        onSelect = { m ->
                            voiceMode = m
                            store.updateVoiceConfig { it.copy(mode = m) }
                        },
                    )
                    Spacer(Modifier.height(10.dp))

                    when (voiceMode) {
                        VoiceAnnounceMode.OFF -> Unit
                        VoiceAnnounceMode.WEBHOOK -> {
                            OutlinedTextField(
                                value = webhookUrl,
                                onValueChange = { webhookUrl = it },
                                label = { Text("Webhook URL") },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth(),
                            )
                            Spacer(Modifier.height(6.dp))
                            OutlinedTextField(
                                value = webhookFallback,
                                onValueChange = { webhookFallback = it },
                                label = { Text(stringResource(R.string.settings_ha_backup_url)) },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth(),
                            )
                            Spacer(Modifier.height(6.dp))
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                OutlinedTextField(
                                    value = webhookHeader,
                                    onValueChange = { webhookHeader = it },
                                    label = { Text(stringResource(R.string.common_header)) },
                                    singleLine = true,
                                    modifier = Modifier.weight(1f),
                                )
                                OutlinedTextField(
                                    value = webhookKey,
                                    onValueChange = { webhookKey = it },
                                    label = { Text(stringResource(R.string.settings_webhook_key)) },
                                    singleLine = true,
                                    visualTransformation = PasswordVisualTransformation(),
                                    modifier = Modifier.weight(1f),
                                )
                            }
                            Spacer(Modifier.height(8.dp))
                            Button(
                                shape = RoundedCornerShape(10.dp),
                                onClick = {
                                    store.updateVoiceConfig {
                                        it.copy(
                                            mode = VoiceAnnounceMode.WEBHOOK,
                                            webhookUrl = webhookUrl.trim(),
                                            webhookFallbackUrl = webhookFallback.trim(),
                                            webhookHeaderName = webhookHeader.trim().ifBlank { "X-HassClock-Key" },
                                            webhookHeaderKey = webhookKey.trim(),
                                        )
                                    }
                                    voiceStatus = ctx.getString(R.string.common_saved)
                                },
                            ) {
                                Text(stringResource(R.string.common_save))
                            }
                        }
                        VoiceAnnounceMode.HA_SATELLITE -> {
                            state.haCache.assistSatellites.forEach { sat ->
                                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                                    RadioButton(
                                        selected = state.voiceConfig.haSatelliteEntityId == sat.entityId,
                                        onClick = { store.updateVoiceConfig { it.copy(haSatelliteEntityId = sat.entityId) } },
                                    )
                                    Text(sat.name, style = MaterialTheme.typography.bodyMedium)
                                }
                            }
                        }
                        VoiceAnnounceMode.HA_TTS -> {
                            Text("TTS", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            state.haCache.ttsEntities.forEach { tts ->
                                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                                    RadioButton(
                                        selected = state.voiceConfig.haTtsEntityId == tts.entityId,
                                        onClick = { store.updateVoiceConfig { it.copy(haTtsEntityId = tts.entityId) } },
                                    )
                                    Text(tts.name, style = MaterialTheme.typography.bodyMedium)
                                }
                            }
                            HorizontalDivider(modifier = Modifier.padding(vertical = 6.dp), color = MaterialTheme.colorScheme.outline)
                            Column(modifier = Modifier.alpha(if (caps.hasRoomPresence) 1f else 0.45f)) {
                                Text(
                                    stringResource(R.string.settings_cap_room_detection),
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                if (caps.hasRoomPresence) {
                                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                                        RadioButton(
                                            selected = state.voiceConfig.haRoomPresenceEntityId.isBlank(),
                                            onClick = { store.updateVoiceConfig { it.copy(haRoomPresenceEntityId = "") } },
                                        )
                                        Text(stringResource(R.string.settings_fixed_speaker), style = MaterialTheme.typography.bodyMedium)
                                    }
                                    state.haCache.roomPresenceSensors.take(6).forEach { sens ->
                                        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                                            RadioButton(
                                                selected = state.voiceConfig.haRoomPresenceEntityId == sens.entityId,
                                                onClick = { store.updateVoiceConfig { it.copy(haRoomPresenceEntityId = sens.entityId) } },
                                            )
                                            Text(sens.name, style = MaterialTheme.typography.bodyMedium)
                                        }
                                    }
                                }
                            }
                            HorizontalDivider(modifier = Modifier.padding(vertical = 6.dp), color = MaterialTheme.colorScheme.outline)
                            Text(stringResource(R.string.common_speaker), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            state.haCache.speakers.filter { it.state != "unavailable" }.take(12).forEach { sp ->
                                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                                    RadioButton(
                                        selected = state.voiceConfig.haSpeakerEntityId == sp.entityId,
                                        onClick = { store.updateVoiceConfig { it.copy(haSpeakerEntityId = sp.entityId) } },
                                    )
                                    Text(sp.name, style = MaterialTheme.typography.bodyMedium)
                                }
                            }
                        }
                    }

                    if (voiceMode != VoiceAnnounceMode.OFF) {
                        HorizontalDivider(modifier = Modifier.padding(vertical = 6.dp), color = MaterialTheme.colorScheme.outline)
                        HaSwitchRow(
                            title = stringResource(R.string.settings_silence_phone_announced),
                            checked = state.voiceConfig.silencePhoneWhenSpoken,
                            onCheckedChange = { v -> store.updateVoiceConfig { it.copy(silencePhoneWhenSpoken = v) } },
                        )
                        Spacer(Modifier.height(6.dp))
                        OutlinedButton(
                            shape = RoundedCornerShape(10.dp),
                            onClick = {
                                voiceStatus = ctx.getString(R.string.settings_testing)
                                scope.launch {
                                    val res = withContext(Dispatchers.IO) {
                                        VoiceAnnouncer.announce(
                                            state.haConfig,
                                            state.voiceConfig,
                                            "HassClock timer test.",
                                            state.haCache,
                                        )
                                    }
                                    voiceStatus = if (res.ok && res.spoken) ctx.getString(R.string.settings_spoken)
                                    else if (res.ok) "OK (${res.reason})"
                                    else res.reason
                                }
                            },
                        ) {
                            Text(stringResource(R.string.settings_test_announcement))
                        }
                    }

                    if (voiceStatus.isNotEmpty()) {
                        Spacer(Modifier.height(6.dp))
                        Text(voiceStatus, style = MaterialTheme.typography.bodySmall, color = HaBlue)
                    }
                }

                // 6. CLOCK & ALARM PREFERENCES (includes Language selector)
                HaSectionHeader(icon = HaIcons.Tune, title = stringResource(R.string.settings_clock_alarm_section))
                HaCard {
                    val langDisplay = LocaleHelper.nativeNameForTag(currentLangTag)
                        .ifBlank { stringResource(R.string.lang_system_default) }
                    HaListTile(
                        icon = HaIcons.WorldClock,
                        iconTint = HaBlue,
                        title = stringResource(R.string.settings_language),
                        value = langDisplay,
                        onClick = { showLanguagePicker = true },
                    )
                    HorizontalDivider(modifier = Modifier.padding(vertical = 6.dp), color = MaterialTheme.colorScheme.outline)
                    HaSwitchRow(
                        title = stringResource(R.string.settings_show_seconds),
                        checked = state.settings.showSecondsOnWorldClock,
                        onCheckedChange = { v -> store.updateSettings { it.copy(showSecondsOnWorldClock = v) } },
                    )
                    Spacer(Modifier.height(8.dp))
                    Text(
                        stringResource(R.string.settings_auto_silence),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(bottom = 6.dp),
                    )
                    HaSegmentedRow(
                        options = listOf(5, 10, 15, 30).map { SegmentOption(it, "${it}m") },
                        selected = state.settings.autoSilenceMinutes,
                        onSelect = { m -> store.updateSettings { it.copy(autoSilenceMinutes = m) } },
                    )
                    Spacer(Modifier.height(10.dp))
                    Text(
                        stringResource(R.string.settings_volume_buttons),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(bottom = 6.dp),
                    )
                    HaSegmentedRow(
                        options = listOf(
                            SegmentOption("snooze", stringResource(R.string.editor_snooze)),
                            SegmentOption("dismiss", stringResource(R.string.settings_volume_dismiss)),
                            SegmentOption("volume", stringResource(R.string.editor_volume)),
                        ),
                        selected = state.settings.volumeButtonAction,
                        onSelect = { k -> store.updateSettings { it.copy(volumeButtonAction = k) } },
                    )
                    Spacer(Modifier.height(10.dp))
                    Text(
                        stringResource(R.string.settings_pre_alarm),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(bottom = 6.dp),
                    )
                    HaSegmentedRow(
                        options = listOf(
                            SegmentOption(0, stringResource(R.string.common_off)),
                            SegmentOption(15, "15m"),
                            SegmentOption(30, "30m"),
                            SegmentOption(60, "60m"),
                        ),
                        selected = state.settings.preAlarmMinutes,
                        onSelect = { m ->
                            store.updateSettings { it.copy(preAlarmMinutes = m) }
                            AlarmScheduler.rescheduleAll(ctx)
                        },
                    )
                    HorizontalDivider(modifier = Modifier.padding(vertical = 10.dp), color = MaterialTheme.colorScheme.outline)
                    HaSwitchRow(
                        title = stringResource(R.string.settings_turn_off_dnd),
                        checked = state.settings.turnOffDndOnAlarm,
                        onCheckedChange = { on ->
                            store.updateSettings { it.copy(turnOffDndOnAlarm = on) }
                            HassClockBridge.pushEventDebounced(ctx, "sync")
                            if (on && !SleepModeController.hasNotificationPolicyAccess(ctx)) {
                                SleepModeController.openNotificationPolicySettings(ctx)
                            }
                        },
                    )
                    HorizontalDivider(modifier = Modifier.padding(vertical = 10.dp), color = MaterialTheme.colorScheme.outline)
                    val dtName = state.haCache.dateTimeEntities
                        .firstOrNull { it.entityId == state.settings.nextAlarmSyncEntityId }?.name
                        ?: state.settings.nextAlarmSyncEntityId.ifBlank { stringResource(R.string.common_off) }
                    HaListTile(
                        icon = HaIcons.HomeAssistant,
                        iconTint = if (state.settings.nextAlarmSyncEntityId.isNotBlank()) HaBlue else MaterialTheme.colorScheme.onSurfaceVariant,
                        title = stringResource(R.string.settings_sync_next_alarm_ha),
                        value = dtName,
                        enabled = caps.hasDateTimeHelpers || state.settings.nextAlarmSyncEntityId.isNotBlank(),
                        onClick = { showDateTimePicker = true },
                    )
                    Spacer(Modifier.height(8.dp))
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(
                            value = nextAlarmWebhook,
                            onValueChange = { nextAlarmWebhook = it },
                            label = { Text(stringResource(R.string.settings_companion_webhook)) },
                            singleLine = true,
                            modifier = Modifier.weight(1f),
                        )
                        OutlinedButton(
                            shape = RoundedCornerShape(10.dp),
                            onClick = {
                                val cleaned = nextAlarmWebhook.trim()
                                store.updateSettings { it.copy(nextAlarmWebhookUrl = cleaned) }
                                AlarmScheduler.rescheduleAll(ctx, skipBridgeSync = true)
                                if (cleaned.isNotBlank()) {
                                    scope.launch {
                                        val res = withContext(Dispatchers.IO) {
                                            HassClockBridge.pushEventBlocking(ctx, "sync")
                                        }
                                        val msg = if (res.ok) {
                                            ctx.getString(R.string.settings_synced_with_ha)
                                        } else {
                                            ctx.getString(R.string.settings_saved_with_error, res.error)
                                        }
                                        Toast.makeText(ctx, msg, Toast.LENGTH_SHORT).show()
                                    }
                                } else {
                                    Toast.makeText(ctx, ctx.getString(R.string.common_saved), Toast.LENGTH_SHORT).show()
                                }
                            },
                        ) {
                            Text(stringResource(R.string.settings_save_short))
                        }
                    }
                }

                // 7. BACKUP & RESTORE
                HaSectionHeader(icon = HaIcons.Backup, title = stringResource(R.string.settings_backup_restore))
                HaCard {
                    HaSwitchRow(
                        title = stringResource(R.string.settings_include_tokens),
                        checked = includeSecretsInBackup,
                        onCheckedChange = { includeSecretsInBackup = it },
                    )
                    Spacer(Modifier.height(8.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier.weight(1f),
                            onClick = {
                                val fn = "hassclock-backup-${LocalDate.now()}.json"
                                runCatching { exportLauncher.launch(fn) }
                            },
                        ) {
                            Text(stringResource(R.string.settings_export))
                        }
                        OutlinedButton(
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier.weight(1f),
                            onClick = {
                                runCatching { importLauncher.launch(arrayOf("application/json", "text/plain", "*/*")) }
                            },
                        ) {
                            Text(stringResource(R.string.settings_import))
                        }
                    }
                    if (backupStatus.isNotEmpty()) {
                        Spacer(Modifier.height(6.dp))
                        Text(backupStatus, style = MaterialTheme.typography.bodySmall, color = HaBlue)
                    }
                }

                // 8. PERMISSIONS (live refreshed via ON_RESUME!)
                HaSectionHeader(icon = HaIcons.Shield, title = stringResource(R.string.settings_permissions))
                HaCard {
                    val exactOk = remember(resumeTick) { AlarmScheduler.canScheduleExactAlarms(ctx) }
                    val dndOk = remember(resumeTick) { SleepModeController.hasNotificationPolicyAccess(ctx) }
                    PermissionRow(
                        title = stringResource(R.string.settings_perm_exact_alarms),
                        granted = exactOk,
                        onClick = {
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                                runCatching { ctx.startActivity(Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM)) }
                            }
                        },
                    )
                    // API 22: no app-level DND access exists, so there is nothing to grant.
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                        HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp), color = MaterialTheme.colorScheme.outline)
                        PermissionRow(
                            title = stringResource(R.string.settings_perm_dnd_sleep),
                            granted = dndOk,
                            onClick = { SleepModeController.openNotificationPolicySettings(ctx) },
                        )
                    }
                }

                // Footer
                HaCard(contentPadding = PaddingValues(14.dp)) {
                    Text("HassClock v${BuildConfig.VERSION_NAME}", fontWeight = FontWeight.Medium)
                    Text(
                        "github.com/LeeRuMax/hass-clock",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Spacer(Modifier.height(16.dp))
            }
        }
    }

    if (showLanguagePicker) {
        LanguagePickerDialog(
            selectedTag = currentLangTag,
            onSelect = { tag ->
                showLanguagePicker = false
                if (tag != currentLangTag) {
                    LocaleHelper.applyLanguage(ctx, tag)
                }
            },
            onDismiss = { showLanguagePicker = false },
        )
    }

    if (showPersonPicker) {
        HaEntitySinglePickerDialog(
            title = stringResource(R.string.settings_person),
            icon = HaIcons.Person,
            items = state.haCache.persons,
            selectedEntityId = state.settings.personEntityId,
            noneLabel = stringResource(R.string.common_none),
            onSelect = { picked ->
                store.updateSettings { it.copy(personEntityId = picked?.entityId.orEmpty()) }
                HassClockBridge.pushEventDebounced(ctx, "sync")
                showPersonPicker = false
            },
            onDismiss = { showPersonPicker = false },
        )
    }

    if (showButtonPicker) {
        HaEntitySinglePickerDialog(
            title = stringResource(R.string.settings_btn_entity),
            icon = HaIcons.ButtonTap,
            items = state.haCache.buttonEntities,
            selectedEntityId = state.settings.buttonConfig.entityId,
            noneLabel = stringResource(R.string.settings_btn_event_only_detail),
            onSelect = { picked ->
                store.updateSettings {
                    it.copy(
                        buttonConfig = it.buttonConfig.copy(
                            entityId = picked?.entityId.orEmpty(),
                            friendlyName = picked?.name.orEmpty(),
                        )
                    )
                }
                HassClockBridge.pushEventDebounced(ctx, "sync")
                showButtonPicker = false
            },
            onDismiss = { showButtonPicker = false },
        )
    }

    if (showDateTimePicker) {
        HaEntitySinglePickerDialog(
            title = stringResource(R.string.settings_sync_next_alarm_title),
            icon = HaIcons.HomeAssistant,
            items = state.haCache.dateTimeEntities,
            selectedEntityId = state.settings.nextAlarmSyncEntityId,
            noneLabel = stringResource(R.string.common_off),
            onSelect = { picked ->
                store.updateSettings { it.copy(nextAlarmSyncEntityId = picked?.entityId.orEmpty()) }
                AlarmScheduler.rescheduleAll(ctx)
                showDateTimePicker = false
            },
            onDismiss = { showDateTimePicker = false },
        )
    }

    if (showAwaySpotifyPicker) {
        SpotifyPickerDialog(
            state = state,
            currentUri = state.settings.awayFallbackSpotifyUri,
            currentTitle = state.settings.awayFallbackSpotifyTitle,
            onSelect = { title, uri, _ ->
                store.updateSettings { it.copy(awayFallbackSpotifyUri = uri, awayFallbackSpotifyTitle = title) }
                showAwaySpotifyPicker = false
            },
            onDismiss = { showAwaySpotifyPicker = false },
        )
    }
}

@Composable
private fun LanguagePickerDialog(
    selectedTag: String,
    onSelect: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val systemDefaultLabel = stringResource(R.string.lang_system_default)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(HaIcons.WorldClock, contentDescription = null, tint = HaBlue, modifier = Modifier.size(20.dp))
                Spacer(Modifier.width(8.dp))
                Text(stringResource(R.string.settings_language))
            }
        },
        text = {
            Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                LocaleHelper.LANGUAGE_OPTIONS.forEach { opt ->
                    val isSel = selectedTag == opt.tag
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onSelect(opt.tag) }
                            .padding(vertical = 8.dp),
                    ) {
                        RadioButton(selected = isSel, onClick = { onSelect(opt.tag) })
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = opt.nativeLabel.ifBlank { systemDefaultLabel },
                            style = MaterialTheme.typography.bodyLarge,
                            fontWeight = if (isSel) FontWeight.SemiBold else FontWeight.Normal,
                        )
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
private fun CapabilityLine(available: Boolean, label: String, value: String) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth().padding(vertical = 3.dp).alpha(if (available) 1f else 0.45f),
    ) {
        Icon(
            imageVector = if (available) HaIcons.CheckCircle else HaIcons.CircleOutline,
            contentDescription = null,
            tint = if (available) HaBlue else MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(16.dp),
        )
        Spacer(Modifier.width(8.dp))
        Text(label, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
        Text(
            value,
            style = MaterialTheme.typography.bodySmall,
            color = if (available) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun PermissionRow(title: String, granted: Boolean, onClick: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
        Icon(
            imageVector = if (granted) HaIcons.CheckCircle else HaIcons.CircleOutline,
            contentDescription = null,
            tint = if (granted) HaBlue else MaterialTheme.colorScheme.error,
            modifier = Modifier.size(18.dp),
        )
        Spacer(Modifier.width(10.dp))
        Text(title, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
        if (!granted) {
            TextButton(onClick = onClick) { Text(stringResource(R.string.common_open)) }
        }
    }
}
