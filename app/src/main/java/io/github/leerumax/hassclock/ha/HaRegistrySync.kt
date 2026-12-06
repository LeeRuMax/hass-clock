package io.github.leerumax.hassclock.ha

import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URI
import java.security.SecureRandom
import java.util.Base64
import javax.net.ssl.SSLSocketFactory

/**
 * One-shot Home Assistant WebSocket registry fallback for non-admin HA users.
 *
 * Home Assistant restricts `POST /api/template` to admins (`@require_admin`), while
 * `config/area_registry/list`, `config/device_registry/list`, and `config/entity_registry/list`
 * are available to every authenticated HA user. This helper fetches those three registries in a
 * single short-lived WS session and formats them into the same line format parsed by [HaClient.parseSyncData].
 */
object HaRegistrySync {

    private const val MAX_FRAME_BYTES = 16 * 1024 * 1024L

    fun fetchRegistryTemplate(baseHttpUrl: String, token: String): String {
        val uri = runCatching { URI(baseHttpUrl) }.getOrNull() ?: return ""
        val isTls = uri.scheme.equals("https", ignoreCase = true) || uri.scheme.equals("wss", ignoreCase = true)
        val host = uri.host ?: return ""
        val port = if (uri.port > 0) uri.port else if (isTls) 443 else 80
        val basePath = uri.path.orEmpty().trimEnd('/')
        val wsPath = "$basePath/api/websocket"

        var sock: Socket? = null
        return try {
            sock = if (isTls) {
                (SSLSocketFactory.getDefault().createSocket() as Socket).apply {
                    connect(InetSocketAddress(host, port), 3000)
                }
            } else {
                Socket().apply { connect(InetSocketAddress(host, port), 2500) }
            }
            sock.soTimeout = 10_000
            val out = sock.getOutputStream()
            val inp = BufferedInputStream(sock.getInputStream())

            val keyBytes = ByteArray(16).also { SecureRandom().nextBytes(it) }
            val secKey = Base64.getEncoder().encodeToString(keyBytes)
            val hostHeader = if ((isTls && port == 443) || (!isTls && port == 80)) host else "$host:$port"
            val req = "GET $wsPath HTTP/1.1\r\n" +
                "Host: $hostHeader\r\n" +
                "Upgrade: websocket\r\n" +
                "Connection: Upgrade\r\n" +
                "Sec-WebSocket-Key: $secKey\r\n" +
                "Sec-WebSocket-Version: 13\r\n\r\n"
            out.write(req.toByteArray(Charsets.UTF_8))
            out.flush()

            val headerLine = readHttpHeaders(inp) ?: return ""
            if (!headerLine.contains("101")) return ""

            var areas: JSONArray? = null
            var devices: JSONArray? = null
            var entities: JSONArray? = null
            var requestsSent = false

            for (step in 0 until 20) {
                val frame = readTextFrame(inp, out) ?: break
                val msg = runCatching { JSONObject(frame) }.getOrNull() ?: continue
                when (msg.optString("type")) {
                    "auth_required" -> {
                        sendTextFrame(out, JSONObject().put("type", "auth").put("access_token", token).toString())
                    }
                    "auth_invalid" -> return ""
                    "auth_ok" -> {
                        if (!requestsSent) {
                            requestsSent = true
                            sendTextFrame(out, JSONObject().put("id", 1).put("type", "config/area_registry/list").toString())
                            sendTextFrame(out, JSONObject().put("id", 2).put("type", "config/device_registry/list").toString())
                            sendTextFrame(out, JSONObject().put("id", 3).put("type", "config/entity_registry/list").toString())
                        }
                    }
                    "result" -> {
                        val id = msg.optInt("id", -1)
                        val arr = if (msg.optBoolean("success", false)) msg.optJSONArray("result") else null
                        when (id) {
                            1 -> areas = arr ?: JSONArray()
                            2 -> devices = arr ?: JSONArray()
                            3 -> entities = arr ?: JSONArray()
                        }
                        if (areas != null && devices != null && entities != null) {
                            return buildTemplateFromRegistries(areas, devices, entities)
                        }
                    }
                }
            }
            ""
        } catch (_: Exception) {
            ""
        } finally {
            runCatching { sock?.close() }
        }
    }

    internal fun buildTemplateFromRegistries(
        areasArr: JSONArray,
        devicesArr: JSONArray,
        entitiesArr: JSONArray,
    ): String {
        val areaNameById = LinkedHashMap<String, String>()
        for (i in 0 until areasArr.length()) {
            val a = areasArr.optJSONObject(i) ?: continue
            val aid = a.optString("area_id", "").trim()
            if (aid.isEmpty()) continue
            val name = a.optString("name", "").trim().ifEmpty { aid }
            areaNameById[aid] = name
        }

        val deviceAreaById = HashMap<String, String>()
        for (i in 0 until devicesArr.length()) {
            val d = devicesArr.optJSONObject(i) ?: continue
            val did = d.optString("id", "").trim()
            val aid = d.optString("area_id", "").trim()
            if (did.isNotEmpty() && aid.isNotEmpty() && aid != "null") {
                deviceAreaById[did] = aid
            }
        }

        var maEntryId = ""
        val maMediaPlayers = mutableListOf<String>()
        val mpAreaLines = mutableListOf<String>()
        val lightsByArea = LinkedHashMap<String, MutableList<String>>()

        for (i in 0 until entitiesArr.length()) {
            val e = entitiesArr.optJSONObject(i) ?: continue
            if (!e.isNull("disabled_by") && e.optString("disabled_by", "").isNotBlank()) continue
            val eid = e.optString("entity_id", "").trim()
            if (eid.isEmpty()) continue
            val platform = e.optString("platform", "").trim().lowercase()
            val entryId = e.optString("config_entry_id", "").trim()
            val directArea = if (e.isNull("area_id")) "" else e.optString("area_id", "").trim()
            val deviceId = if (e.isNull("device_id")) "" else e.optString("device_id", "").trim()
            val areaId = directArea.ifEmpty { deviceAreaById[deviceId].orEmpty() }

            if (platform == "music_assistant") {
                if (maEntryId.isEmpty() && entryId.isNotEmpty() && entryId != "null") {
                    maEntryId = entryId
                }
                if (eid.startsWith("media_player.")) {
                    maMediaPlayers += eid
                }
            }

            if (eid.startsWith("media_player.") && areaId.isNotEmpty()) {
                val aName = areaNameById[areaId].orEmpty()
                if (aName.isNotEmpty()) {
                    mpAreaLines += "MP_AREA|$eid|$aName"
                }
            }

            if (eid.startsWith("light.") && areaId.isNotEmpty() && !HaClient.isIndicatorLight(eid)) {
                lightsByArea.getOrPut(areaId) { mutableListOf() } += eid
            }
        }

        val sb = StringBuilder()
        sb.append("MA_ENTRY|").append(maEntryId).append('\n')
        sb.append("MA_ENTS|").append(maMediaPlayers.joinToString(",")).append('\n')
        for (line in mpAreaLines) sb.append(line).append('\n')
        for ((aid, aName) in areaNameById) {
            val lights = lightsByArea[aid].orEmpty()
            if (lights.isNotEmpty()) {
                sb.append("AREA|").append(aid).append('|').append(aName).append('|')
                    .append(lights.joinToString(",")).append('\n')
            }
        }
        return sb.toString()
    }

    private fun readHttpHeaders(inp: BufferedInputStream): String? {
        val sb = StringBuilder()
        var firstLine: String? = null
        while (true) {
            val b = inp.read()
            if (b == -1) return firstLine
            sb.append(b.toChar())
            val len = sb.length
            if (len >= 4 && sb[len - 4] == '\r' && sb[len - 3] == '\n' && sb[len - 2] == '\r' && sb[len - 1] == '\n') {
                firstLine = sb.toString().lineSequence().firstOrNull()
                return firstLine
            }
            if (len > 8192) return null
        }
    }

    private fun sendTextFrame(out: OutputStream, text: String) {
        val payload = text.toByteArray(Charsets.UTF_8)
        val mask = ByteArray(4).also { SecureRandom().nextBytes(it) }
        val buf = ByteArrayOutputStream(payload.size + 14)
        buf.write(0x81)
        when {
            payload.size <= 125 -> buf.write(0x80 or payload.size)
            payload.size <= 65535 -> {
                buf.write(0x80 or 126)
                buf.write((payload.size shr 8) and 0xFF)
                buf.write(payload.size and 0xFF)
            }
            else -> {
                buf.write(0x80 or 127)
                val len = payload.size.toLong()
                for (i in 7 downTo 0) buf.write(((len ushr (i * 8)) and 0xFF).toInt())
            }
        }
        buf.write(mask)
        for (i in payload.indices) {
            buf.write(payload[i].toInt() xor mask[i % 4].toInt())
        }
        out.write(buf.toByteArray())
        out.flush()
    }

    private fun readExact(inp: BufferedInputStream, n: Int): ByteArray {
        val buf = ByteArray(n)
        var off = 0
        while (off < n) {
            val r = inp.read(buf, off, n - off)
            if (r < 0) throw EOFException()
            off += r
        }
        return buf
    }

    private fun readTextFrame(inp: BufferedInputStream, out: OutputStream): String? {
        val full = ByteArrayOutputStream()
        while (true) {
            val h0 = inp.read()
            if (h0 == -1) return null
            val h1 = inp.read()
            if (h1 == -1) return null
            val fin = (h0 and 0x80) != 0
            val opcode = h0 and 0x0F
            val masked = (h1 and 0x80) != 0
            var len = (h1 and 0x7F).toLong()
            if (len == 126L) {
                val ext = readExact(inp, 2)
                len = (((ext[0].toInt() and 0xFF) shl 8) or (ext[1].toInt() and 0xFF)).toLong()
            } else if (len == 127L) {
                val ext = readExact(inp, 8)
                len = 0L
                for (b in ext) len = (len shl 8) or (b.toInt() and 0xFF).toLong()
            }
            if (len > MAX_FRAME_BYTES) return null
            val maskKey = if (masked) readExact(inp, 4) else null
            val payload = readExact(inp, len.toInt())
            if (maskKey != null) {
                for (i in payload.indices) payload[i] = (payload[i].toInt() xor maskKey[i % 4].toInt()).toByte()
            }
            when (opcode) {
                0x8 -> return null
                0x9 -> {
                    val pongMask = ByteArray(4)
                    val pb = ByteArrayOutputStream(payload.size + 8)
                    pb.write(0x8A)
                    pb.write(0x80 or payload.size.coerceAtMost(125))
                    pb.write(pongMask)
                    pb.write(payload, 0, payload.size.coerceAtMost(125))
                    out.write(pb.toByteArray())
                    out.flush()
                    continue
                }
                0xA -> continue
                0x1, 0x0 -> {
                    full.write(payload)
                    if (fin) return full.toString("UTF-8")
                }
            }
        }
    }
}
