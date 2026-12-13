package io.github.leerumax.hassclock.media

import android.graphics.Bitmap
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** What is currently being played for the ringing alarm, shown by AlarmRingingActivity. */
data class NowPlayingInfo(
    val kind: Kind = Kind.NONE,
    /** Track title, or station / ringtone name when nothing more precise is known. */
    val title: String = "",
    /** Artist(s). */
    val artist: String = "",
    /** Album, show or radio station name (secondary line). */
    val album: String = "",
    /** Downloaded artwork (album cover, station logo), or null for the placeholder. */
    val artwork: Bitmap? = null,
    /** True when [artwork] is a station logo (shown whole), false for an album cover (cropped). */
    val artworkIsLogo: Boolean = false,
) {
    enum class Kind { NONE, RADIO, RINGTONE, HA_SPEAKER, SPOTIFY }

    val isEmpty: Boolean get() = kind == Kind.NONE || (title.isBlank() && artist.isBlank())
}

/**
 * Process-wide "now playing" state. Written by [NowPlayingTracker] (AlarmService),
 * observed by the ringing screen. Same process, so a StateFlow is enough.
 */
object NowPlaying {
    private val _state = MutableStateFlow(NowPlayingInfo())
    val state: StateFlow<NowPlayingInfo> = _state.asStateFlow()

    fun set(info: NowPlayingInfo) {
        _state.value = info
    }

    fun clear() {
        _state.value = NowPlayingInfo()
    }
}
