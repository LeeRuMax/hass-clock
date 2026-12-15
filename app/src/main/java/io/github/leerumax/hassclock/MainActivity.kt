package io.github.leerumax.hassclock

import android.Manifest
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.nfc.NfcAdapter
import android.os.Build
import android.os.Bundle
import android.provider.AlarmClock
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.leerumax.hassclock.alarm.AlarmScheduler
import io.github.leerumax.hassclock.alarm.TimerService
import io.github.leerumax.hassclock.data.ClockStore
import io.github.leerumax.hassclock.ha.HaClient
import io.github.leerumax.hassclock.ha.HassClockBridge
import io.github.leerumax.hassclock.model.Alarm
import io.github.leerumax.hassclock.model.TimerItem
import io.github.leerumax.hassclock.spotify.SpotifyClient
import io.github.leerumax.hassclock.ui.components.HaIcons
import io.github.leerumax.hassclock.ui.screens.*
import io.github.leerumax.hassclock.ui.theme.HassClockTheme
import io.github.leerumax.hassclock.util.LocaleHelper
import io.github.leerumax.hassclock.widget.ClockWidgets
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.concurrent.Executors

class MainActivity : ComponentActivity() {

    private var initialTab by mutableIntStateOf(0)
    private val bgExec = Executors.newSingleThreadExecutor()
    private var nfcAdapter: NfcAdapter? = null
    private var nfcScanCallback: ((String) -> Unit)? = null

    private val notifPermLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { /* optional */ }

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(LocaleHelper.wrap(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        nfcAdapter = runCatching { NfcAdapter.getDefaultAdapter(this) }.getOrNull()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            notifPermLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }

        handleIncomingIntent(intent)
        AlarmScheduler.rescheduleAll(this)
        ClockWidgets.updateAll(this)

        setContent {
            HassClockTheme {
                HassClockApp(
                    initialTab = initialTab,
                    onTabSynced = { initialTab = it },
                )
            }
        }
    }

    fun setNfcScanListener(cb: ((String) -> Unit)?) {
        nfcScanCallback = cb
        if (cb != null) {
            enableNfcForeground()
        } else {
            runCatching { nfcAdapter?.disableForegroundDispatch(this) }
        }
    }

    private fun enableNfcForeground() {
        val adapter = nfcAdapter ?: return
        val pi = PendingIntent.getActivity(
            this,
            0,
            Intent(this, javaClass).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_MUTABLE,
        )
        runCatching { adapter.enableForegroundDispatch(this, pi, null, null) }
    }

    override fun onResume() {
        super.onResume()
        if (nfcScanCallback != null) enableNfcForeground()
        if (ClockStore.get(this).current.settings.nextAlarmWebhookUrl.isNotBlank()) {
            HassClockBridge.pushEvent(this, "sync")
        }
    }

    override fun onPause() {
        runCatching { nfcAdapter?.disableForegroundDispatch(this) }
        super.onPause()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        val nfcCb = nfcScanCallback
        if (nfcCb != null) {
            val tagHex = AlarmRingingActivity.extractNfcTagHex(intent)
            if (tagHex != null) {
                nfcCb(tagHex)
                return
            }
        }
        handleIncomingIntent(intent)
    }

    private fun handleIncomingIntent(intent: Intent?) {
        if (intent == null) return
        val tabExtra = intent.getIntExtra(EXTRA_OPEN_TAB, -1)
        if (tabExtra in 0..4) initialTab = tabExtra

        val store = ClockStore.get(this)

        // Handle Spotify OAuth PKCE callback: hassclock://spotify-callback?code=...&state=...
        val data = intent.data
        if (data != null && data.scheme == "hassclock" && data.host == "spotify-callback") {
            val err = data.getQueryParameter("error")
            val code = data.getQueryParameter("code")
            val stateParam = data.getQueryParameter("state")
            if (err != null) {
                Toast.makeText(this, "Spotify: $err", Toast.LENGTH_LONG).show()
                return
            }
            val sp = store.current.spotifyConfig
            if (!code.isNullOrBlank() && sp.pendingVerifier.isNotBlank() &&
                (sp.pendingState.isBlank() || sp.pendingState == stateParam)
            ) {
                Toast.makeText(this, getString(R.string.settings_spotify_connecting), Toast.LENGTH_SHORT).show()
                bgExec.execute {
                    val res = SpotifyClient.exchangeCodeForToken(sp, code, sp.pendingVerifier)
                    if (res.ok && res.config != null) {
                        store.updateSpotifyConfig { res.config }
                        val playlists = SpotifyClient.getUserPlaylists(res.config) { u -> store.updateSpotifyConfig { u } }
                        val devices = SpotifyClient.getDevices(res.config) { u -> store.updateSpotifyConfig { u } }
                        store.updateSpotifyCache(playlists = playlists, devices = devices)
                        runOnUiThread {
                            Toast.makeText(
                                this,
                                getString(R.string.settings_spotify_connected_user, res.config.userDisplayName),
                                Toast.LENGTH_LONG,
                            ).show()
                        }
                    } else {
                        runOnUiThread {
                            Toast.makeText(this, res.error, Toast.LENGTH_LONG).show()
                        }
                    }
                }
            }
            return
        }

        when (intent.action) {
            AlarmClock.ACTION_SHOW_ALARMS -> initialTab = 0
            AlarmClock.ACTION_SHOW_TIMERS -> initialTab = 2
            AlarmClock.ACTION_SET_ALARM -> {
                val h = intent.getIntExtra(AlarmClock.EXTRA_HOUR, -1)
                val m = intent.getIntExtra(AlarmClock.EXTRA_MINUTES, 0)
                val msg = intent.getStringExtra(AlarmClock.EXTRA_MESSAGE) ?: ""
                if (h in 0..23 && m in 0..59) {
                    store.upsertAlarm(Alarm(hour = h, minute = m, label = msg, enabled = true))
                    AlarmScheduler.rescheduleAll(this)
                }
                initialTab = 0
            }
            AlarmClock.ACTION_SET_TIMER -> {
                val lenSec = intent.getIntExtra(AlarmClock.EXTRA_LENGTH, 0)
                val msg = intent.getStringExtra(AlarmClock.EXTRA_MESSAGE) ?: ""
                if (lenSec > 0) {
                    val ms = lenSec * 1000L
                    val now = System.currentTimeMillis()
                    store.updateTimers {
                        it + TimerItem(
                            label = msg,
                            totalMs = ms,
                            remainingMs = ms,
                            running = true,
                            endEpochMs = now + ms,
                            announceViaVoice = store.current.voiceConfig.announceTimersByDefault,
                        )
                    }
                    TimerService.sync(this)
                    HassClockBridge.pushEventDebounced(this, "sync")
                }
                initialTab = 2
            }
        }
    }

    companion object {
        const val EXTRA_OPEN_TAB = "open_tab"
    }
}

private data class NavTab(val idx: Int, val icon: ImageVector, val label: String)

@Composable
private fun HassClockApp(
    initialTab: Int,
    onTabSynced: (Int) -> Unit,
) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val store = remember { ClockStore.get(ctx) }
    val state by store.state.collectAsState()

    var selectedTab by rememberSaveable(initialTab) { mutableIntStateOf(initialTab) }
    var showSettings by rememberSaveable { mutableStateOf(false) }
    var editingAlarm by remember { mutableStateOf<Pair<Alarm, Boolean>?>(null) }

    // Silent auto-sync on startup when preconfigured, stale (>6h), missing MA/v0.5 cache, or containing old indicator LEDs
    LaunchedEffect(state.haConfig.isConfigured) {
        val ha = state.haConfig
        val stale = System.currentTimeMillis() - ha.lastSyncEpochMs > 6 * 3600_000L
        val missingMaCache = state.haCache.musicAssistantEntryId.isNotBlank() &&
            state.haCache.cachedMaPlaylists.isEmpty() && state.haCache.cachedMaRadio.isEmpty()
        val missingV5Cache = state.haCache.persons.isEmpty() && state.haCache.conditionEntities.isEmpty()
        val hasStaleLed = state.haCache.allLights().any { HaClient.isIndicatorLight(it.entityId) }
        if (ha.isConfigured && (state.haCache.areas.isEmpty() || stale || missingMaCache || missingV5Cache || hasStaleLed)) {
            val res = withContext(Dispatchers.IO) { HaClient.testAndSync(ha, state.haCache) }
            if (res.ok && res.cache != null) {
                store.updateHaConfig {
                    it.copy(
                        externalUrl = it.externalUrl.ifBlank { res.discoveredExternalUrl },
                        lastKnownWorkingUrl = res.workingUrl,
                        haVersion = res.version,
                        lastSyncEpochMs = System.currentTimeMillis(),
                    )
                }
                store.updateHaCache(res.cache)
            }
        }
    }

    // Full-screen Settings route (respects systemBarsPadding cleanly — never overlaps Android nav bar)
    if (showSettings) {
        BackHandler { showSettings = false }
        SettingsDialog(
            state = state,
            onDismiss = { showSettings = false },
        )
        return
    }

    // Full-screen Alarm Editor route
    editingAlarm?.let { (alarm, isNew) ->
        BackHandler { editingAlarm = null }
        AlarmEditorDialog(
            initial = alarm,
            isNew = isNew,
            state = state,
            onDismiss = { editingAlarm = null },
            onDelete = if (isNew) null else {
                {
                    store.deleteAlarm(alarm.id)
                    AlarmScheduler.rescheduleAll(ctx)
                    editingAlarm = null
                }
            },
            onSave = { updated ->
                val enabledAlarm = updated.copy(enabled = true, skipUntilEpochMs = 0L)
                store.upsertAlarm(enabledAlarm)
                if (enabledAlarm.isBedtimeWakeAlarm) {
                    store.updateBedtime {
                        it.copy(
                            wakeHour = enabledAlarm.hour,
                            wakeMinute = enabledAlarm.minute,
                            activeDays = enabledAlarm.repeatDays,
                            wakeAlarmEnabled = true,
                        )
                    }
                }
                AlarmScheduler.rescheduleAll(ctx)
                editingAlarm = null
            },
        )
        return
    }

    val tabs = listOf(
        NavTab(0, HaIcons.Alarm, stringResource(R.string.tab_alarms)),
        NavTab(1, HaIcons.WorldClock, stringResource(R.string.tab_clock)),
        NavTab(2, HaIcons.Timer, stringResource(R.string.tab_timers)),
        NavTab(3, HaIcons.Stopwatch, stringResource(R.string.tab_stopwatch)),
        NavTab(4, HaIcons.Bedtime, stringResource(R.string.tab_bedtime)),
    )

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        bottomBar = {
            Column(modifier = Modifier.background(MaterialTheme.colorScheme.surfaceContainerLow)) {
                HorizontalDivider(thickness = 1.dp, color = MaterialTheme.colorScheme.outline)
                NavigationBar(
                    containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                    tonalElevation = 0.dp,
                ) {
                    tabs.forEach { tab ->
                        val active = selectedTab == tab.idx
                        NavigationBarItem(
                            selected = active,
                            onClick = {
                                selectedTab = tab.idx
                                onTabSynced(tab.idx)
                            },
                            icon = {
                                Icon(
                                    imageVector = tab.icon,
                                    contentDescription = tab.label,
                                    modifier = Modifier.size(22.dp),
                                )
                            },
                            label = {
                                Text(
                                    text = tab.label,
                                    maxLines = 1,
                                    softWrap = false,
                                    overflow = TextOverflow.Ellipsis,
                                    fontSize = 11.sp,
                                )
                            },
                            colors = NavigationBarItemDefaults.colors(
                                selectedIconColor = MaterialTheme.colorScheme.primary,
                                selectedTextColor = MaterialTheme.colorScheme.primary,
                                indicatorColor = MaterialTheme.colorScheme.primaryContainer,
                                unselectedIconColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                unselectedTextColor = MaterialTheme.colorScheme.onSurfaceVariant,
                            ),
                        )
                    }
                }
            }
        },
    ) { innerPadding ->
        Box(modifier = Modifier.fillMaxSize().padding(innerPadding)) {
            when (selectedTab) {
                0 -> AlarmsScreen(
                    state = state,
                    onOpenSettings = { showSettings = true },
                    onEditAlarm = { a -> editingAlarm = a to false },
                    onNewAlarm = { editingAlarm = Alarm() to true },
                )
                1 -> WorldClockScreen(
                    state = state,
                    onOpenSettings = { showSettings = true },
                )
                2 -> TimersScreen(
                    state = state,
                    onOpenSettings = { showSettings = true },
                )
                3 -> StopwatchScreen(
                    state = state,
                    onOpenSettings = { showSettings = true },
                )
                4 -> BedtimeScreen(
                    state = state,
                    onOpenSettings = { showSettings = true },
                    onEditWakeAlarm = { a -> editingAlarm = a to false },
                )
            }
        }
    }
}
