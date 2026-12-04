package io.github.leerumax.hassclock.model

import io.github.leerumax.hassclock.data.ClockState

/**
 * Dynamically evaluated capabilities based on what the user actually connected in Home Assistant,
 * Spotify, and Voice Announcements. Unavailable features remain visible but greyed-out with a
 * clear explanation so users always discover what HassClock supports without hitting broken controls.
 */
data class AppCapabilities(
    val haConnected: Boolean,
    val hasLights: Boolean,
    val lightCount: Int,
    val roomCount: Int,
    val hasHaSpeakers: Boolean,
    val hasHaSpeakerGroups: Boolean,
    val haSpeakerCount: Int,
    val haSpeakerGroupCount: Int,
    val hasMusicAssistant: Boolean,
    val maSpeakerCount: Int,
    val maSpeakerGroupCount: Int,
    val hasHaRoutines: Boolean,
    val haRoutineCount: Int,
    val hasTtsEngines: Boolean,
    val hasAssistSatellites: Boolean,
    val hasRoomPresence: Boolean,
    val roomPresenceCount: Int,
    val spotifyConnected: Boolean,
    val hasSpotifyConnectDevices: Boolean,
    val hasAnyExternalSpeaker: Boolean,
    val hasAnyMusicService: Boolean,
    val hasVoiceTimerReady: Boolean,
    val hasAnyVoiceOptionAvailable: Boolean,
    val hasExternalUrl: Boolean,
    val hasPersons: Boolean,
    val hasButtons: Boolean,
    val hasConditions: Boolean,
    val hasDateTimeHelpers: Boolean,
) {
    companion object {
        fun from(state: ClockState): AppCapabilities {
            val cache = state.haCache
            val haOk = state.haConfig.isConfigured && state.haConfig.lastSyncEpochMs > 0L
            val lightCount = cache.allLights().size
            val groupCount = cache.speakers.count { it.isGroup }
            val speakerCount = cache.speakers.size
            val maSpeakers = cache.speakers.filter { it.isMusicAssistant }
            val maSpeakerCount = maSpeakers.size
            val maGroupCount = maSpeakers.count { it.isGroup }
            val hasMa = haOk && cache.musicAssistantEntryId.isNotBlank() && maSpeakerCount > 0
            val spOk = state.spotifyConfig.isConnected
            val spDevCount = cache.spotifyDevices.size
            val hasTts = cache.ttsEntities.isNotEmpty() && speakerCount > 0
            val hasSat = cache.assistSatellites.isNotEmpty()
            val hasPresence = cache.roomPresenceSensors.isNotEmpty()
            val hasWebhook = state.voiceConfig.webhookUrl.isNotBlank()

            return AppCapabilities(
                haConnected = haOk,
                hasLights = haOk && lightCount > 0,
                lightCount = lightCount,
                roomCount = cache.areas.size,
                hasHaSpeakers = haOk && speakerCount > 0,
                hasHaSpeakerGroups = haOk && groupCount > 0,
                haSpeakerCount = speakerCount,
                haSpeakerGroupCount = groupCount,
                hasMusicAssistant = hasMa,
                maSpeakerCount = maSpeakerCount,
                maSpeakerGroupCount = maGroupCount,
                hasHaRoutines = haOk && cache.routineTargets.isNotEmpty(),
                haRoutineCount = cache.routineTargets.size,
                hasTtsEngines = haOk && hasTts,
                hasAssistSatellites = haOk && hasSat,
                hasRoomPresence = haOk && hasPresence,
                roomPresenceCount = cache.roomPresenceSensors.size,
                spotifyConnected = spOk,
                hasSpotifyConnectDevices = spOk && spDevCount > 0,
                hasAnyExternalSpeaker = (haOk && speakerCount > 0) || spOk,
                hasAnyMusicService = hasMa || spOk,
                hasVoiceTimerReady = state.voiceConfig.isReady,
                hasAnyVoiceOptionAvailable = hasWebhook || (haOk && (hasTts || hasSat)),
                hasExternalUrl = state.haConfig.externalUrl.isNotBlank(),
                hasPersons = haOk && cache.persons.isNotEmpty(),
                hasButtons = haOk && cache.buttonEntities.isNotEmpty(),
                hasConditions = haOk && cache.conditionEntities.isNotEmpty(),
                hasDateTimeHelpers = haOk && cache.dateTimeEntities.isNotEmpty(),
            )
        }
    }
}
