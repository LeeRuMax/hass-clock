package io.github.leerumax.hassclock.widget

import android.appwidget.AppWidgetManager
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import io.github.leerumax.hassclock.data.ClockStore
import io.github.leerumax.hassclock.model.WorldCity
import io.github.leerumax.hassclock.ui.components.*
import io.github.leerumax.hassclock.ui.theme.HaBlue
import io.github.leerumax.hassclock.ui.theme.HassClockTheme
import io.github.leerumax.hassclock.ui.theme.tr
import java.time.ZoneId
import java.time.ZonedDateTime

/**
 * Home Assistant style optional widget configuration screen (accessible via long-press -> Settings).
 */
class WidgetConfigActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        val widgetId = intent.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID)
        if (widgetId == AppWidgetManager.INVALID_APPWIDGET_ID) {
            setResult(RESULT_CANCELED)
            finish()
            return
        }

        val mgr = AppWidgetManager.getInstance(this)
        val kind = ClockWidgets.kindForClassName(mgr.getAppWidgetInfo(widgetId)?.provider?.className)
        val initial = WidgetPrefs.get(this, widgetId, kind)
        val store = ClockStore.get(this)

        setResult(RESULT_CANCELED, Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, widgetId))

        setContent {
            HassClockTheme {
                WidgetConfigScreen(
                    kind = kind,
                    initial = initial,
                    store = store,
                    onCancel = { finish() },
                    onSave = { updated ->
                        WidgetPrefs.save(this, widgetId, updated)
                        ClockWidgets.updateSingle(this, widgetId)
                        setResult(RESULT_OK, Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, widgetId))
                        finish()
                    },
                )
            }
        }
    }
}

@Composable
private fun WidgetConfigScreen(
    kind: WidgetKind,
    initial: WidgetConfig,
    store: ClockStore,
    onCancel: () -> Unit,
    onSave: (WidgetConfig) -> Unit,
) {
    val state by store.state.collectAsState()
    var cfg by remember { mutableStateOf(initial) }
    var pickingCitySlot by remember { mutableStateOf<Int?>(null) }

    val resolvedCities = remember(cfg, state.worldCities) {
        WidgetFormatters.resolveDualCities(cfg, state.worldCities)
    }

    Scaffold(
        topBar = {
            Column(modifier = Modifier.statusBarsPadding()) {
                HaTopBar(
                    title = tr("Widget settings", "Widget-instellingen"),
                    onBack = onCancel,
                    actionLabel = tr("Save", "Opslaan"),
                    onAction = { onSave(cfg) },
                )
            }
        },
    ) { pad ->
        Column(
            verticalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier
                .fillMaxSize()
                .padding(pad)
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
        ) {
            // Style selector
            HaCard {
                HaSectionHeader(icon = HaIcons.Tune, title = tr("Appearance", "Uiterlijk"), iconTint = HaBlue)
                Spacer(Modifier.height(10.dp))
                if (kind == WidgetKind.ANALOG) {
                    HaSegmentedRow(
                        options = listOf(
                            SegmentOption(WidgetStyle.HOME_ASSISTANT, tr("Dark", "Donker")),
                            SegmentOption(WidgetStyle.LIGHT, tr("Light", "Licht")),
                        ),
                        selected = if (cfg.style == WidgetStyle.LIGHT) WidgetStyle.LIGHT else WidgetStyle.HOME_ASSISTANT,
                        onSelect = { cfg = cfg.copy(style = it) },
                    )
                } else {
                    HaSegmentedRow(
                        options = listOf(
                            SegmentOption(WidgetStyle.GOOGLE_PILL, "Google"),
                            SegmentOption(WidgetStyle.HOME_ASSISTANT, "HA"),
                            SegmentOption(WidgetStyle.TRANSPARENT, tr("Clear", "Transp.")),
                            SegmentOption(WidgetStyle.LIGHT, tr("Light", "Licht")),
                        ),
                        selected = cfg.style,
                        onSelect = { cfg = cfg.copy(style = it) },
                    )
                }
            }

            // Show seconds toggle (for digital clock widgets)
            if (kind == WidgetKind.DIGITAL || kind == WidgetKind.COMPACT || kind == WidgetKind.WORLD) {
                HaCard {
                    HaSwitchRow(
                        title = tr("Show seconds", "Seconden tonen"),
                        checked = cfg.showSeconds,
                        onCheckedChange = { cfg = cfg.copy(showSeconds = it) },
                    )
                }
            }

            // Linked alarm picker (for Alarm toggle widget)
            if (kind == WidgetKind.ALARM) {
                HaCard {
                    HaSectionHeader(icon = HaIcons.Alarm, title = tr("Alarm", "Wekker"), iconTint = HaBlue)
                    Spacer(Modifier.height(6.dp))
                    RadioOptionRow(
                        title = tr("Next active alarm", "Volgende actieve wekker"),
                        subtitle = "",
                        selected = cfg.alarmId.isBlank(),
                        onClick = { cfg = cfg.copy(alarmId = "") },
                    )
                    state.alarms.forEach { alarm ->
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        RadioOptionRow(
                            title = "${alarm.formattedTime()}  ${alarm.label.ifBlank { tr("Alarm", "Wekker") }}",
                            subtitle = WidgetFormatters.formatRepeatDaysStrip(alarm.repeatDays, java.util.Locale.getDefault().language == "nl"),
                            selected = cfg.alarmId == alarm.id,
                            onClick = { cfg = cfg.copy(alarmId = alarm.id) },
                        )
                    }
                }
            }

            // Dual city pickers (for World Digital and Dual Analog widgets)
            if (kind == WidgetKind.WORLD || kind == WidgetKind.DUAL_ANALOG) {
                HaCard {
                    HaSectionHeader(icon = HaIcons.WorldClock, title = tr("Cities", "Steden"), iconTint = HaBlue)
                    Spacer(Modifier.height(6.dp))
                    HaListTile(
                        icon = HaIcons.WorldClock,
                        iconTint = HaBlue,
                        title = tr("City 1", "Stad 1"),
                        value = "${resolvedCities.first.cityName} (${resolvedCities.first.zoneId})",
                        onClick = { pickingCitySlot = 1 },
                    )
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    HaListTile(
                        icon = HaIcons.WorldClock,
                        iconTint = HaBlue,
                        title = tr("City 2", "Stad 2"),
                        value = "${resolvedCities.second.cityName} (${resolvedCities.second.zoneId})",
                        onClick = { pickingCitySlot = 2 },
                    )
                }
            }
        }
    }

    val slot = pickingCitySlot
    if (slot != null) {
        WidgetCityPickerDialog(
            onSelect = { city ->
                cfg = if (slot == 1) {
                    cfg.copy(city1Zone = city.zoneId, city1Name = city.cityName)
                } else {
                    cfg.copy(city2Zone = city.zoneId, city2Name = city.cityName)
                }
                pickingCitySlot = null
            },
            onDismiss = { pickingCitySlot = null },
        )
    }
}

@Composable
private fun RadioOptionRow(
    title: String,
    subtitle: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onClick() }
            .padding(vertical = 8.dp),
    ) {
        RadioButton(selected = selected, onClick = onClick)
        Spacer(Modifier.width(8.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
            if (subtitle.isNotBlank()) {
                Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
private fun WidgetCityPickerDialog(
    onSelect: (WorldCity) -> Unit,
    onDismiss: () -> Unit,
) {
    var query by remember { mutableStateOf("") }
    val allZones = remember {
        val popular = listOf(
            WorldCity("Europe/Amsterdam", "Amsterdam", "Netherlands"),
            WorldCity("Europe/London", "London", "United Kingdom"),
            WorldCity("Europe/Dublin", "Dublin", "Ireland"),
            WorldCity("Europe/Brussels", "Brussels", "Belgium"),
            WorldCity("Europe/Paris", "Paris", "France"),
            WorldCity("Europe/Berlin", "Berlin", "Germany"),
            WorldCity("Europe/Madrid", "Madrid", "Spain"),
            WorldCity("Europe/Rome", "Rome", "Italy"),
            WorldCity("Europe/Lisbon", "Lisbon", "Portugal"),
            WorldCity("Europe/Zurich", "Zurich", "Switzerland"),
            WorldCity("Europe/Athens", "Athens", "Greece"),
            WorldCity("Europe/Stockholm", "Stockholm", "Sweden"),
            WorldCity("America/New_York", "New York", "USA"),
            WorldCity("America/Chicago", "Chicago", "USA"),
            WorldCity("America/Los_Angeles", "Los Angeles", "USA"),
            WorldCity("America/Toronto", "Toronto", "Canada"),
            WorldCity("America/Curacao", "Curaçao", "Caribbean"),
            WorldCity("Asia/Dubai", "Dubai", "UAE"),
            WorldCity("Asia/Kolkata", "Mumbai / Delhi", "India"),
            WorldCity("Asia/Bangkok", "Bangkok", "Thailand"),
            WorldCity("Asia/Singapore", "Singapore", "Singapore"),
            WorldCity("Asia/Tokyo", "Tokyo", "Japan"),
            WorldCity("Asia/Seoul", "Seoul", "South Korea"),
            WorldCity("Australia/Sydney", "Sydney", "Australia"),
            WorldCity("Pacific/Auckland", "Auckland", "New Zealand"),
            WorldCity("UTC", "UTC", "Universal Time"),
        )
        val popIds = popular.map { it.zoneId }.toSet()
        val extra = ZoneId.getAvailableZoneIds()
            .filter { '/' in it && !it.startsWith("Etc/") && it !in popIds }
            .sorted()
            .map { id -> WorldCity(id, WidgetFormatters.cityNameForZone(id), id.substringBefore('/').replace('_', ' ')) }
        popular + extra
    }

    val q = query.trim()
    val filtered = remember(q) {
        allZones.filter {
            q.isEmpty() ||
                it.cityName.contains(q, true) ||
                it.country.contains(q, true) ||
                it.zoneId.contains(q, true)
        }.take(45)
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(tr("Select city", "Kies stad")) },
        text = {
            Column(modifier = Modifier.heightIn(max = 400.dp)) {
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    placeholder = { Text(tr("Search city...", "Zoek stad...")) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(8.dp))
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    filtered.forEach { city ->
                        val t = runCatching { ZonedDateTime.now(ZoneId.of(city.zoneId)) }.getOrNull()
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { onSelect(city) }
                                .padding(vertical = 10.dp, horizontal = 4.dp),
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(city.cityName, fontWeight = FontWeight.Medium)
                                Text(city.country, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            if (t != null) {
                                Text("%02d:%02d".format(t.hour, t.minute), style = MaterialTheme.typography.titleMedium)
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text(tr("Close", "Sluiten")) }
        },
    )
}
