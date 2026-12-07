package io.github.leerumax.hassclock.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.leerumax.hassclock.R
import io.github.leerumax.hassclock.alarm.AlarmScheduler
import io.github.leerumax.hassclock.data.ClockState
import io.github.leerumax.hassclock.data.ClockStore
import io.github.leerumax.hassclock.ha.HassClockBridge
import io.github.leerumax.hassclock.model.WorldCity
import io.github.leerumax.hassclock.ui.components.HaCard
import io.github.leerumax.hassclock.ui.components.HaIcons
import io.github.leerumax.hassclock.ui.theme.HaBlue
import io.github.leerumax.hassclock.util.LocaleHelper
import io.github.leerumax.hassclock.widget.ClockWidgets
import kotlinx.coroutines.delay
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

@Composable
fun WorldClockScreen(
    state: ClockState,
    onOpenSettings: () -> Unit,
) {
    val ctx = LocalContext.current
    val store = remember { ClockStore.get(ctx) }
    var now by remember { mutableStateOf(ZonedDateTime.now()) }
    var showAddCity by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        while (true) {
            now = ZonedDateTime.now()
            delay(1000L)
        }
    }

    val nextAlarm = remember(state.alarms, now.minute) { AlarmScheduler.findNextAlarm(state.alarms, now) }
    val locale = remember(ctx) { LocaleHelper.activeLocale(ctx) }
    val timeFmt = remember(state.settings.showSecondsOnWorldClock, locale) {
        DateTimeFormatter.ofPattern(if (state.settings.showSecondsOnWorldClock) "HH:mm:ss" else "HH:mm", locale)
    }
    val dateFmt = remember(locale) { DateTimeFormatter.ofPattern("EEE d MMM", locale) }
    val localZone = ZoneId.systemDefault()
    val localOffsetSec = now.offset.totalSeconds

    Box(modifier = Modifier.fillMaxSize()) {
        LazyColumn(
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 96.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier.fillMaxSize(),
        ) {
            item {
                Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        stringResource(R.string.tab_world),
                        style = MaterialTheme.typography.headlineMedium,
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier.weight(1f),
                    )
                    IconButton(onClick = onOpenSettings) {
                        Icon(
                            Icons.Default.Settings,
                            contentDescription = stringResource(R.string.common_settings),
                            tint = if (state.haConfig.isConfigured) HaBlue else MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }

            item {
                HaCard(contentPadding = PaddingValues(horizontal = 20.dp, vertical = 22.dp)) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.fillMaxWidth()) {
                        Text(
                            text = now.format(timeFmt),
                            fontSize = if (state.settings.showSecondsOnWorldClock) 54.sp else 68.sp,
                            fontWeight = FontWeight.Light,
                            letterSpacing = 1.sp,
                        )
                        Spacer(Modifier.height(6.dp))
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Text(
                                text = now.format(dateFmt).replaceFirstChar { it.uppercase() },
                                style = MaterialTheme.typography.titleSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            if (nextAlarm != null) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Icon(HaIcons.Alarm, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(15.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text(
                                        text = AlarmScheduler.formatWidgetAlarmLabel(nextAlarm.triggerMillis, locale),
                                        style = MaterialTheme.typography.titleSmall,
                                        color = MaterialTheme.colorScheme.primary,
                                    )
                                }
                            }
                        }
                        Text(
                            text = localZone.id.replace('_', ' '),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
                            modifier = Modifier.padding(top = 4.dp),
                        )
                    }
                }
            }

            if (state.worldCities.isEmpty()) {
                item {
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier.fillMaxWidth().padding(top = 28.dp),
                    ) {
                        Text(
                            stringResource(R.string.world_no_cities),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            } else {
                items(state.worldCities, key = { it.zoneId }) { city ->
                    val cityTime = runCatching { now.withZoneSameInstant(ZoneId.of(city.zoneId)) }.getOrElse { now }
                    val diffMin = (cityTime.offset.totalSeconds - localOffsetSec) / 60
                    val diffHours = diffMin / 60
                    val diffRemMin = kotlin.math.abs(diffMin % 60)
                    val diffLabel = when {
                        diffMin == 0 -> stringResource(R.string.world_local_time)
                        diffMin > 0 -> {
                            val hStr = if (diffRemMin == 0) "$diffHours" else "$diffHours:${"%02d".format(diffRemMin)}"
                            stringResource(R.string.world_offset_plus, hStr)
                        }
                        else -> {
                            val hAbs = kotlin.math.abs(diffHours)
                            val hStr = if (diffRemMin == 0) "$hAbs" else "$hAbs:${"%02d".format(diffRemMin)}"
                            stringResource(R.string.world_offset_minus, hStr)
                        }
                    }
                    val dayDelta = when {
                        cityTime.toLocalDate().isAfter(now.toLocalDate()) -> stringResource(R.string.world_tomorrow)
                        cityTime.toLocalDate().isBefore(now.toLocalDate()) -> stringResource(R.string.world_yesterday)
                        else -> stringResource(R.string.world_today)
                    }

                    HaCard(contentPadding = PaddingValues(horizontal = 16.dp, vertical = 14.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(city.cityName, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Medium)
                                Text(
                                    "$dayDelta  •  $diffLabel",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            Text(
                                text = "%02d:%02d".format(cityTime.hour, cityTime.minute),
                                fontSize = 32.sp,
                                fontWeight = FontWeight.Light,
                            )
                            Spacer(Modifier.width(4.dp))
                            IconButton(
                                onClick = {
                                    store.updateWorldCities { list -> list.filterNot { it.zoneId == city.zoneId } }
                                    ClockWidgets.updateAll(ctx)
                                    HassClockBridge.pushEventDebounced(ctx, "sync")
                                },
                                modifier = Modifier.size(32.dp),
                            ) {
                                Icon(Icons.Default.Close, contentDescription = stringResource(R.string.common_remove), modifier = Modifier.size(18.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                }
            }
        }

        FloatingActionButton(
            onClick = { showAddCity = true },
            containerColor = MaterialTheme.colorScheme.primary,
            contentColor = MaterialTheme.colorScheme.onPrimary,
            shape = RoundedCornerShape(14.dp),
            modifier = Modifier.align(Alignment.BottomEnd).padding(18.dp).size(56.dp),
        ) {
            Icon(Icons.Default.Add, contentDescription = stringResource(R.string.world_add_city), modifier = Modifier.size(26.dp))
        }
    }

    if (showAddCity) {
        AddCityDialog(
            existing = state.worldCities.map { it.zoneId }.toSet(),
            onSelect = { city ->
                store.updateWorldCities { it + city }
                ClockWidgets.updateAll(ctx)
                HassClockBridge.pushEventDebounced(ctx, "sync")
                showAddCity = false
            },
            onDismiss = { showAddCity = false },
        )
    }
}

@Composable
private fun AddCityDialog(
    existing: Set<String>,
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
            WorldCity("America/Denver", "Denver", country("US")),
            WorldCity("America/Los_Angeles", "Los Angeles", country("US")),
            WorldCity("America/Toronto", "Toronto", country("CA")),
            WorldCity("America/Vancouver", "Vancouver", country("CA")),
            WorldCity("America/Sao_Paulo", "São Paulo", country("BR")),
            WorldCity("America/Mexico_City", "Mexico City", country("MX")),
            WorldCity("America/Curacao", "Curaçao", country("CW")),
            WorldCity("Asia/Dubai", "Dubai", country("AE")),
            WorldCity("Asia/Kolkata", "Mumbai / Delhi", country("IN")),
            WorldCity("Asia/Bangkok", "Bangkok", country("TH")),
            WorldCity("Asia/Singapore", "Singapore", country("SG")),
            WorldCity("Asia/Hong_Kong", "Hong Kong", country("HK")),
            WorldCity("Asia/Shanghai", "Shanghai", country("CN")),
            WorldCity("Asia/Tokyo", "Tokyo", country("JP")),
            WorldCity("Asia/Seoul", "Seoul", country("KR")),
            WorldCity("Australia/Sydney", "Sydney", country("AU")),
            WorldCity("Australia/Melbourne", "Melbourne", country("AU")),
            WorldCity("Pacific/Auckland", "Auckland", country("NZ")),
            WorldCity("Africa/Johannesburg", "Johannesburg", country("ZA")),
            WorldCity("Africa/Cairo", "Cairo", country("EG")),
            WorldCity("UTC", "UTC", utcLabel),
        )
        val popIds = popular.map { it.zoneId }.toSet()
        val extra = ZoneId.getAvailableZoneIds()
            .filter { '/' in it && !it.startsWith("Etc/") && it !in popIds }
            .sorted()
            .map { id ->
                val city = id.substringAfterLast('/').replace('_', ' ')
                val region = id.substringBefore('/').replace('_', ' ')
                WorldCity(id, city, region)
            }
        popular + extra
    }

    val q = query.trim()
    val filtered = remember(q, existing, allZones) {
        allZones.filter {
            it.zoneId !in existing && (
                q.isEmpty() ||
                    it.cityName.contains(q, true) ||
                    it.country.contains(q, true) ||
                    it.zoneId.contains(q, true)
                )
        }.take(45)
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.world_add_city)) },
        text = {
            Column(modifier = Modifier.heightIn(max = 420.dp)) {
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
