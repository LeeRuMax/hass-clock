package io.github.leerumax.hassclock

import io.github.leerumax.hassclock.media.NowPlayingParsers
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NowPlayingParsersTest {

    @Test
    fun icyStreamTitleIsExtracted() {
        val meta = "StreamTitle='Daft Punk - Get Lucky';StreamUrl='';"
        assertEquals("Daft Punk - Get Lucky", NowPlayingParsers.parseIcyStreamTitle(meta))
    }

    @Test
    fun icyStreamTitleWithApostropheAndNoTrailingSemicolon() {
        assertEquals("Guns N' Roses - Don't Cry", NowPlayingParsers.parseIcyStreamTitle("StreamTitle='Guns N' Roses - Don't Cry'"))
        assertEquals("", NowPlayingParsers.parseIcyStreamTitle("StreamUrl='x';"))
    }

    @Test
    fun artistTitleSplit() {
        assertEquals("Daft Punk" to "Get Lucky", NowPlayingParsers.splitArtistTitle("Daft Punk - Get Lucky"))
        assertEquals("Stromae" to "Papaoutai", NowPlayingParsers.splitArtistTitle("Stromae – Papaoutai"))
        assertEquals("" to "Le journal de 7h", NowPlayingParsers.splitArtistTitle("Le journal de 7h"))
        assertEquals("" to "- Intro", NowPlayingParsers.splitArtistTitle("- Intro"))
    }

    @Test
    fun haMediaPlayerAttributes() {
        val state = JSONObject(
            """{"entity_id":"media_player.kitchen","state":"playing","attributes":{
              "media_title":"Get Lucky","media_artist":"Daft Punk","media_album_name":"Random Access Memories",
              "entity_picture":"/api/media_player_proxy/media_player.kitchen?token=abc&cache=1"}}"""
        )
        val t = NowPlayingParsers.parseHaMediaPlayer(state)
        assertEquals("Get Lucky", t.title)
        assertEquals("Daft Punk", t.artist)
        assertEquals("Random Access Memories", t.album)
        assertEquals(
            "http://ha.local:8123/api/media_player_proxy/media_player.kitchen?token=abc&cache=1",
            NowPlayingParsers.resolveHaPictureUrl("http://ha.local:8123/", t.artworkUrl),
        )
        assertEquals("https://cdn/x.jpg", NowPlayingParsers.resolveHaPictureUrl("http://ha.local:8123", "https://cdn/x.jpg"))
    }

    @Test
    fun haMediaPlayerPrefersLocalProxyPicture() {
        // Music Assistant: image "remotely accessible" -> entity_picture is the direct (often unreachable)
        // MA URL, entity_picture_local the HA proxy. The proxy must be tried first.
        val t = NowPlayingParsers.parseHaMediaPlayer(
            JSONObject(
                """{"attributes":{"media_title":"Get Lucky",
                  "entity_picture":"http://172.30.32.1:8095/imageproxy?path=abc&size=512",
                  "entity_picture_local":"/api/media_player_proxy/media_player.ma_kitchen?token=t&cache=c"}}"""
            )
        )
        assertEquals("/api/media_player_proxy/media_player.ma_kitchen?token=t&cache=c", t.artworkUrl)
        assertEquals("http://172.30.32.1:8095/imageproxy?path=abc&size=512", t.artworkFallbackUrl)
        assertEquals("http://172.30.32.1:8095/imageproxy?…", NowPlayingParsers.redactUrl(t.artworkFallbackUrl))
        assertEquals("https://x/y.png", NowPlayingParsers.redactUrl("https://x/y.png"))
    }

    @Test
    fun haMediaPlayerRadioFallsBackToChannel() {
        val t = NowPlayingParsers.parseHaMediaPlayer(
            JSONObject("""{"attributes":{"media_title":"Morning show","media_channel":"FIP"}}""")
        )
        assertEquals("Morning show", t.title)
        assertEquals("", t.artist)
        assertEquals("FIP", t.album)
    }

    @Test
    fun maTrackArtworkPicksMatchingTitleAndArtist() {
        val resp = JSONObject(
            """{"service_response":{"tracks":[
              {"name":"Get Lucky (Radio Edit)","image":"https://cdn/edit.jpg",
               "artists":[{"name":"Daft Punk"},{"name":"Pharrell Williams"}]},
              {"name":"Get Lucky","image":"https://cdn/cover.jpg","artists":[{"name":"Daft Punk"}]},
              {"name":"Get Lucky","image":"https://cdn/other.jpg","artists":[{"name":"Some Cover Band"}]}
            ],"artists":[],"albums":[]}}"""
        )
        assertEquals("https://cdn/cover.jpg", NowPlayingParsers.pickMaTrackArtwork(resp, "Daft Punk", "Get Lucky"))
        // Wrong artist only -> no cover (better the station logo than a wrong album).
        assertNull(NowPlayingParsers.pickMaTrackArtwork(resp, "Unknown Artist", "Get Lucky"))
    }

    @Test
    fun maTrackArtworkFallsBackToAlbumImageAndAccents() {
        val resp = JSONObject(
            """{"tracks":[{"name":"Alors on danse","image":null,
              "artists":[{"name":"Stromae"}],
              "album":{"name":"Cheese","image":"http://172.30.32.1:8095/imageproxy/abc?size=0"}}]}"""
        )
        assertEquals(
            "http://172.30.32.1:8095/imageproxy/abc?size=0",
            NowPlayingParsers.pickMaTrackArtwork(resp, "STROMAE", "Alors On Danse (feat. X)"),
        )
        assertEquals("celine dion", NowPlayingParsers.normalizeForMatch("Céline Dion [Live]"))
        assertEquals("simon and garfunkel", NowPlayingParsers.normalizeForMatch("Simon & Garfunkel"))
        assertEquals(
            "http://192.168.1.10:8095/imageproxy/abc?size=0",
            NowPlayingParsers.rehostUrl("http://172.30.32.1:8095/imageproxy/abc?size=0", "192.168.1.10"),
        )
    }

    // --- In-band Vorbis comments (Ogg / FLAC streams) and Icecast status ---

    private fun le32(n: Int) = byteArrayOf(n.toByte(), (n shr 8).toByte(), (n shr 16).toByte(), (n shr 24).toByte())

    private fun vorbisComments(vararg kv: String): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        val vendor = "Lavf60".toByteArray()
        out.write(le32(vendor.size)); out.write(vendor)
        out.write(le32(kv.size))
        for (c in kv) { val b = c.toByteArray(Charsets.UTF_8); out.write(le32(b.size)); out.write(b) }
        return out.toByteArray()
    }

    /** Minimal Ogg page (header + lacing values) around [body]. */
    private fun oggPage(body: ByteArray): ByteArray {
        val lacing = mutableListOf<Byte>()
        var left = body.size
        while (left >= 255) { lacing += 255.toByte(); left -= 255 }
        lacing += left.toByte()
        val header = ByteArray(27)
        "OggS".toByteArray().copyInto(header)
        header[26] = lacing.size.toByte()
        return header + lacing.toByteArray() + body
    }

    @Test
    fun oggVorbisCommentsSplitAcrossPages() {
        // Ogg FLAC comment packet: FLAC metadata block header (type 4) + Vorbis comment, split mid-tag.
        val packet = byteArrayOf(0x84.toByte(), 0, 0, 0) + vorbisComments("TITLE=Alors on danse", "ARTIST=Stromaé")
        val cut = packet.size - 10
        val stream = oggPage("fLaC".toByteArray() + ByteArray(40)) +
            oggPage(packet.copyOfRange(0, cut)) + oggPage(packet.copyOfRange(cut, packet.size)) + oggPage(ByteArray(300))
        val tags = NowPlayingParsers.parseVorbisComments(stream)
        assertEquals("Alors on danse", tags["TITLE"])
        assertEquals("Stromaé", tags["ARTIST"])
    }

    @Test
    fun nativeFlacCommentsLowercaseKeys() {
        val stream = "fLaC".toByteArray() + ByteArray(38) +
            byteArrayOf(0x04, 0, 0, 0) + vorbisComments("title=Get Lucky", "artist=Daft Punk") + ByteArray(500)
        val tags = NowPlayingParsers.parseVorbisComments(stream)
        assertEquals("Get Lucky", tags["TITLE"])
        assertEquals("Daft Punk", tags["ARTIST"])
        assertTrue(NowPlayingParsers.parseVorbisComments(ByteArray(2000)).isEmpty())
    }

    @Test
    fun icecastStatusMatchesMount() {
        val json = """{"icestats":{"source":[
            {"listenurl":"http://radio.example:8000/other.mp3","title":"Nope - Nope"},
            {"listenurl":"http://radio.example:8000/frequence3.flac","title":"Daft Punk - Get Lucky"}]}}"""
        assertEquals("Daft Punk" to "Get Lucky", NowPlayingParsers.parseIcecastStatus(json, "/frequence3.flac"))
        val single = """{"icestats":{"source":{"listenurl":"http://x/live","artist":"Stromae","title":"Papaoutai"}}}"""
        assertEquals("Stromae" to "Papaoutai", NowPlayingParsers.parseIcecastStatus(single, "/live"))
        assertNull(NowPlayingParsers.parseIcecastStatus(json, "/missing.ogg"))
    }

    @Test
    fun spotifyTrack() {
        val json = """{"is_playing":true,"item":{"name":"Get Lucky",
          "artists":[{"name":"Daft Punk"},{"name":"Pharrell Williams"}],
          "album":{"name":"Random Access Memories","images":[
            {"url":"https://i.scdn.co/640","width":640,"height":640},
            {"url":"https://i.scdn.co/300","width":300,"height":300}]}}}"""
        val t = NowPlayingParsers.parseSpotifyCurrentlyPlaying(json)!!
        assertEquals("Get Lucky", t.title)
        assertEquals("Daft Punk, Pharrell Williams", t.artist)
        assertEquals("Random Access Memories", t.album)
        assertEquals("https://i.scdn.co/640", t.artworkUrl)
    }

    @Test
    fun spotifyEpisodeAndEmpty() {
        val json = """{"item":{"name":"Episode 12","show":{"name":"My Podcast","publisher":"ACME",
          "images":[{"url":"https://i.scdn.co/show","width":640}]},
          "images":[{"url":"https://i.scdn.co/ep","width":640}]}}"""
        val t = NowPlayingParsers.parseSpotifyCurrentlyPlaying(json)!!
        assertEquals("Episode 12", t.title)
        assertEquals("ACME", t.artist)
        assertEquals("My Podcast", t.album)
        assertEquals("https://i.scdn.co/ep", t.artworkUrl)
        assertNull(NowPlayingParsers.parseSpotifyCurrentlyPlaying(""))
        assertNull(NowPlayingParsers.parseSpotifyCurrentlyPlaying("""{"is_playing":false,"item":null}"""))
    }
}
