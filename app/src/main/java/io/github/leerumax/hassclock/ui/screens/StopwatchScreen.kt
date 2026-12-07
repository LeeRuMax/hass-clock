package io.github.leerumax.hassclock.ui.screens

import android.os.SystemClock
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.leerumax.hassclock.R
import io.github.leerumax.hassclock.data.ClockState
import io.github.leerumax.hassclock.ha.HassClockBridge
import io.github.leerumax.hassclock.ui.components.HaCard
import io.github.leerumax.hassclock.ui.theme.HaBlue
import io.github.leerumax.hassclock.widget.ClockWidgets
import io.github.leerumax.hassclock.widget.WidgetPrefs
import io.github.leerumax.hassclock.widget.WidgetStopwatchState
import kotlinx.coroutines.delay
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

@Composable
fun StopwatchScreen(
    state: ClockState,
    onOpenSettings: () -> Unit,
) {
    val ctx = LocalContext.current
    val sw by remember { WidgetPrefs.stopwatchFlow(ctx) }.collectAsState()
    var displayMs by remember(sw) { mutableLongStateOf(sw.currentElapsedMs(SystemClock.elapsedRealtime())) }

    LaunchedEffect(sw.running, sw.startedElapsedMs, sw.accumulatedMs) {
        if (!sw.running) {
            displayMs = sw.currentElapsedMs(SystemClock.elapsedRealtime())
        } else {
            while (true) {
                displayMs = sw.currentElapsedMs(SystemClock.elapsedRealtime())
                delay(30L)
            }
        }
    }

    val primary = MaterialTheme.colorScheme.primary
    val tickColor = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.35f)
    val trackColor = MaterialTheme.colorScheme.surfaceContainerHigh

    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier.fillMaxSize().padding(horizontal = 16.dp, vertical = 12.dp),
    ) {
        Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(
                stringResource(R.string.widget_stopwatch_label),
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

        Spacer(Modifier.height(18.dp))

        // Clean outer progress ring + tick dial — digits stay 100% unobstructed!
        Box(contentAlignment = Alignment.Center, modifier = Modifier.size(256.dp)) {
            Canvas(modifier = Modifier.fillMaxSize()) {
                val cx = size.width / 2f
                val cy = size.height / 2f
                val outerR = min(cx, cy) - 8.dp.toPx()
                val ringR = outerR - 18.dp.toPx()
                val ringStroke = 6.dp.toPx()

                for (i in 0 until 60) {
                    val deg = i * 6.0 - 90.0
                    val rad = Math.toRadians(deg)
                    val isMajor = i % 5 == 0
                    val rStart = if (isMajor) outerR - 10.dp.toPx() else outerR - 6.dp.toPx()
                    drawLine(
                        color = if (isMajor) primary.copy(alpha = 0.65f) else tickColor,
                        start = Offset(cx + cos(rad).toFloat() * rStart, cy + sin(rad).toFloat() * rStart),
                        end = Offset(cx + cos(rad).toFloat() * outerR, cy + sin(rad).toFloat() * outerR),
                        strokeWidth = if (isMajor) 2.dp.toPx() else 1.2.dp.toPx(),
                        cap = StrokeCap.Round,
                    )
                }

                // Background ring track
                drawCircle(
                    color = trackColor,
                    radius = ringR,
                    center = Offset(cx, cy),
                    style = Stroke(width = ringStroke),
                )

                // Active 60-second sweep arc + marker dot on ring edge
                val secFrac = (displayMs % 60_000L) / 60_000f
                if (displayMs > 0L) {
                    drawArc(
                        color = primary,
                        startAngle = -90f,
                        sweepAngle = 360f * secFrac,
                        useCenter = false,
                        topLeft = Offset(cx - ringR, cy - ringR),
                        size = Size(ringR * 2f, ringR * 2f),
                        style = Stroke(width = ringStroke, cap = StrokeCap.Round),
                    )
                }
                val dotRad = Math.toRadians(secFrac * 360.0 - 90.0)
                drawCircle(
                    color = primary,
                    radius = 5.5.dp.toPx(),
                    center = Offset(cx + cos(dotRad).toFloat() * ringR, cy + sin(dotRad).toFloat() * ringR),
                )
            }

            Text(
                text = formatStopwatch(displayMs),
                fontSize = 38.sp,
                fontWeight = FontWeight.Light,
                color = MaterialTheme.colorScheme.onSurface,
            )
        }

        Spacer(Modifier.height(22.dp))

        Row(
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp),
        ) {
            OutlinedButton(
                onClick = {
                    val now = SystemClock.elapsedRealtime()
                    if (sw.running) {
                        WidgetPrefs.saveStopwatch(ctx, sw.withLap(now))
                    } else {
                        WidgetPrefs.saveStopwatch(ctx, WidgetStopwatchState())
                        ClockWidgets.updateAll(ctx)
                    }
                    HassClockBridge.pushEventDebounced(ctx, "sync")
                },
                enabled = sw.running || displayMs > 0L,
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.weight(1f).height(52.dp),
            ) {
                Text(
                    stringResource(if (sw.running) R.string.stopwatch_lap else R.string.common_reset),
                    fontSize = 15.sp,
                )
            }

            Button(
                onClick = {
                    val next = sw.toggled(SystemClock.elapsedRealtime())
                    WidgetPrefs.saveStopwatch(ctx, next)
                    ClockWidgets.updateAll(ctx)
                    HassClockBridge.pushEventDebounced(ctx, "sync")
                },
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.weight(1f).height(52.dp),
            ) {
                Text(
                    stringResource(
                        when {
                            sw.running -> R.string.common_pause
                            displayMs > 0L -> R.string.common_resume
                            else -> R.string.common_start
                        }
                    ),
                    fontSize = 15.sp,
                )
            }
        }

        Spacer(Modifier.height(14.dp))

        if (sw.laps.isNotEmpty()) {
            LazyColumn(
                verticalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth().weight(1f),
            ) {
                itemsIndexed(sw.laps) { _, lap ->
                    HaCard(contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text("#${lap.index}", color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Text("+${formatStopwatch(lap.lapMs)}", color = MaterialTheme.colorScheme.primary)
                            Text(formatStopwatch(lap.totalMs), fontWeight = FontWeight.Medium)
                        }
                    }
                }
            }
        }
    }
}

private fun formatStopwatch(ms: Long): String {
    val safe = ms.coerceAtLeast(0L)
    val mins = safe / 60_000L
    val secs = (safe % 60_000L) / 1000L
    val hundredths = (safe % 1000L) / 10L
    return "%02d:%02d.%02d".format(mins, secs, hundredths)
}
