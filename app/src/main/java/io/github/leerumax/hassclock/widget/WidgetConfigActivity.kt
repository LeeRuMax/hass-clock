package io.github.leerumax.hassclock.widget

import android.appwidget.AppWidgetManager
import android.content.Context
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import io.github.leerumax.hassclock.R
import io.github.leerumax.hassclock.data.ClockStore
import io.github.leerumax.hassclock.model.WorldCity
import io.github.leerumax.hassclock.ui.components.*
import io.github.leerumax.hassclock.ui.theme.HaBlue
import io.github.leerumax.hassclock.ui.theme.HassClockTheme
import io.github.leerumax.hassclock.util.LocaleHelper
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.Locale

/**
 * Home Assistant style optional widget configuration screen (accessible via long-press -> Settings).
 */
class WidgetConfigActivity : ComponentActivity() {

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(LocaleHelper.wrap(newBase))
    }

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
    val ctx = LocalContext.current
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
                    title = stringResource(R.string.widget_settings_title),
                    onBack = onCancel,
                    actionLabel = stringResource(R.string.common_save),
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
                HaSectionHeader(icon = HaIcons.Tune, title = stringResource(R.string.widget_appearance), iconTint = HaBlue)
                Spacer(Modifier.height(10.dp))
                if (kind == WidgetKind.ANALOG) {
                    HaSegmentedRow(
                        options = listOf(
                            SegmentOption(WidgetStyle.HOME_ASSISTANT, stringResource(R.string.widget_style_dark)),
                            SegmentOption(WidgetStyle.LIGHT, stringResource(R.string.widget_style_light)),
                        ),
                        selected = if (cfg.style == WidgetStyle.LIGHT) WidgetStyle.LIGHT else WidgetStyle.HOME_ASSISTANT,
                        onSelect = { cfg = cfg.copy(style = it) },
                    )
                } else {
                    HaSegmentedRow(
                        options = listOf(
                            SegmentOption(WidgetStyle.GOOGLE_PILL, "Google"),
                            SegmentOption(WidgetStyle.HOME_ASSISTANT, "HA"),
                            SegmentOption(WidgetStyle.TRANSPARENT, stringResource(R.string.widget_style_clear)),
                            SegmentOption(WidgetStyle.LIGHT, stringResource(R.string.widget_style_light)),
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
                        title = stringResource(R.string.settings_show_seconds),
                        checked = cfg.showSeconds,
                        onCheckedChange = { cfg = cfg.copy(showSeconds = it) },
                    )
                }
            }

            // Linked alarm picker (for Alarm toggle widget)
            if (kind == WidgetKind.ALARM) {
                HaCard {
                    HaSectionHeader(icon = HaIcons.Alarm, title = stringResource(R.string.alarm_single), iconTint = HaBlue)
                    Spacer(Modifier.height(6.dp))
                    RadioOptionRow(
                        title = stringResource(R.string.widget_next_active_alarm),
                        subtitle = "",
                        selected = cfg.alarmId.isBlank(),
                        onClick = { cfg = cfg.copy(alarmId = "") },
                    )
                    state.alarms.forEach { alarm ->
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        RadioOptionRow(
                            title = "${alarm.formattedTime()}  ${alarm.label.ifBlank { stringResource(R.string.alarm_single) }}",
                            subtitle = WidgetFormatters.formatRepeatDaysStrip(ctx, alarm.repeatDays),
                            selected = cfg.alarmId == alarm.id,
                            onClick = { cfg = cfg.copy(alarmId = alarm.id) },
                        )
                    }
                }
            }

            // Dual city pickers (for World Digital and Dual Analog widgets)
            if (kind == WidgetKind.WORLD || kind == WidgetKind.DUAL_ANALOG) {
                HaCard {
                    HaSectionHeader(icon = HaIcons.WorldClock, title = stringResource(R.string.widget_cities), iconTint = HaBlue)
                    Spacer(Modifier.height(6.dp))
                    HaListTile(
                        icon = HaIcons.WorldClock,
                        iconTint = HaBlue,
                        title = stringResource(R.string.widget_city_1),
                        value = "${resolvedCities.first.cityName} (${resolvedCities.first.zoneId})",
                        onClick = { pickingCitySlot = 1 },
                    )
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    HaListTile(
                        icon = HaIcons.WorldClock,
                        iconTint = HaBlue,
                        title = stringResource(R.string.widget_city_2),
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
    val ctx = LocalContext.current
    val locale = remember(ctx) { LocaleHelper.activeLocale(ctx) }
    val utcLabel = stringResource(R.string.world_universal_time)
    var query by remember { mutableStateOf("") }
    val allZones = remember(locale, utcLabel) {
        fun country(iso: String) = Locale.Builder().setRegion(iso).build().getDisplayCountry(locale)
        val popular = listOf(
            WorldCity("Europe/Amsterdam", "Amsterdam", country("NL")),
            WorldCity("Europe/London", "London", country("GB")),
            WorldCity("Europe/Dublin", "Dublin", country("IE")),
            WorldCity("Europe/Brussels", "Brussels", country("BE")),
            WorldCity("Europe/Paris", "Paris", country("FR")),
            WorldCity("Europe/Berlin", "Berlin", country("DE")),
            WorldCity("Europe/Madrid", "Madrid", country("ES")),
            WorldCity("Europe/Rome", "Rome", country("IT")),
            WorldCity("Europe/Lisbon", "Lisbon", country("PT")),
            WorldCity("Europe/Zurich", "Zurich", country("CH")),
            WorldCity("Europe/Athens", "Athens", country("GR")),
            WorldCity("Europe/Stockholm", "Stockholm", country("SE")),
            WorldCity("America/New_York", "New York", country("US")),
            WorldCity("America/Chicago", "Chicago", country("US")),
            WorldCity("America/Los_Angeles", "Los Angeles", country("US")),
            WorldCity("America/Toronto", "Toronto", country("CA")),
            WorldCity("America/Curacao", "Curaçao", country("CW")),
            WorldCity("Asia/Dubai", "Dubai", country("AE")),
            WorldCity("Asia/Kolkata", "Mumbai / Delhi", country("IN")),
            WorldCity("Asia/Bangkok", "Bangkok", country("TH")),
            WorldCity("Asia/Singapore", "Singapore", country("SG")),
            WorldCity("Asia/Tokyo", "Tokyo", country("JP")),
            WorldCity("Asia/Seoul", "Seoul", country("KR")),
            WorldCity("Australia/Sydney", "Sydney", country("AU")),
            WorldCity("Pacific/Auckland", "Auckland", country("NZ")),
            WorldCity("UTC", "UTC", utcLabel),
        )
        val popIds = popular.map { it.zoneId }.toSet()
        val extra = ZoneId.getAvailableZoneIds()
            .filter { '/' in it && !it.startsWith("Etc/") && it !in popIds }
            .sorted()
            .map { id -> WorldCity(id, WidgetFormatters.cityNameForZone(id), id.substringBefore('/').replace('_', ' ')) }
        popular + extra
    }

    val q = query.trim()
    val filtered = remember(q, allZones) {
        allZones.filter {
            q.isEmpty() ||
                it.cityName.contains(q, true) ||
                it.country.contains(q, true) ||
                it.zoneId.contains(q, true)
        }.take(45)
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.world_select_city)) },
        text = {
            Column(modifier = Modifier.heightIn(max = 400.dp)) {
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    placeholder = { Text(stringResource(R.string.world_search_city)) },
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
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.common_close)) }
        },
    )
}
