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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.leerumax.hassclock.BuildConfig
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

    var syncing by remember { mutableStateOf(false) }
    var statusMsg by remember { mutableStateOf("") }
    var discovering by remember { mutableStateOf(false) }
    val discovered = remember { mutableStateListOf<Pair<String, String>>() }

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
            backupStatus = if (ok) {
                tr("Backup exported", "Backup geëxporteerd")
            } else {
                tr("Export failed", "Exporteren mislukt")
            }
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
                    backupStatus = tr(
                        "Restored (${res.alarmCount} alarms, ${res.timerCount} timers)",
                        "Hersteld (${res.alarmCount} wekkers, ${res.timerCount} timers)",
                    )
                } else {
                    backupStatus = res.error
                }
            } else {
                backupStatus = tr("Could not read file", "Bestand onleesbaar")
            }
        }
    }

    Surface(
        color = MaterialTheme.colorScheme.background,
        modifier = Modifier.fillMaxSize().systemBarsPadding(),
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            HaTopBar(
                title = tr("Settings", "Instellingen"),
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
                        label = { Text(tr("Local URL", "Lokale URL")) },
                        placeholder = { Text("http://homeassistant.local:8123") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(
                        value = fallbackUrl,
                        onValueChange = { fallbackUrl = it },
                        label = { Text(tr("Backup URL (optional)", "Reserve-URL (optioneel)")) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(
                        value = externalUrl,
                        onValueChange = { externalUrl = it },
                        label = { Text(tr("External URL (optional)", "Externe URL (optioneel)")) },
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
                                Text(if (showToken) tr("Hide", "Verberg") else tr("Show", "Toon"))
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
                            Text(if (discovering) "..." else tr("Scan", "Zoek"))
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
                                statusMsg = tr("Syncing...", "Synchroniseren...")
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
                                        statusMsg = tr("Synced (HA ${res.version})", "Gesynchroniseerd (HA ${res.version})")
                                    } else {
                                        statusMsg = res.error
                                    }
                                }
                            },
                        ) {
                            Text(if (syncing) tr("Syncing...", "Bezig...") else tr("Sync", "Synchroniseren"))
                        }
                    }

                    if (statusMsg.isNotEmpty()) {
                        Spacer(Modifier.height(6.dp))
                        Text(
                            text = statusMsg,
                            style = MaterialTheme.typography.bodySmall,
                            color = if (statusMsg.startsWith("Sync") || statusMsg.startsWith("Gesyn")) HaBlue else MaterialTheme.colorScheme.error,
                        )
                    }

                    HorizontalDivider(modifier = Modifier.padding(vertical = 10.dp), color = MaterialTheme.colorScheme.outline)

                    CapabilityLine(
                        available = caps.hasLights,
                        label = tr("Lights", "Lampen"),
                        value = if (caps.hasLights) "${trCount(caps.roomCount, "room", "rooms", "kamer", "kamers")} · ${trCount(caps.lightCount, "light", "lights", "lamp", "lampen")}" else tr("None", "Geen"),
                    )
                    CapabilityLine(
                        available = caps.hasHaSpeakers,
                        label = tr("Speakers", "Speakers"),
                        value = if (caps.hasHaSpeakers) "${caps.haSpeakerCount} · ${trCount(caps.haSpeakerGroupCount, "group", "groups", "groep", "groepen")}" else tr("None", "Geen"),
                    )
                    CapabilityLine(
                        available = caps.hasMusicAssistant,
                        label = "Music Assistant",
                        value = if (caps.hasMusicAssistant) "${caps.maSpeakerCount} · ${trCount(caps.maSpeakerGroupCount, "group", "groups", "groep", "groepen")}" else tr("Not found", "Niet gevonden"),
                    )
                    CapabilityLine(
                        available = caps.hasHaRoutines,
                        label = tr("Actions", "Acties"),
                        value = if (caps.hasHaRoutines) "${caps.haRoutineCount}" else tr("None", "Geen"),
                    )
                    CapabilityLine(
                        available = caps.hasRoomPresence,
                        label = tr("Room detection", "Kamerdetectie"),
                        value = if (caps.hasRoomPresence) "${caps.roomPresenceCount}" else tr("None", "Geen"),
                    )
                    CapabilityLine(
                        available = caps.hasVoiceTimerReady,
                        label = tr("Timer voice", "Timer-omroep"),
                        value = if (caps.hasVoiceTimerReady) tr("Active", "Actief") else tr("Off", "Uit"),
                    )
                    CapabilityLine(
                        available = caps.hasExternalUrl,
                        label = tr("External URL", "Externe URL"),
                        value = if (caps.hasExternalUrl) tr("Configured", "Ingesteld") else tr("None", "Geen"),
                    )
                    CapabilityLine(
                        available = caps.hasButtons,
                        label = tr("Physical buttons", "Fysieke knoppen"),
                        value = if (caps.hasButtons) "${state.haCache.buttonEntities.size}" else tr("None", "Geen"),
                    )
                    CapabilityLine(
                        available = caps.spotifyConnected,
                        label = "Spotify Direct",
                        value = if (caps.spotifyConnected) state.spotifyConfig.userDisplayName.ifBlank { tr("Connected", "Gekoppeld") } else tr("Not signed in", "Niet ingelogd"),
                    )
                }

                // 2. HOME PRESENCE & AWAY FALLBACK
                HaSectionHeader(
                    icon = HaIcons.Person,
                    title = tr("Home & away", "Thuis & buitenshuis"),
                    iconTint = HaBlue,
                )
                HaCard {
                    val personName = state.haCache.persons
                        .firstOrNull { it.entityId == state.settings.personEntityId }?.name
                        ?: state.settings.personEntityId.ifBlank { tr("None", "Geen") }
                    HaListTile(
                        icon = HaIcons.Person,
                        iconTint = if (state.settings.personEntityId.isNotBlank()) HaBlue else MaterialTheme.colorScheme.onSurfaceVariant,
                        title = tr("Person", "Persoon"),
                        value = personName,
                        enabled = caps.hasPersons || state.settings.personEntityId.isNotBlank(),
                        onClick = { showPersonPicker = true },
                    )
                    HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp), color = MaterialTheme.colorScheme.outline)
                    HaSwitchRow(
                        title = tr("Home-only speakers & lights", "Alleen thuis op speakers & lampen"),
                        checked = state.settings.homeOnlyExternalSpeakers,
                        onCheckedChange = { v -> store.updateSettings { it.copy(homeOnlyExternalSpeakers = v) } },
                    )
                    Spacer(Modifier.height(8.dp))
                    Text(
                        tr("Away fallback", "Buitenshuis terugval"),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(bottom = 6.dp),
                    )
                    HaSegmentedRow(
                        options = listOf(
                            SegmentOption(AwayFallbackMode.MUSIC_PHONE_THEN_RINGTONE, tr("Music / Radio", "Muziek / Radio")),
                            SegmentOption(AwayFallbackMode.PHONE_RINGTONE, tr("Ringtone", "Alarmtoon")),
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
                            title = tr("Away Spotify playlist", "Buitenshuis Spotify"),
                            value = state.settings.awayFallbackSpotifyTitle.ifBlank {
                                state.settings.awayFallbackSpotifyUri.ifBlank { tr("None", "Geen") }
                            },
                            onClick = { showAwaySpotifyPicker = true },
                        )
                    }
                }

                // 3. PHYSICAL HA BUTTONS (SNOOZE & DISMISS)
                val btnCfg = state.settings.buttonConfig
                HaSectionHeader(
                    icon = HaIcons.ButtonTap,
                    title = tr("Physical HA button", "Fysieke HA-knop"),
                    iconTint = if (btnCfg.enabled) HaBlue else MaterialTheme.colorScheme.onSurfaceVariant,
                    trailingBadge = if (!caps.haConnected) tr("No HA", "Geen HA") else "",
                )
                HaCard(enabled = caps.haConnected) {
                    HaSwitchRow(
                        title = tr("Control alarms via HA button", "Snooze & stop via HA-knop"),
                        checked = caps.haConnected && btnCfg.enabled,
                        enabled = caps.haConnected,
                        onCheckedChange = { v ->
                            store.updateSettings { it.copy(buttonConfig = it.buttonConfig.copy(enabled = v)) }
                        },
                    )
                    if (caps.haConnected && btnCfg.enabled) {
                        Spacer(Modifier.height(6.dp))
                        HaListTile(
                            icon = HaIcons.ButtonTap,
                            iconTint = HaBlue,
                            title = tr("Button entity", "Knop-entiteit"),
                            value = btnCfg.friendlyName.ifBlank { btnCfg.entityId }
                                .ifBlank { tr("HA event only", "Alleen HA-event") },
                            onClick = { showButtonPicker = true },
                        )
                        Spacer(Modifier.height(10.dp))
                        val pressOpts = listOf(
                            SegmentOption(ButtonPressAction.OFF, tr("Off", "Uit")),
                            SegmentOption(ButtonPressAction.SNOOZE, tr("Snooze", "Sluimer")),
                            SegmentOption(ButtonPressAction.SNOOZE_SHORT, "5m"),
                            SegmentOption(ButtonPressAction.DISMISS, "Stop"),
                        )
                        Text(tr("Single press", "1× klik"), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(bottom = 4.dp))
                        HaSegmentedRow(
                            options = pressOpts,
                            selected = btnCfg.singleAction,
                            onSelect = { a -> store.updateSettings { it.copy(buttonConfig = it.buttonConfig.copy(singleAction = a)) } },
                        )
                        Spacer(Modifier.height(8.dp))
                        Text(tr("Double press", "2× klik"), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(bottom = 4.dp))
                        HaSegmentedRow(
                            options = pressOpts,
                            selected = btnCfg.doubleAction,
                            onSelect = { a -> store.updateSettings { it.copy(buttonConfig = it.buttonConfig.copy(doubleAction = a)) } },
                        )
                        Spacer(Modifier.height(8.dp))
                        Text(tr("Long press", "Lang drukken"), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(bottom = 4.dp))
                        HaSegmentedRow(
                            options = pressOpts,
                            selected = btnCfg.longAction,
                            onSelect = { a -> store.updateSettings { it.copy(buttonConfig = it.buttonConfig.copy(longAction = a)) } },
                        )
                        Spacer(Modifier.height(6.dp))
                        HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp), color = MaterialTheme.colorScheme.outline)
                        HaSwitchRow(
                            title = tr("Also control timers", "Ook voor timers"),
                            checked = btnCfg.controlTimers,
                            onCheckedChange = { v ->
                                store.updateSettings { it.copy(buttonConfig = it.buttonConfig.copy(controlTimers = v)) }
                            },
                        )
                    }
                }

                // 2. SPOTIFY DIRECT
                HaSectionHeader(
                    icon = HaIcons.MusicNote,
                    title = "Spotify Direct",
                    iconTint = if (caps.spotifyConnected) SpotifyGreen else MaterialTheme.colorScheme.onSurfaceVariant,
                    trailingBadge = if (caps.spotifyConnected) tr("Connected", "Gekoppeld") else tr("Optional", "Optioneel"),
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
                                Toast.makeText(ctx, tr("Copied", "Gekopieerd"), Toast.LENGTH_SHORT).show()
                            }
                            .padding(vertical = 4.dp),
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Redirect URI", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Text(SpotifyClient.REDIRECT_URI, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                        }
                        Icon(HaIcons.Copy, contentDescription = "Copy", tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(18.dp))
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
                                        spotifyStatus = "${pl.size} playlists · ${devs.size} Connect"
                                    }
                                },
                            ) {
                                Text(tr("Refresh", "Verversen"))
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
                                Text(tr("Sign out", "Uitloggen"))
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
                            Text(tr("Sign in with Spotify", "Inloggen met Spotify"))
                        }
                    }

                    if (spotifyStatus.isNotEmpty()) {
                        Spacer(Modifier.height(6.dp))
                        Text(spotifyStatus, style = MaterialTheme.typography.bodySmall, color = SpotifyGreen)
                    }
                }

                // 3. TIMER VOICE ANNOUNCEMENTS (100% generic — zero personal assistant names!)
                HaSectionHeader(
                    icon = HaIcons.Voice,
                    title = tr("Timer voice", "Timer spraak-omroep"),
                    iconTint = if (caps.hasVoiceTimerReady) HaBlue else MaterialTheme.colorScheme.onSurfaceVariant,
                )
                HaCard {
                    HaSegmentedRow(
                        options = listOf(
                            SegmentOption(VoiceAnnounceMode.OFF, tr("Off", "Uit")),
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
                                label = { Text(tr("Backup URL", "Reserve-URL")) },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth(),
                            )
                            Spacer(Modifier.height(6.dp))
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                OutlinedTextField(
                                    value = webhookHeader,
                                    onValueChange = { webhookHeader = it },
                                    label = { Text("Header") },
                                    singleLine = true,
                                    modifier = Modifier.weight(1f),
                                )
                                OutlinedTextField(
                                    value = webhookKey,
                                    onValueChange = { webhookKey = it },
                                    label = { Text(tr("Key", "Sleutel")) },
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
                                    voiceStatus = tr("Saved", "Opgeslagen")
                                },
                            ) {
                                Text(tr("Save", "Opslaan"))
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
                                    tr("Room detection", "Kamerdetectie"),
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                if (caps.hasRoomPresence) {
                                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                                        RadioButton(
                                            selected = state.voiceConfig.haRoomPresenceEntityId.isBlank(),
                                            onClick = { store.updateVoiceConfig { it.copy(haRoomPresenceEntityId = "") } },
                                        )
                                        Text(tr("Fixed speaker", "Vaste speaker"), style = MaterialTheme.typography.bodyMedium)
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
                            Text(tr("Speaker", "Speaker"), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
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
                            title = tr("Silence phone when announced", "Telefoon stil bij omroep"),
                            checked = state.voiceConfig.silencePhoneWhenSpoken,
                            onCheckedChange = { v -> store.updateVoiceConfig { it.copy(silencePhoneWhenSpoken = v) } },
                        )
                        Spacer(Modifier.height(6.dp))
                        OutlinedButton(
                            shape = RoundedCornerShape(10.dp),
                            onClick = {
                                voiceStatus = tr("Testing...", "Testen...")
                                scope.launch {
                                    val res = withContext(Dispatchers.IO) {
                                        VoiceAnnouncer.announce(
                                            state.haConfig,
                                            state.voiceConfig,
                                            "HassClock timer test.",
                                            state.haCache,
                                        )
                                    }
                                    voiceStatus = if (res.ok && res.spoken) tr("Spoken", "Omgeroepen")
                                    else if (res.ok) "OK (${res.reason})"
                                    else res.reason
                                }
                            },
                        ) {
                            Text(tr("Test announcement", "Test omroep"))
                        }
                    }

                    if (voiceStatus.isNotEmpty()) {
                        Spacer(Modifier.height(6.dp))
                        Text(voiceStatus, style = MaterialTheme.typography.bodySmall, color = HaBlue)
                    }
                }

                // 4. CLOCK & ALARM PREFERENCES
                HaSectionHeader(icon = HaIcons.Tune, title = tr("Clock & alarm", "Klok & wekker"))
                HaCard {
                    HaSwitchRow(
                        title = tr("Show seconds", "Seconden tonen"),
                        checked = state.settings.showSecondsOnWorldClock,
                        onCheckedChange = { v -> store.updateSettings { it.copy(showSecondsOnWorldClock = v) } },
                    )
                    Spacer(Modifier.height(8.dp))
                    Text(
                        tr("Auto-silence", "Automatisch stil na"),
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
                        tr("Volume buttons", "Volumeknoppen"),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(bottom = 6.dp),
                    )
                    HaSegmentedRow(
                        options = listOf(
                            SegmentOption("snooze", tr("Snooze", "Sluimeren")),
                            SegmentOption("dismiss", tr("Dismiss", "Stoppen")),
                            SegmentOption("volume", "Volume"),
                        ),
                        selected = state.settings.volumeButtonAction,
                        onSelect = { k -> store.updateSettings { it.copy(volumeButtonAction = k) } },
                    )
                    Spacer(Modifier.height(10.dp))
                    Text(
                        tr("Pre-alarm notification", "Vooraankondiging"),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(bottom = 6.dp),
                    )
                    HaSegmentedRow(
                        options = listOf(
                            SegmentOption(0, tr("Off", "Uit")),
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
                        title = tr("Turn off Do Not Disturb on alarm", "Niet storen uit bij wekker"),
                        checked = state.settings.turnOffDndOnAlarm,
                        onCheckedChange = { on ->
                            store.updateSettings { it.copy(turnOffDndOnAlarm = on) }
                            if (on && !SleepModeController.hasNotificationPolicyAccess(ctx)) {
                                SleepModeController.openNotificationPolicySettings(ctx)
                            }
                        },
                    )
                    HorizontalDivider(modifier = Modifier.padding(vertical = 10.dp), color = MaterialTheme.colorScheme.outline)
                    val dtName = state.haCache.dateTimeEntities
                        .firstOrNull { it.entityId == state.settings.nextAlarmSyncEntityId }?.name
                        ?: state.settings.nextAlarmSyncEntityId.ifBlank { tr("Off", "Uit") }
                    HaListTile(
                        icon = HaIcons.HomeAssistant,
                        iconTint = if (state.settings.nextAlarmSyncEntityId.isNotBlank()) HaBlue else MaterialTheme.colorScheme.onSurfaceVariant,
                        title = tr("Sync next alarm (HA)", "Volgende wekker naar HA"),
                        value = dtName,
                        enabled = caps.hasDateTimeHelpers || state.settings.nextAlarmSyncEntityId.isNotBlank(),
                        onClick = { showDateTimePicker = true },
                    )
                    Spacer(Modifier.height(8.dp))
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(
                            value = nextAlarmWebhook,
                            onValueChange = { nextAlarmWebhook = it },
                            label = { Text(tr("HA Companion Webhook (optional)", "HA Companion Webhook (optioneel)")) },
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
                                            tr("Synced with HA", "Gesynct met HA")
                                        } else {
                                            tr("Saved (${res.error})", "Opgeslagen (${res.error})")
                                        }
                                        Toast.makeText(ctx, msg, Toast.LENGTH_SHORT).show()
                                    }
                                } else {
                                    Toast.makeText(ctx, tr("Saved", "Opgeslagen"), Toast.LENGTH_SHORT).show()
                                }
                            },
                        ) {
                            Text(tr("Save", "OK"))
                        }
                    }
                }

                // 5. BACKUP & RESTORE
                HaSectionHeader(icon = HaIcons.Backup, title = tr("Backup & restore", "Backup & herstel"))
                HaCard {
                    HaSwitchRow(
                        title = tr("Include tokens", "Inclusief tokens"),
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
                            Text(tr("Export", "Exporteren"))
                        }
                        OutlinedButton(
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier.weight(1f),
                            onClick = {
                                runCatching { importLauncher.launch(arrayOf("application/json", "text/plain", "*/*")) }
                            },
                        ) {
                            Text(tr("Import", "Importeren"))
                        }
                    }
                    if (backupStatus.isNotEmpty()) {
                        Spacer(Modifier.height(6.dp))
                        Text(backupStatus, style = MaterialTheme.typography.bodySmall, color = HaBlue)
                    }
                }

                // 5. PERMISSIONS (live refreshed via ON_RESUME!)
                HaSectionHeader(icon = HaIcons.Shield, title = tr("Permissions", "Machtigingen"))
                HaCard {
                    val exactOk = remember(resumeTick) { AlarmScheduler.canScheduleExactAlarms(ctx) }
                    val dndOk = remember(resumeTick) { SleepModeController.hasNotificationPolicyAccess(ctx) }
                    PermissionRow(
                        title = tr("Exact alarms", "Exacte wekkers"),
                        granted = exactOk,
                        onClick = {
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                                runCatching { ctx.startActivity(Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM)) }
                            }
                        },
                    )
                    HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp), color = MaterialTheme.colorScheme.outline)
                    PermissionRow(
                        title = tr("Do Not Disturb / Sleep Mode", "Niet storen / Slaapstand"),
                        granted = dndOk,
                        onClick = { SleepModeController.openNotificationPolicySettings(ctx) },
                    )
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

    if (showPersonPicker) {
        HaEntitySinglePickerDialog(
            title = tr("Person", "Persoon"),
            icon = HaIcons.Person,
            items = state.haCache.persons,
            selectedEntityId = state.settings.personEntityId,
            noneLabel = tr("None", "Geen"),
            onSelect = { picked ->
                store.updateSettings { it.copy(personEntityId = picked?.entityId.orEmpty()) }
                showPersonPicker = false
            },
            onDismiss = { showPersonPicker = false },
        )
    }

    if (showButtonPicker) {
        HaEntitySinglePickerDialog(
            title = tr("Button entity", "Knop-entiteit"),
            icon = HaIcons.ButtonTap,
            items = state.haCache.buttonEntities,
            selectedEntityId = state.settings.buttonConfig.entityId,
            noneLabel = tr("HA event only (hassclock_alarm_action)", "Alleen HA-event (Node-RED)"),
            onSelect = { picked ->
                store.updateSettings {
                    it.copy(
                        buttonConfig = it.buttonConfig.copy(
                            entityId = picked?.entityId.orEmpty(),
                            friendlyName = picked?.name.orEmpty(),
                        )
                    )
                }
                showButtonPicker = false
            },
            onDismiss = { showButtonPicker = false },
        )
    }

    if (showDateTimePicker) {
        HaEntitySinglePickerDialog(
            title = tr("Sync next alarm", "Volgende wekker naar HA"),
            icon = HaIcons.HomeAssistant,
            items = state.haCache.dateTimeEntities,
            selectedEntityId = state.settings.nextAlarmSyncEntityId,
            noneLabel = tr("Off", "Uit"),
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
            TextButton(onClick = onClick) { Text(tr("Open", "Openen")) }
        }
    }
}
