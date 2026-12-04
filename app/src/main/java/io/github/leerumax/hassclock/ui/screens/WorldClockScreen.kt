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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.leerumax.hassclock.alarm.AlarmScheduler
import io.github.leerumax.hassclock.data.ClockState
import io.github.leerumax.hassclock.data.ClockStore
import io.github.leerumax.hassclock.model.WorldCity
import io.github.leerumax.hassclock.ui.components.HaCard
import io.github.leerumax.hassclock.ui.components.HaIcons
import io.github.leerumax.hassclock.ui.theme.HaBlue
import io.github.leerumax.hassclock.ui.theme.tr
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
    val locale = Locale.getDefault()
    val timeFmt = remember(state.settings.showSecondsOnWorldClock) {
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
                        tr("World Clock", "Wereldklok"),
                        style = MaterialTheme.typography.headlineMedium,
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier.weight(1f),
                    )
                    IconButton(onClick = onOpenSettings) {
                        Icon(
                            Icons.Default.Settings,
                            contentDescription = tr("Settings", "Instellingen"),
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
                                        text = AlarmScheduler.formatWidgetAlarmLabel(nextAlarm.triggerMillis),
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
                            tr("No cities", "Geen steden toegevoegd"),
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
                        diffMin == 0 -> tr("Local time", "Lokale tijd")
                        diffMin > 0 -> {
                            val hStr = if (diffRemMin == 0) "$diffHours" else "$diffHours:${"%02d".format(diffRemMin)}"
                            tr("+$hStr h", "+$hStr uur")
                        }
                        else -> {
                            val hAbs = kotlin.math.abs(diffHours)
                            val hStr = if (diffRemMin == 0) "$hAbs" else "$hAbs:${"%02d".format(diffRemMin)}"
                            tr("-$hStr h", "-$hStr uur")
                        }
                    }
                    val dayDelta = when {
                        cityTime.toLocalDate().isAfter(now.toLocalDate()) -> tr("Tomorrow", "Morgen")
                        cityTime.toLocalDate().isBefore(now.toLocalDate()) -> tr("Yesterday", "Gisteren")
                        else -> tr("Today", "Vandaag")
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
                                },
                                modifier = Modifier.size(32.dp),
                            ) {
                                Icon(Icons.Default.Close, contentDescription = tr("Remove", "Verwijderen"), modifier = Modifier.size(18.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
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
            Icon(Icons.Default.Add, contentDescription = tr("Add city", "Stad toevoegen"), modifier = Modifier.size(26.dp))
        }
    }

    if (showAddCity) {
        AddCityDialog(
            existing = state.worldCities.map { it.zoneId }.toSet(),
            onSelect = { city ->
                store.updateWorldCities { it + city }
                ClockWidgets.updateAll(ctx)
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
            WorldCity("America/Denver", "Denver", "USA"),
            WorldCity("America/Los_Angeles", "Los Angeles", "USA"),
            WorldCity("America/Toronto", "Toronto", "Canada"),
            WorldCity("America/Vancouver", "Vancouver", "Canada"),
            WorldCity("America/Sao_Paulo", "São Paulo", "Brazil"),
            WorldCity("America/Mexico_City", "Mexico City", "Mexico"),
            WorldCity("America/Curacao", "Curaçao", "Caribbean"),
            WorldCity("Asia/Dubai", "Dubai", "UAE"),
            WorldCity("Asia/Kolkata", "Mumbai / Delhi", "India"),
            WorldCity("Asia/Bangkok", "Bangkok", "Thailand"),
            WorldCity("Asia/Singapore", "Singapore", "Singapore"),
            WorldCity("Asia/Hong_Kong", "Hong Kong", "China"),
            WorldCity("Asia/Shanghai", "Shanghai", "China"),
            WorldCity("Asia/Tokyo", "Tokyo", "Japan"),
            WorldCity("Asia/Seoul", "Seoul", "South Korea"),
            WorldCity("Australia/Sydney", "Sydney", "Australia"),
            WorldCity("Australia/Melbourne", "Melbourne", "Australia"),
            WorldCity("Pacific/Auckland", "Auckland", "New Zealand"),
            WorldCity("Africa/Johannesburg", "Johannesburg", "South Africa"),
            WorldCity("Africa/Cairo", "Cairo", "Egypt"),
            WorldCity("UTC", "UTC", "Universal Time"),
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
    val filtered = remember(q, existing) {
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
        title = { Text(tr("Add city", "Stad toevoegen")) },
        text = {
            Column(modifier = Modifier.heightIn(max = 420.dp)) {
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
