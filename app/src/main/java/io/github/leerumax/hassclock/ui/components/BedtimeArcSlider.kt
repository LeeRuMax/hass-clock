package io.github.leerumax.hassclock.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.leerumax.hassclock.R
import io.github.leerumax.hassclock.ui.theme.HaBlue
import io.github.leerumax.hassclock.ui.theme.SunriseAmber
import kotlin.math.*

/**
 * 24-hour circular bedtime & wake-up arc slider in Home Assistant style.
 * Top = 00:00, Right = 06:00, Bottom = 12:00, Left = 18:00.
 * Only captures drags starting near the Bedtime or Wake handle so page scrolling works smoothly!
 */
@Composable
fun BedtimeArcSlider(
    bedtimeHour: Int,
    bedtimeMinute: Int,
    wakeHour: Int,
    wakeMinute: Int,
    onTimesChanged: (bedH: Int, bedM: Int, wakeH: Int, wakeM: Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val haptic = LocalHapticFeedback.current
    val currentBed by rememberUpdatedState(bedtimeHour * 60 + bedtimeMinute)
    val currentWake by rememberUpdatedState(wakeHour * 60 + wakeMinute)

    val trackColor = MaterialTheme.colorScheme.surfaceContainerHigh
    val tickColor = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.28f)
    val majorTickColor = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f)
    val arcColor = HaBlue
    val textColor = MaterialTheme.colorScheme.onSurface

    val durationMin = remember(bedtimeHour, bedtimeMinute, wakeHour, wakeMinute) {
        val diff = (wakeHour * 60 + wakeMinute) - (bedtimeHour * 60 + bedtimeMinute)
        if (diff > 0) diff else diff + 24 * 60
    }
    val durH = durationMin / 60
    val durM = durationMin % 60

    Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = modifier) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier.size(276.dp),
        ) {
            Canvas(
                modifier = Modifier
                    .fillMaxSize()
                    .pointerInput(Unit) {
                        awaitEachGesture {
                            val down = awaitFirstDown(requireUnconsumed = false)
                            val cx = size.width / 2f
                            val cy = size.height / 2f
                            val strokeW = 24.dp.toPx()
                            val radius = min(cx, cy) - strokeW / 2f - 8.dp.toPx()
                            val bedPos = minutesToPoint(currentBed, cx, cy, radius)
                            val wakePos = minutesToPoint(currentWake, cx, cy, radius)
                            val dBed = hypot(down.position.x - bedPos.x, down.position.y - bedPos.y)
                            val dWake = hypot(down.position.x - wakePos.x, down.position.y - wakePos.y)
                            val hitRadius = 44.dp.toPx()
                            val handle = when {
                                dBed <= hitRadius && dBed <= dWake -> 1
                                dWake <= hitRadius -> 2
                                else -> 0
                            }
                            // Do NOT consume pointer events unless the user actually grabbed a handle!
                            if (handle == 0) return@awaitEachGesture
                            down.consume()

                            while (true) {
                                val event = awaitPointerEvent()
                                val change = event.changes.firstOrNull { it.id == down.id } ?: break
                                if (!change.pressed) break
                                change.consume()
                                val angleRad = atan2(change.position.y - cy, change.position.x - cx)
                                var deg = Math.toDegrees(angleRad.toDouble()) + 90.0
                                if (deg < 0) deg += 360.0
                                val rawMin = ((deg / 360.0) * 1440.0).roundToInt()
                                val snapped = ((rawMin + 2) / 5 * 5) % 1440
                                val newH = snapped / 60
                                val newM = snapped % 60
                                if (handle == 1 && snapped != currentBed) {
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    onTimesChanged(newH, newM, currentWake / 60, currentWake % 60)
                                } else if (handle == 2 && snapped != currentWake) {
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    onTimesChanged(currentBed / 60, currentBed % 60, newH, newM)
                                }
                            }
                        }
                    },
            ) {
                val cx = size.width / 2f
                val cy = size.height / 2f
                val strokeWidth = 24.dp.toPx()
                val radius = min(cx, cy) - strokeWidth / 2f - 8.dp.toPx()

                // Background circular track
                drawCircle(
                    color = trackColor,
                    radius = radius,
                    center = Offset(cx, cy),
                    style = Stroke(width = strokeWidth),
                )

                // Inner clock tick marks (48 half-hour ticks)
                val innerOuter = radius - strokeWidth / 2f - 5.dp.toPx()
                for (i in 0 until 48) {
                    val deg = i * 7.5 - 90.0
                    val rad = Math.toRadians(deg)
                    val isMajor = i % 12 == 0
                    val isHour = i % 2 == 0
                    val len = when {
                        isMajor -> 8.dp.toPx()
                        isHour -> 5.dp.toPx()
                        else -> 2.5.dp.toPx()
                    }
                    val p1 = Offset(cx + cos(rad).toFloat() * innerOuter, cy + sin(rad).toFloat() * innerOuter)
                    val p2 = Offset(cx + cos(rad).toFloat() * (innerOuter - len), cy + sin(rad).toFloat() * (innerOuter - len))
                    drawLine(
                        color = if (isMajor) majorTickColor else tickColor,
                        start = p1,
                        end = p2,
                        strokeWidth = if (isMajor) 2.dp.toPx() else 1.1.dp.toPx(),
                        cap = StrokeCap.Round,
                    )
                }

                // Active sleep arc
                val startDeg = (currentBed / 1440f) * 360f - 90f
                val sweepMin = ((currentWake - currentBed) + 1440) % 1440
                val sweepDeg = if (sweepMin == 0) 360f else (sweepMin / 1440f) * 360f

                drawArc(
                    color = arcColor,
                    startAngle = startDeg,
                    sweepAngle = sweepDeg,
                    useCenter = false,
                    topLeft = Offset(cx - radius, cy - radius),
                    size = Size(radius * 2f, radius * 2f),
                    style = Stroke(width = strokeWidth, cap = StrokeCap.Round),
                )

                // Bedtime handle (start — HA blue)
                val bedPt = minutesToPoint(currentBed, cx, cy, radius)
                drawCircle(color = Color(0xFF0288D1), radius = 12.dp.toPx(), center = bedPt)
                drawCircle(color = Color.White, radius = 5.dp.toPx(), center = bedPt)

                // Wake-up handle (end — HA amber)
                val wakePt = minutesToPoint(currentWake, cx, cy, radius)
                drawCircle(color = SunriseAmber, radius = 12.dp.toPx(), center = wakePt)
                drawCircle(color = Color(0xFF261600), radius = 5.dp.toPx(), center = wakePt)
            }

            // Hour markers cleanly inside ticks (never overlapping the tick lines!)
            Text("0", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.align(Alignment.TopCenter).padding(top = 52.dp))
            Text("12", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 52.dp))
            Text("18", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.align(Alignment.CenterStart).padding(start = 54.dp))
            Text("6", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.align(Alignment.CenterEnd).padding(end = 56.dp))

            // Center readouts with crisp vector icons (zero emojis)
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(HaIcons.Bedtime, contentDescription = null, tint = HaBlue, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = "%02d:%02d".format(bedtimeHour, bedtimeMinute),
                        fontSize = 24.sp,
                        fontWeight = FontWeight.Medium,
                        color = textColor,
                    )
                }
                Spacer(Modifier.height(6.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(HaIcons.Alarm, contentDescription = null, tint = SunriseAmber, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = "%02d:%02d".format(wakeHour, wakeMinute),
                        fontSize = 24.sp,
                        fontWeight = FontWeight.Medium,
                        color = SunriseAmber,
                    )
                }
            }
        }

        Spacer(Modifier.height(4.dp))
        Text(
            text = stringResource(R.string.sleep_duration_hm, durH, durM),
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.primary,
        )
    }
}

private fun minutesToPoint(minutes: Int, cx: Float, cy: Float, radius: Float): Offset {
    val deg = (minutes / 1440.0) * 360.0 - 90.0
    val rad = Math.toRadians(deg)
    return Offset(cx + cos(rad).toFloat() * radius, cy + sin(rad).toFloat() * radius)
}
