package io.github.leerumax.hassclock.ui.components

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.unit.dp

/**
 * Crisp monochrome Material Design / Home Assistant MDI vector icons (24x24).
 * Zero emojis, zero APK bloat.
 */
object HaIcons {

    private fun icon(name: String, block: ImageVector.Builder.() -> Unit): ImageVector =
        ImageVector.Builder(
            name = name,
            defaultWidth = 24.dp,
            defaultHeight = 24.dp,
            viewportWidth = 24f,
            viewportHeight = 24f,
        ).apply(block).build()

    val Alarm: ImageVector by lazy {
        icon("Alarm") {
            path(fill = SolidColor(Color.Black)) {
                // mdi:alarm
                moveTo(12f, 20f); reflectiveCurveToRelative(-7f, -3.13f, -7f, -7f); reflectiveCurveToRelative(3.13f, -7f, 7f, -7f); reflectiveCurveToRelative(7f, 3.13f, 7f, 7f); reflectiveCurveToRelative(-3.13f, 7f, -7f, 7f); close()
                moveTo(12f, 4f); curveToRelative(-4.97f, 0f, -9f, 4.03f, -9f, 9f); reflectiveCurveToRelative(4.03f, 9f, 9f, 9f); reflectiveCurveToRelative(9f, -4.03f, 9f, -9f); reflectiveCurveToRelative(-4.03f, -9f, -9f, -9f); close()
                moveTo(12.5f, 8f); horizontalLineTo(11f); verticalLineToRelative(6f); lineToRelative(4.75f, 2.85f); lineToRelative(0.75f, -1.23f); lineToRelative(-4f, -2.37f); verticalLineTo(8f); close()
                moveTo(7.88f, 3.39f); lineTo(6.6f, 1.86f); lineTo(2f, 5.71f); lineTo(3.29f, 7.24f); lineTo(7.88f, 3.39f); close()
                moveTo(22f, 5.72f); lineToRelative(-4.6f, -3.86f); lineToRelative(-1.29f, 1.53f); lineToRelative(4.6f, 3.86f); lineTo(22f, 5.72f); close()
            }
        }
    }

    val WorldClock: ImageVector by lazy {
        icon("WorldClock") {
            path(fill = SolidColor(Color.Black)) {
                // mdi:earth / globe
                moveTo(12f, 2f); curveTo(6.48f, 2f, 2f, 6.48f, 2f, 12f); reflectiveCurveToRelative(4.48f, 10f, 10f, 10f); reflectiveCurveToRelative(10f, -4.48f, 10f, -10f); reflectiveCurveTo(17.52f, 2f, 12f, 2f); close()
                moveTo(11f, 19.93f); curveToRelative(-3.95f, -0.49f, -7f, -3.85f, -7f, -7.93f); curveToRelative(0f, -0.62f, 0.08f, -1.21f, 0.21f, -1.79f); lineTo(9f, 15f); verticalLineToRelative(1f); curveToRelative(0f, 1.1f, 0.9f, 2f, 2f, 2f); verticalLineToRelative(1.93f); close()
                moveTo(17.9f, 17.39f); curveToRelative(-0.26f, -0.81f, -1f, -1.39f, -1.9f, -1.39f); horizontalLineToRelative(-1f); verticalLineToRelative(-3f); curveToRelative(0f, -0.55f, -0.45f, -1f, -1f, -1f); horizontalLineTo(8f); verticalLineToRelative(-2f); horizontalLineToRelative(2f); curveToRelative(0.55f, 0f, 1f, -0.45f, 1f, -1f); verticalLineTo(7f); horizontalLineToRelative(2f); curveToRelative(1.1f, 0f, 2f, -0.9f, 2f, -2f); verticalLineToRelative(-0.41f); curveToRelative(2.93f, 1.19f, 5f, 4.06f, 5f, 7.41f); curveToRelative(0f, 2.08f, -0.8f, 3.97f, -2.1f, 5.39f); close()
            }
        }
    }

    val Timer: ImageVector by lazy {
        icon("Timer") {
            path(fill = SolidColor(Color.Black)) {
                // mdi:timer-sand
                moveTo(6f, 2f); verticalLineToRelative(6f); lineToRelative(4f, 4f); lineToRelative(-4f, 4f); verticalLineToRelative(6f); horizontalLineToRelative(12f); verticalLineToRelative(-6f); lineToRelative(-4f, -4f); lineToRelative(4f, -4f); verticalLineTo(2f); horizontalLineTo(6f); close()
                moveTo(16f, 16.5f); verticalLineTo(20f); horizontalLineTo(8f); verticalLineToRelative(-3.5f); lineToRelative(4f, -4f); lineToRelative(4f, 4f); close()
                moveTo(12f, 11.5f); lineToRelative(-4f, -4f); verticalLineTo(4f); horizontalLineToRelative(8f); verticalLineToRelative(3.5f); lineToRelative(-4f, 4f); close()
            }
        }
    }

    val Stopwatch: ImageVector by lazy {
        icon("Stopwatch") {
            path(fill = SolidColor(Color.Black)) {
                // mdi:timer-outline
                moveTo(15f, 1f); horizontalLineTo(9f); verticalLineToRelative(2f); horizontalLineToRelative(6f); verticalLineTo(1f); close()
                moveTo(11f, 14f); horizontalLineToRelative(2f); verticalLineTo(8f); horizontalLineToRelative(-2f); verticalLineToRelative(6f); close()
                moveTo(19.03f, 7.39f); lineToRelative(1.42f, -1.42f); curveToRelative(-0.43f, -0.51f, -0.9f, -0.99f, -1.41f, -1.41f); lineToRelative(-1.42f, 1.42f); curveTo(16.07f, 4.74f, 14.12f, 4f, 12f, 4f); curveToRelative(-4.97f, 0f, -9f, 4.03f, -9f, 9f); reflectiveCurveToRelative(4.02f, 9f, 9f, 9f); reflectiveCurveToRelative(9f, -4.03f, 9f, -9f); curveToRelative(0f, -2.12f, -0.74f, -4.07f, -1.97f, -5.61f); close()
                moveTo(12f, 20f); curveToRelative(-3.87f, 0f, -7f, -3.13f, -7f, -7f); reflectiveCurveToRelative(3.13f, -7f, 7f, -7f); reflectiveCurveToRelative(7f, 3.13f, 7f, 7f); reflectiveCurveToRelative(-3.13f, 7f, -7f, 7f); close()
            }
        }
    }

    val Bedtime: ImageVector by lazy {
        icon("Bedtime") {
            path(fill = SolidColor(Color.Black)) {
                // mdi:weather-night / moon
                moveTo(12.34f, 2.02f); curveTo(6.59f, 1.82f, 2f, 6.42f, 2f, 12f); curveToRelative(0f, 5.52f, 4.48f, 10f, 10f, 10f); curveToRelative(3.71f, 0f, 6.93f, -2.02f, 8.66f, -5.02f); curveToRelative(-7.51f, -0.25f, -12.09f, -8.43f, -8.32f, -14.96f); close()
            }
        }
    }

    val HomeAssistant: ImageVector by lazy {
        icon("HomeAssistant") {
            path(fill = SolidColor(Color.Black)) {
                // mdi:home-assistant style clean house
                moveTo(12f, 3f); lineTo(2f, 12f); horizontalLineToRelative(3f); verticalLineToRelative(8f); horizontalLineToRelative(5f); verticalLineToRelative(-6f); horizontalLineToRelative(4f); verticalLineToRelative(6f); horizontalLineToRelative(5f); verticalLineToRelative(-8f); horizontalLineToRelative(3f); lineTo(12f, 3f); close()
            }
        }
    }

    val Lightbulb: ImageVector by lazy {
        icon("Lightbulb") {
            path(fill = SolidColor(Color.Black)) {
                // mdi:lightbulb-outline
                moveTo(9f, 21f); curveToRelative(0f, 0.55f, 0.45f, 1f, 1f, 1f); horizontalLineToRelative(4f); curveToRelative(0.55f, 0f, 1f, -0.45f, 1f, -1f); verticalLineToRelative(-1f); horizontalLineTo(9f); verticalLineToRelative(1f); close()
                moveTo(12f, 2f); curveTo(8.14f, 2f, 5f, 5.14f, 5f, 9f); curveToRelative(0f, 2.38f, 1.19f, 4.47f, 3f, 5.74f); verticalLineTo(17f); curveToRelative(0f, 0.55f, 0.45f, 1f, 1f, 1f); horizontalLineToRelative(6f); curveToRelative(0.55f, 0f, 1f, -0.45f, 1f, -1f); verticalLineToRelative(-2.26f); curveToRelative(1.81f, -1.27f, 3f, -3.36f, 3f, -5.74f); curveToRelative(0f, -3.86f, -3.14f, -7f, -7f, -7f); close()
                moveTo(14.85f, 13.1f); lineTo(14f, 13.7f); verticalLineTo(16f); horizontalLineToRelative(-4f); verticalLineToRelative(-2.3f); lineToRelative(-0.85f, -0.6f); curveTo(7.8f, 12.16f, 7f, 10.63f, 7f, 9f); curveToRelative(0f, -2.76f, 2.24f, -5f, 5f, -5f); reflectiveCurveToRelative(5f, 2.24f, 5f, 5f); curveToRelative(0f, 1.63f, -0.8f, 3.16f, -2.15f, 4.1f); close()
            }
        }
    }

    val Speaker: ImageVector by lazy {
        icon("Speaker") {
            path(fill = SolidColor(Color.Black)) {
                // mdi:speaker
                moveTo(17f, 2f); horizontalLineTo(7f); curveToRelative(-1.1f, 0f, -2f, 0.9f, -2f, 2f); verticalLineToRelative(16f); curveToRelative(0f, 1.1f, 0.9f, 2f, 2f, 2f); horizontalLineToRelative(10f); curveToRelative(1.1f, 0f, 2f, -0.9f, 2f, -2f); verticalLineTo(4f); curveToRelative(0f, -1.1f, -0.9f, -2f, -2f, -2f); close()
                moveTo(12f, 4f); curveToRelative(1.1f, 0f, 2f, 0.9f, 2f, 2f); reflectiveCurveToRelative(-0.9f, 2f, -2f, 2f); reflectiveCurveToRelative(-2f, -0.9f, -2f, -2f); reflectiveCurveToRelative(0.9f, -2f, 2f, -2f); close()
                moveTo(12f, 20f); curveToRelative(-2.76f, 0f, -5f, -2.24f, -5f, -5f); reflectiveCurveToRelative(2.24f, -5f, 5f, -5f); reflectiveCurveToRelative(5f, 2.24f, 5f, 5f); reflectiveCurveToRelative(-2.24f, 5f, -5f, 5f); close()
                moveTo(12f, 12f); curveToRelative(-1.66f, 0f, -3f, 1.34f, -3f, 3f); reflectiveCurveToRelative(1.34f, 3f, 3f, 3f); reflectiveCurveToRelative(3f, -1.34f, 3f, -3f); reflectiveCurveToRelative(-1.34f, -3f, -3f, -3f); close()
            }
        }
    }

    val SpeakerGroup: ImageVector by lazy {
        icon("SpeakerGroup") {
            path(fill = SolidColor(Color.Black)) {
                // mdi:speaker-multiple
                moveTo(18.2f, 1f); horizontalLineTo(9.8f); curveTo(8.81f, 1f, 8f, 1.81f, 8f, 2.8f); verticalLineToRelative(14.4f); curveToRelative(0f, 0.99f, 0.81f, 1.79f, 1.8f, 1.79f); lineToRelative(8.4f, 0.01f); curveToRelative(0.99f, 0f, 1.8f, -0.81f, 1.8f, -1.8f); verticalLineTo(2.8f); curveToRelative(0f, -0.99f, -0.81f, -1.8f, -1.8f, -1.8f); close()
                moveTo(14f, 3f); curveToRelative(1.1f, 0f, 2f, 0.89f, 2f, 2f); reflectiveCurveToRelative(-0.9f, 2f, -2f, 2f); reflectiveCurveToRelative(-2f, -0.89f, -2f, -2f); reflectiveCurveToRelative(0.9f, -2f, 2f, -2f); close()
                moveTo(14f, 16.5f); curveToRelative(-2.21f, 0f, -4f, -1.79f, -4f, -4f); reflectiveCurveToRelative(1.79f, -4f, 4f, -4f); reflectiveCurveToRelative(4f, 1.79f, 4f, 4f); reflectiveCurveToRelative(-1.79f, 4f, -4f, 4f); close()
                moveTo(6f, 5f); horizontalLineTo(4f); verticalLineToRelative(16f); curveToRelative(0f, 1.1f, 0.89f, 2f, 2f, 2f); horizontalLineToRelative(10f); verticalLineToRelative(-2f); horizontalLineTo(6f); verticalLineTo(5f); close()
            }
        }
    }

    val Phone: ImageVector by lazy {
        icon("Phone") {
            path(fill = SolidColor(Color.Black)) {
                // mdi:cellphone
                moveTo(17f, 1.01f); lineTo(7f, 1f); curveTo(5.9f, 1f, 5f, 1.9f, 5f, 3f); verticalLineToRelative(18f); curveToRelative(0f, 1.1f, 0.9f, 2f, 2f, 2f); horizontalLineToRelative(10f); curveToRelative(1.1f, 0f, 2f, -0.9f, 2f, -2f); verticalLineTo(3f); curveToRelative(0f, -1.1f, -0.9f, -1.99f, -2f, -1.99f); close()
                moveTo(17f, 19f); horizontalLineTo(7f); verticalLineTo(5f); horizontalLineToRelative(10f); verticalLineToRelative(14f); close()
            }
        }
    }

    val MusicNote: ImageVector by lazy {
        icon("MusicNote") {
            path(fill = SolidColor(Color.Black)) {
                // mdi:music-note
                moveTo(12f, 3f); verticalLineToRelative(10.55f); curveToRelative(-0.59f, -0.34f, -1.27f, -0.55f, -2f, -0.55f); curveToRelative(-2.21f, 0f, -4f, 1.79f, -4f, 4f); reflectiveCurveToRelative(1.79f, 4f, 4f, 4f); reflectiveCurveToRelative(4f, -1.79f, 4f, -4f); verticalLineTo(7f); horizontalLineToRelative(4f); verticalLineTo(3f); horizontalLineToRelative(-6f); close()
            }
        }
    }

    val Radio: ImageVector by lazy {
        icon("Radio") {
            path(fill = SolidColor(Color.Black)) {
                // mdi:radio
                moveTo(3.24f, 6.15f); curveTo(2.51f, 6.43f, 2f, 7.17f, 2f, 8f); verticalLineToRelative(12f); curveToRelative(0f, 1.1f, 0.89f, 2f, 2f, 2f); horizontalLineToRelative(16f); curveToRelative(1.11f, 0f, 2f, -0.9f, 2f, -2f); verticalLineTo(8f); curveToRelative(0f, -1.11f, -0.89f, -2f, -2f, -2f); horizontalLineTo(8.3f); lineToRelative(8.26f, -3.34f); lineTo(15.88f, 1f); lineTo(3.24f, 6.15f); close()
                moveTo(7f, 20f); curveToRelative(-1.66f, 0f, -3f, -1.34f, -3f, -3f); reflectiveCurveToRelative(1.34f, -3f, 3f, -3f); reflectiveCurveToRelative(3f, 1.34f, 3f, 3f); reflectiveCurveToRelative(-1.34f, 3f, -3f, 3f); close()
                moveTo(20f, 12f); horizontalLineToRelative(-2f); verticalLineToRelative(-2f); horizontalLineToRelative(-2f); verticalLineToRelative(2f); horizontalLineTo(4f); verticalLineTo(8f); horizontalLineToRelative(16f); verticalLineToRelative(4f); close()
            }
        }
    }

    val Album: ImageVector by lazy {
        icon("Album") {
            path(fill = SolidColor(Color.Black)) {
                // mdi:album
                moveTo(12f, 2f); curveTo(6.48f, 2f, 2f, 6.48f, 2f, 12f); reflectiveCurveToRelative(4.48f, 10f, 10f, 10f); reflectiveCurveToRelative(10f, -4.48f, 10f, -10f); reflectiveCurveTo(17.52f, 2f, 12f, 2f); close()
                moveTo(12f, 16.5f); curveToRelative(-2.49f, 0f, -4.5f, -2.01f, -4.5f, -4.5f); reflectiveCurveTo(9.51f, 7.5f, 12f, 7.5f); reflectiveCurveToRelative(4.5f, 2.01f, 4.5f, 4.5f); reflectiveCurveToRelative(-2.01f, 4.5f, -4.5f, 4.5f); close()
                moveTo(12f, 11f); curveToRelative(-0.55f, 0f, -1f, 0.45f, -1f, 1f); reflectiveCurveToRelative(0.45f, 1f, 1f, 1f); reflectiveCurveToRelative(1f, -0.45f, 1f, -1f); reflectiveCurveToRelative(-0.45f, -1f, -1f, -1f); close()
            }
        }
    }

    val Podcast: ImageVector by lazy {
        icon("Podcast") {
            path(fill = SolidColor(Color.Black)) {
                // mdi:microphone
                moveTo(12f, 14f); curveToRelative(1.66f, 0f, 3f, -1.34f, 3f, -3f); verticalLineTo(5f); curveToRelative(0f, -1.66f, -1.34f, -3f, -3f, -3f); reflectiveCurveTo(9f, 3.34f, 9f, 5f); verticalLineToRelative(6f); curveToRelative(0f, 1.66f, 1.34f, 3f, 3f, 3f); close()
                moveTo(17f, 11f); curveToRelative(0f, 2.76f, -2.24f, 5f, -5f, 5f); reflectiveCurveToRelative(-5f, -2.24f, -5f, -5f); horizontalLineTo(5f); curveToRelative(0f, 3.53f, 2.61f, 6.43f, 6f, 6.92f); verticalLineTo(21f); horizontalLineToRelative(2f); verticalLineToRelative(-3.08f); curveToRelative(3.39f, -0.49f, 6f, -3.39f, 6f, -6.92f); horizontalLineToRelative(-2f); close()
            }
        }
    }

    val Voice: ImageVector by lazy {
        icon("Voice") {
            path(fill = SolidColor(Color.Black)) {
                // mdi:bullhorn-outline / voice announce
                moveTo(3f, 9f); verticalLineToRelative(6f); horizontalLineToRelative(4f); lineToRelative(5f, 5f); verticalLineTo(4f); lineTo(7f, 9f); horizontalLineTo(3f); close()
                moveTo(16.5f, 12f); curveToRelative(0f, -1.77f, -1.02f, -3.29f, -2.5f, -4.03f); verticalLineToRelative(8.05f); curveToRelative(1.48f, -0.73f, 2.5f, -2.25f, 2.5f, -4.02f); close()
                moveTo(14f, 3.23f); verticalLineToRelative(2.06f); curveToRelative(2.89f, 0.86f, 5f, 3.54f, 5f, 6.71f); reflectiveCurveToRelative(-2.11f, 5.85f, -5f, 6.71f); verticalLineToRelative(2.06f); curveToRelative(4.01f, -0.91f, 7f, -4.49f, 7f, -8.77f); reflectiveCurveToRelative(-2.99f, -7.86f, -7f, -8.77f); close()
            }
        }
    }

    val Automation: ImageVector by lazy {
        icon("Automation") {
            path(fill = SolidColor(Color.Black)) {
                // mdi:flash / bolt (HA automation / routine)
                moveTo(7f, 2f); verticalLineToRelative(11f); horizontalLineToRelative(3f); verticalLineToRelative(9f); lineToRelative(7f, -12f); horizontalLineToRelative(-4f); lineToRelative(4f, -8f); close()
            }
        }
    }

    val Snooze: ImageVector by lazy {
        icon("Snooze") {
            path(fill = SolidColor(Color.Black)) {
                // mdi:sleep / Zzz
                moveTo(9f, 9f); horizontalLineToRelative(6f); verticalLineToRelative(2f); lineToRelative(-3.63f, 4f); horizontalLineTo(15f); verticalLineToRelative(2f); horizontalLineTo(9f); verticalLineToRelative(-2f); lineToRelative(3.63f, -4f); horizontalLineTo(9f); verticalLineTo(9f); close()
                moveTo(12f, 2f); curveTo(6.48f, 2f, 2f, 6.48f, 2f, 12f); reflectiveCurveToRelative(4.48f, 10f, 10f, 10f); reflectiveCurveToRelative(10f, -4.48f, 10f, -10f); reflectiveCurveTo(17.52f, 2f, 12f, 2f); close()
                moveTo(12f, 20f); curveToRelative(-4.41f, 0f, -8f, -3.59f, -8f, -8f); reflectiveCurveToRelative(3.59f, -8f, 8f, -8f); reflectiveCurveToRelative(8f, 3.59f, 8f, 8f); reflectiveCurveToRelative(-3.59f, 8f, -8f, 8f); close()
            }
        }
    }

    val Shield: ImageVector by lazy {
        icon("Shield") {
            path(fill = SolidColor(Color.Black)) {
                // mdi:shield-check
                moveTo(12f, 1f); lineTo(3f, 5f); verticalLineToRelative(6f); curveToRelative(0f, 5.55f, 3.84f, 10.74f, 9f, 12f); curveToRelative(5.16f, -1.26f, 9f, -6.45f, 9f, -12f); verticalLineTo(5f); lineToRelative(-9f, -4f); close()
                moveTo(10f, 17f); lineToRelative(-4f, -4f); lineToRelative(1.41f, -1.41f); lineTo(10f, 14.17f); lineToRelative(6.59f, -6.59f); lineTo(18f, 9f); lineToRelative(-8f, 8f); close()
            }
        }
    }

    val Copy: ImageVector by lazy {
        icon("Copy") {
            path(fill = SolidColor(Color.Black)) {
                // mdi:content-copy
                moveTo(16f, 1f); horizontalLineTo(4f); curveToRelative(-1.1f, 0f, -2f, 0.9f, -2f, 2f); verticalLineToRelative(14f); horizontalLineToRelative(2f); verticalLineTo(3f); horizontalLineToRelative(12f); verticalLineTo(1f); close()
                moveTo(19f, 5f); horizontalLineTo(8f); curveToRelative(-1.1f, 0f, -2f, 0.9f, -2f, 2f); verticalLineToRelative(14f); curveToRelative(0f, 1.1f, 0.9f, 2f, 2f, 2f); horizontalLineToRelative(11f); curveToRelative(1.1f, 0f, 2f, -0.9f, 2f, -2f); verticalLineTo(7f); curveToRelative(0f, -1.1f, -0.9f, -2f, -2f, -2f); close()
                moveTo(19f, 21f); horizontalLineTo(8f); verticalLineTo(7f); horizontalLineToRelative(11f); verticalLineToRelative(14f); close()
            }
        }
    }

    val CheckCircle: ImageVector by lazy {
        icon("CheckCircle") {
            path(fill = SolidColor(Color.Black)) {
                moveTo(12f, 2f); curveTo(6.48f, 2f, 2f, 6.48f, 2f, 12f); reflectiveCurveToRelative(4.48f, 10f, 10f, 10f); reflectiveCurveToRelative(10f, -4.48f, 10f, -10f); reflectiveCurveTo(17.52f, 2f, 12f, 2f); close()
                moveTo(10f, 17f); lineToRelative(-5f, -5f); lineToRelative(1.41f, -1.41f); lineTo(10f, 14.17f); lineToRelative(7.59f, -7.59f); lineTo(19f, 8f); lineToRelative(-9f, 9f); close()
            }
        }
    }

    val CircleOutline: ImageVector by lazy {
        icon("CircleOutline") {
            path(fill = SolidColor(Color.Black)) {
                moveTo(12f, 2f); curveTo(6.48f, 2f, 2f, 6.48f, 2f, 12f); reflectiveCurveToRelative(4.48f, 10f, 10f, 10f); reflectiveCurveToRelative(10f, -4.48f, 10f, -10f); reflectiveCurveTo(17.52f, 2f, 12f, 2f); close()
                moveTo(12f, 20f); curveToRelative(-4.42f, 0f, -8f, -3.58f, -8f, -8f); reflectiveCurveToRelative(3.58f, -8f, 8f, -8f); reflectiveCurveToRelative(8f, 3.58f, 8f, 8f); reflectiveCurveToRelative(-3.58f, 8f, -8f, 8f); close()
            }
        }
    }

    val Pause: ImageVector by lazy {
        icon("Pause") {
            path(fill = SolidColor(Color.Black)) {
                moveTo(6f, 19f); horizontalLineToRelative(4f); verticalLineTo(5f); horizontalLineTo(6f); verticalLineToRelative(14f); close()
                moveTo(14f, 5f); verticalLineToRelative(14f); horizontalLineToRelative(4f); verticalLineTo(5f); horizontalLineToRelative(-4f); close()
            }
        }
    }

    val Stop: ImageVector by lazy {
        icon("Stop") {
            path(fill = SolidColor(Color.Black)) {
                moveTo(6f, 6f); horizontalLineToRelative(12f); verticalLineToRelative(12f); horizontalLineTo(6f); close()
            }
        }
    }

    val ChevronRight: ImageVector by lazy {
        icon("ChevronRight") {
            path(fill = SolidColor(Color.Black)) {
                moveTo(10f, 6f); lineTo(8.59f, 7.41f); lineTo(13.17f, 12f); lineToRelative(-4.58f, 4.59f); lineTo(10f, 18f); lineToRelative(6f, -6f); close()
            }
        }
    }

    val Tune: ImageVector by lazy {
        icon("Tune") {
            path(fill = SolidColor(Color.Black)) {
                moveTo(3f, 17f); verticalLineToRelative(2f); horizontalLineToRelative(6f); verticalLineToRelative(-2f); horizontalLineTo(3f); close()
                moveTo(3f, 5f); verticalLineToRelative(2f); horizontalLineToRelative(10f); verticalLineTo(5f); horizontalLineTo(3f); close()
                moveTo(13f, 21f); verticalLineToRelative(-2f); horizontalLineToRelative(8f); verticalLineToRelative(-2f); horizontalLineToRelative(-8f); verticalLineToRelative(-2f); horizontalLineToRelative(-2f); verticalLineToRelative(6f); horizontalLineToRelative(2f); close()
                moveTo(7f, 9f); verticalLineToRelative(2f); horizontalLineTo(3f); verticalLineToRelative(2f); horizontalLineToRelative(4f); verticalLineToRelative(2f); horizontalLineToRelative(2f); verticalLineTo(9f); horizontalLineTo(7f); close()
                moveTo(21f, 13f); verticalLineToRelative(-2f); horizontalLineTo(11f); verticalLineToRelative(2f); horizontalLineToRelative(10f); close()
                moveTo(15f, 9f); horizontalLineToRelative(2f); verticalLineTo(7f); horizontalLineToRelative(4f); verticalLineTo(5f); horizontalLineToRelative(-4f); verticalLineTo(3f); horizontalLineToRelative(-2f); verticalLineToRelative(6f); close()
            }
        }
    }

    val Person: ImageVector by lazy {
        icon("Person") {
            path(fill = SolidColor(Color.Black)) {
                moveTo(12f, 12f); curveToRelative(2.21f, 0f, 4f, -1.79f, 4f, -4f); reflectiveCurveToRelative(-1.79f, -4f, -4f, -4f); reflectiveCurveToRelative(-4f, 1.79f, -4f, 4f); reflectiveCurveToRelative(1.79f, 4f, 4f, 4f); close()
                moveTo(12f, 14f); curveToRelative(-2.67f, 0f, -8f, 1.34f, -8f, 4f); verticalLineToRelative(2f); horizontalLineToRelative(16f); verticalLineToRelative(-2f); curveToRelative(0f, -2.66f, -5.33f, -4f, -8f, -4f); close()
            }
        }
    }

    val Play: ImageVector by lazy {
        icon("Play") {
            path(fill = SolidColor(Color.Black)) {
                moveTo(8f, 5f); verticalLineToRelative(14f); lineToRelative(11f, -7f); close()
            }
        }
    }

    val SkipNext: ImageVector by lazy {
        icon("SkipNext") {
            path(fill = SolidColor(Color.Black)) {
                moveTo(6f, 18f); lineToRelative(8.5f, -6f); lineTo(6f, 6f); verticalLineToRelative(12f); close()
                moveTo(16f, 6f); verticalLineToRelative(12f); horizontalLineToRelative(2f); verticalLineTo(6f); horizontalLineToRelative(-2f); close()
            }
        }
    }

    val Nfc: ImageVector by lazy {
        icon("Nfc") {
            path(fill = SolidColor(Color.Black)) {
                moveTo(20f, 2f); horizontalLineTo(4f); curveToRelative(-1.1f, 0f, -2f, 0.9f, -2f, 2f); verticalLineToRelative(16f); curveToRelative(0f, 1.1f, 0.9f, 2f, 2f, 2f); horizontalLineToRelative(16f); curveToRelative(1.1f, 0f, 2f, -0.9f, 2f, -2f); verticalLineTo(4f); curveToRelative(0f, -1.1f, -0.9f, -2f, -2f, -2f); close()
                moveTo(20f, 20f); horizontalLineTo(4f); verticalLineTo(4f); horizontalLineToRelative(16f); verticalLineToRelative(16f); close()
                moveTo(18f, 6f); horizontalLineToRelative(-5f); curveToRelative(-1.1f, 0f, -2f, 0.9f, -2f, 2f); verticalLineToRelative(2.28f); curveToRelative(-0.6f, 0.35f, -1f, 0.98f, -1f, 1.72f); curveToRelative(0f, 1.1f, 0.9f, 2f, 2f, 2f); reflectiveCurveToRelative(2f, -0.9f, 2f, -2f); curveToRelative(0f, -0.74f, -0.4f, -1.38f, -1f, -1.72f); verticalLineTo(8f); horizontalLineToRelative(3f); verticalLineToRelative(8f); horizontalLineTo(8f); verticalLineTo(8f); horizontalLineToRelative(2f); verticalLineTo(6f); horizontalLineTo(6f); verticalLineToRelative(12f); horizontalLineToRelative(12f); verticalLineTo(6f); close()
            }
        }
    }

    val ButtonTap: ImageVector by lazy {
        icon("ButtonTap") {
            path(fill = SolidColor(Color.Black)) {
                moveTo(12f, 2f); curveTo(6.48f, 2f, 2f, 6.48f, 2f, 12f); reflectiveCurveToRelative(4.48f, 10f, 10f, 10f); reflectiveCurveToRelative(10f, -4.48f, 10f, -10f); reflectiveCurveTo(17.52f, 2f, 12f, 2f); close()
                moveTo(12f, 20f); curveToRelative(-4.42f, 0f, -8f, -3.58f, -8f, -8f); reflectiveCurveToRelative(3.58f, -8f, 8f, -8f); reflectiveCurveToRelative(8f, 3.58f, 8f, 8f); reflectiveCurveToRelative(-3.58f, 8f, -8f, 8f); close()
                moveTo(12f, 7f); curveToRelative(-2.76f, 0f, -5f, 2.24f, -5f, 5f); reflectiveCurveToRelative(2.24f, 5f, 5f, 5f); reflectiveCurveToRelative(5f, -2.24f, 5f, -5f); reflectiveCurveToRelative(-2.24f, -5f, -5f, -5f); close()
            }
        }
    }

    val Backup: ImageVector by lazy {
        icon("Backup") {
            path(fill = SolidColor(Color.Black)) {
                moveTo(19f, 9f); horizontalLineToRelative(-4f); verticalLineTo(3f); horizontalLineTo(9f); verticalLineToRelative(6f); horizontalLineTo(5f); lineToRelative(7f, 7f); lineToRelative(7f, -7f); close()
                moveTo(5f, 18f); verticalLineToRelative(2f); horizontalLineToRelative(14f); verticalLineToRelative(-2f); horizontalLineTo(5f); close()
            }
        }
    }

    /** mdi:view-headline — switch to the compact (one line per alarm) list. */
    val ViewCompact: ImageVector by lazy {
        icon("ViewCompact") {
            addPath(
                pathData = addPathNodes("M4,5V7H21V5M4,11H21V9H4M4,19H21V17H4M4,15H21V13H4V15Z"),
                fill = SolidColor(Color.Black),
            )
        }
    }

    /** Material view_agenda — switch back to the full alarm cards. */
    val ViewCards: ImageVector by lazy {
        icon("ViewCards") {
            addPath(
                pathData = addPathNodes(
                    "M19,13H5c-1.1,0 -2,0.9 -2,2v4c0,1.1 0.9,2 2,2h14c1.1,0 2,-0.9 2,-2v-4c0,-1.1 -0.9,-2 -2,-2z" +
                        "M19,3H5C3.9,3 3,3.9 3,5v4c0,1.1 0.9,2 2,2h14c1.1,0 2,-0.9 2,-2V5c0,-1.1 -0.9,-2 -2,-2z"
                ),
                fill = SolidColor(Color.Black),
            )
        }
    }
}
