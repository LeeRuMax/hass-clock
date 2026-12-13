package io.github.leerumax.hassclock.ui.screens

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.leerumax.hassclock.R
import io.github.leerumax.hassclock.media.NowPlayingInfo
import io.github.leerumax.hassclock.ui.components.HaIcons
import io.github.leerumax.hassclock.ui.theme.HaBlue
import io.github.leerumax.hassclock.ui.theme.HaError
import io.github.leerumax.hassclock.ui.theme.SunriseAmber

/** What the player card shows: live metadata, or the alarm's planned sound until it arrives. */
data class PlayerUi(
    val info: NowPlayingInfo,
    val fallbackTitle: String,
    val speakerLabel: String,
)

/** Alarm label, current time, date and the HA button hint. */
@Composable
fun ClockHeader(
    label: String,
    timeText: String,
    dateText: String,
    landscape: Boolean,
    haButtonActive: Boolean,
    haButtonLabel: String,
) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(
            text = label,
            style = MaterialTheme.typography.titleMedium,
            color = Color.White.copy(alpha = 0.85f),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            text = timeText,
            fontSize = if (landscape) 64.sp else 80.sp,
            fontWeight = FontWeight.Light,
            color = Color.White,
            maxLines = 1,
        )
        Text(
            text = dateText,
            style = MaterialTheme.typography.titleMedium,
            color = Color.White.copy(alpha = 0.72f),
        )
        if (haButtonActive) {
            Spacer(Modifier.height(8.dp))
            Surface(color = Color.White.copy(alpha = 0.08f), shape = RoundedCornerShape(8.dp)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
                ) {
                    Icon(HaIcons.HomeAssistant, contentDescription = null, tint = HaBlue, modifier = Modifier.size(14.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = haButtonLabel.ifBlank { stringResource(R.string.alarm_ringing_ha_button_active) },
                        style = MaterialTheme.typography.labelMedium,
                        color = Color.White.copy(alpha = 0.8f),
                    )
                }
            }
        }
    }
}

/**
 * Media-player style card: cover (or placeholder), title, artist, album / station and the speaker.
 * [horizontal] = cover on the left of the text (landscape), otherwise cover above the text.
 */
@Composable
fun PlayerCard(player: PlayerUi, artSize: Dp, horizontal: Boolean) {
    val info = player.info
    val title = info.title.ifBlank { player.fallbackTitle }
    val showArt = artSize >= 56.dp

    val texts: @Composable (TextAlign, Alignment.Horizontal) -> Unit = { align, hAlign ->
        Column(horizontalAlignment = hAlign) {
            if (title.isNotBlank()) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.headlineMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = Color.White,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    textAlign = align,
                )
            }
            if (info.artist.isNotBlank()) {
                Text(
                    text = info.artist,
                    style = MaterialTheme.typography.titleLarge,
                    color = Color.White.copy(alpha = 0.85f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    textAlign = align,
                )
            }
            if (info.album.isNotBlank()) {
                Text(
                    text = info.album,
                    style = MaterialTheme.typography.titleMedium,
                    color = Color.White.copy(alpha = 0.6f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    textAlign = align,
                )
            }
            if (player.speakerLabel.isNotBlank()) {
                Spacer(Modifier.height(8.dp))
                Surface(color = HaBlue.copy(alpha = 0.18f), shape = RoundedCornerShape(10.dp)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 5.dp),
                    ) {
                        Icon(HaIcons.Speaker, contentDescription = null, tint = HaBlue, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = player.speakerLabel,
                            style = MaterialTheme.typography.labelLarge,
                            color = Color.White,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
    }

    if (horizontal) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            if (showArt) {
                Artwork(info, artSize)
                Spacer(Modifier.width(16.dp))
            }
            Box(Modifier.weight(1f)) { texts(TextAlign.Start, Alignment.Start) }
        }
    } else {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            if (showArt) {
                Artwork(info, artSize)
                Spacer(Modifier.height(16.dp))
            }
            texts(TextAlign.Center, Alignment.CenterHorizontally)
        }
    }
}

@Composable
private fun Artwork(info: NowPlayingInfo, size: Dp) {
    val shape = RoundedCornerShape(16.dp)
    val bmp = info.artwork
    val image = remember(bmp) { bmp?.asImageBitmap() }
    if (image != null && info.kind == NowPlayingInfo.Kind.RADIO) {
        // Station logos are often wide and transparent: show them whole (Fit), centered on the
        // gradient tile, instead of cropping them like an album cover.
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(size)
                .clip(shape)
                .background(Brush.linearGradient(listOf(HaBlue.copy(alpha = 0.30f), Color(0xFF1C2733)))),
        ) {
            Image(
                bitmap = image,
                contentDescription = null,
                contentScale = ContentScale.Fit,
                modifier = Modifier.fillMaxSize().padding(size * 0.1f),
            )
        }
    } else if (image != null) {
        Image(
            bitmap = image,
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = Modifier.size(size).clip(shape),
        )
    } else {
        // Placeholder: gradient tile with an icon matching the source.
        val icon: ImageVector = when (info.kind) {
            NowPlayingInfo.Kind.RADIO -> HaIcons.Radio
            NowPlayingInfo.Kind.RINGTONE -> HaIcons.Alarm
            NowPlayingInfo.Kind.HA_SPEAKER -> HaIcons.Speaker
            NowPlayingInfo.Kind.SPOTIFY, NowPlayingInfo.Kind.NONE -> HaIcons.MusicNote
        }
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(size)
                .clip(shape)
                .background(Brush.linearGradient(listOf(HaBlue.copy(alpha = 0.45f), Color(0xFF1C2733)))),
        ) {
            Icon(icon, contentDescription = null, tint = Color.White.copy(alpha = 0.85f), modifier = Modifier.size(size * 0.38f))
        }
    }
}

/**
 * Landscape top row: current time and date side by side (no alarm label), HA button hint under the date.
 * [timeSize] is computed from the row height by the caller.
 */
@Composable
fun ClockInline(
    timeText: String,
    dateText: String,
    timeSize: TextUnit,
    haButtonActive: Boolean,
    haButtonLabel: String,
) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(
            text = timeText,
            fontSize = timeSize,
            fontWeight = FontWeight.Light,
            color = Color.White,
            maxLines = 1,
            softWrap = false,
        )
        Spacer(Modifier.width(14.dp))
        Column {
            Text(
                text = dateText,
                style = MaterialTheme.typography.titleMedium,
                color = Color.White.copy(alpha = 0.78f),
                maxLines = 1,
                softWrap = false,
            )
            if (haButtonActive) {
                Spacer(Modifier.height(4.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(HaIcons.HomeAssistant, contentDescription = null, tint = HaBlue, modifier = Modifier.size(13.dp))
                    Spacer(Modifier.width(5.dp))
                    Text(
                        text = haButtonLabel.ifBlank { stringResource(R.string.alarm_ringing_ha_button_active) },
                        style = MaterialTheme.typography.labelSmall,
                        color = Color.White.copy(alpha = 0.7f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

/**
 * NFC requirement + emergency hold, or Dismiss; then Snooze. Same behaviour as before.
 * [horizontal] = everything on one line (landscape top row), each control [buttonHeight] high.
 */
@Composable
fun RingingControls(
    requiredNfc: Boolean,
    nfcName: String,
    nfcFeedback: String,
    holdProgress: Float,
    onHoldChange: (Boolean) -> Unit,
    canSnooze: Boolean,
    snoozeMin: Int,
    onDismiss: () -> Unit,
    onSnooze: () -> Unit,
    horizontal: Boolean = false,
    buttonHeight: Dp = 64.dp,
) {
    if (horizontal) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            if (requiredNfc) {
                NfcHint(nfcName, nfcFeedback, compact = true, modifier = Modifier.weight(1f).height(buttonHeight))
                HoldToDismiss(holdProgress, onHoldChange, modifier = Modifier.weight(1f).height(buttonHeight))
            } else {
                DismissButton(onDismiss, modifier = Modifier.weight(1.2f).height(buttonHeight))
            }
            if (canSnooze) {
                SnoozeButton(snoozeMin, onSnooze, modifier = Modifier.weight(1f).height(buttonHeight))
            }
        }
        return
    }
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        if (requiredNfc) {
            NfcHint(nfcName, nfcFeedback, compact = false, modifier = Modifier.fillMaxWidth())
            // 5-second hold emergency dismiss so the user is never locked out away from home
            HoldToDismiss(holdProgress, onHoldChange, modifier = Modifier.fillMaxWidth().height(54.dp))
        } else {
            DismissButton(onDismiss, modifier = Modifier.fillMaxWidth().height(64.dp))
        }
        if (canSnooze) {
            SnoozeButton(snoozeMin, onSnooze, modifier = Modifier.fillMaxWidth().height(56.dp))
        }
    }
}

@Composable
private fun NfcHint(nfcName: String, nfcFeedback: String, compact: Boolean, modifier: Modifier) {
    Surface(color = SunriseAmber.copy(alpha = 0.16f), shape = RoundedCornerShape(14.dp), modifier = modifier) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = if (compact) 4.dp else 12.dp),
        ) {
            Text(
                text = stringResource(R.string.alarm_ringing_scan_nfc),
                style = if (compact) MaterialTheme.typography.labelLarge else MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                color = SunriseAmber,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = nfcName,
                style = MaterialTheme.typography.bodySmall,
                color = Color.White.copy(alpha = 0.85f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (nfcFeedback.isNotBlank()) {
                Text(
                    text = nfcFeedback,
                    style = MaterialTheme.typography.labelMedium,
                    color = HaError,
                    maxLines = if (compact) 1 else 3,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun HoldToDismiss(holdProgress: Float, onHoldChange: (Boolean) -> Unit, modifier: Modifier) {
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = Color.White.copy(alpha = 0.10f),
        modifier = modifier.pointerInput(Unit) {
            awaitEachGesture {
                awaitFirstDown(requireUnconsumed = false)
                onHoldChange(true)
                waitForUpOrCancellation()
                onHoldChange(false)
            }
        },
    ) {
        Box(Modifier.fillMaxSize()) {
            if (holdProgress > 0f) {
                Box(
                    Modifier
                        .fillMaxHeight()
                        .fillMaxWidth(holdProgress)
                        .background(HaBlue.copy(alpha = 0.45f))
                )
            }
            Text(
                text = stringResource(R.string.alarm_ringing_hold_emergency),
                style = MaterialTheme.typography.labelLarge,
                color = Color.White.copy(alpha = 0.85f),
                textAlign = TextAlign.Center,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.align(Alignment.Center).padding(horizontal = 8.dp),
            )
        }
    }
}

@Composable
private fun DismissButton(onDismiss: () -> Unit, modifier: Modifier) {
    Button(
        onClick = onDismiss,
        shape = RoundedCornerShape(14.dp),
        colors = ButtonDefaults.buttonColors(containerColor = HaBlue, contentColor = Color(0xFF001E2E)),
        modifier = modifier,
    ) {
        Text(
            stringResource(R.string.alarm_ringing_dismiss),
            fontSize = 18.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun SnoozeButton(snoozeMin: Int, onSnooze: () -> Unit, modifier: Modifier) {
    OutlinedButton(
        onClick = onSnooze,
        shape = RoundedCornerShape(14.dp),
        colors = ButtonDefaults.outlinedButtonColors(contentColor = Color.White),
        modifier = modifier,
    ) {
        Text(
            stringResource(R.string.alarm_ringing_snooze_min, snoozeMin),
            fontSize = 16.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
