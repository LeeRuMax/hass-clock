package io.github.leerumax.hassclock.ha

import io.github.leerumax.hassclock.model.ButtonPressAction
import io.github.leerumax.hassclock.model.HaButtonConfig
import io.github.leerumax.hassclock.model.HaConfig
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
import java.util.concurrent.atomic.AtomicBoolean
import javax.net.ssl.SSLSocketFactory

/**
 * Ultra-lightweight RFC-6455 Home Assistant WebSocket listener (zero external dependencies).
 * Connects ONLY while an alarm or timer is actively ringing and disconnects immediately on stop ->
 * 0% background battery drain.
 *
 * Supports ALL Home Assistant button styles generically:
 * 1. HA `event.*` entities (Zigbee2MQTT v2, ZHA, Matter, Voice PE, Hue, ESPHome) with single/double/long press
 * 2. HA `input_button.*` / `button.*` entities (timestamp state change)
 * 3. Legacy `sensor.*_action` entities (single / double / hold)
 * 4. Custom HA event `hassclock_alarm_action` (`{action: "snooze" | "snooze_short" | "dismiss"}`) from Node-RED / HA automations
 */
class HaButtonListener(
    private val haConfig: HaConfig,
    private val buttonConfig: HaButtonConfig,
    private val entityOverride: String = "",
    private val onAction: (ButtonPressAction) -> Unit,
) {
    private val active = AtomicBoolean(false)
    @Volatile private var socket: Socket? = null
    @Volatile private var worker: Thread? = null

    fun start() {
        if (!haConfig.isConfigured || !buttonConfig.enabled) return
        if (!active.compareAndSet(false, true)) return

        val watchedEntity = entityOverride.ifBlank { buttonConfig.entityId }.trim()
        worker = Thread({
            val urls = haConfig.candidateUrls(allowExternal = false).ifEmpty { haConfig.candidateUrls(allowExternal = true) }
            for (base in urls) {
                if (!active.get()) break
                if (runSession(base, watchedEntity)) break
            }
            active.set(false)
        }, "HassClock-HaButtonWs").apply {
            isDaemon = true
            start()
        }
    }

    fun stop() {
        active.set(false)
        runCatching { socket?.close() }
        socket = null
        worker?.interrupt()
        worker = null
    }

    private fun runSession(baseHttpUrl: String, watchedEntity: String): Boolean {
        val uri = runCatching { URI(baseHttpUrl) }.getOrNull() ?: return false
        val isTls = uri.scheme.equals("https", ignoreCase = true) || uri.scheme.equals("wss", ignoreCase = true)
        val host = uri.host ?: return false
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
            sock.soTimeout = 30_000
            socket = sock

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

            val headerLine = readHttpHeaders(inp) ?: return false
            if (!headerLine.contains("101")) return false

            var subscribed = false
            while (active.get()) {
                val frame = try {
                    readTextFrame(inp, out)
                } catch (_: java.net.SocketTimeoutException) {
                    sendTextFrame(out, """{"id":99,"type":"ping"}""")
                    continue
                } ?: break

                val msg = runCatching { JSONObject(frame) }.getOrNull() ?: continue
                when (msg.optString("type")) {
                    "auth_required" -> {
                        val auth = JSONObject()
                            .put("type", "auth")
                            .put("access_token", haConfig.token)
                        sendTextFrame(out, auth.toString())
                    }
                    "auth_ok" -> {
                        if (!subscribed) {
                            subscribed = true
                            // Subscribe to state_changed (covers event.*, input_button.*, sensor.*_action)
                            sendTextFrame(
                                out,
                                JSONObject()
                                    .put("id", 1)
                                    .put("type", "subscribe_events")
                                    .put("event_type", "state_changed")
                                    .toString(),
                            )
                            // Subscribe to custom hassclock_alarm_action event (for Node-RED / Z2M MQTT / HA automations)
                            sendTextFrame(
                                out,
                                JSONObject()
                                    .put("id", 2)
                                    .put("type", "subscribe_events")
                                    .put("event_type", CUSTOM_EVENT_TYPE)
                                    .toString(),
                            )
                        }
                    }
                    "auth_invalid" -> return false
                    "event" -> {
                        val action = parseIncomingEvent(msg, watchedEntity, buttonConfig)
                        if (action != null && action != ButtonPressAction.OFF) {
                            onAction(action)
                        }
                    }
                }
            }
            true
        } catch (_: Exception) {
            false
        } finally {
            runCatching { sock?.close() }
            if (socket === sock) socket = null
        }
    }

    private fun readHttpHeaders(inp: BufferedInputStream): String? {
        val sb = StringBuilder()
        var firstLine: String? = null
        var prev = 0
        var crlfCount = 0
        while (true) {
            val b = inp.read()
            if (b == -1) return null
            val c = b.toChar()
            if (firstLine == null && c == '\n') {
                firstLine = sb.toString().trim()
            }
            sb.append(c)
            if (prev == '\r'.code && b == '\n'.code) {
                crlfCount++
                if (crlfCount >= 2 && sb.endsWith("\r\n\r\n")) break
            }
            prev = b
            if (sb.length > 8192) return null
        }
        return firstLine
    }

    private fun sendTextFrame(out: OutputStream, text: String) {
        val payload = text.toByteArray(Charsets.UTF_8)
        val mask = ByteArray(4).also { SecureRandom().nextBytes(it) }
        val buf = ByteArrayOutputStream(payload.size + 14)
        buf.write(0x81) // FIN + text frame
        val len = payload.size
        when {
            len <= 125 -> buf.write(0x80 or len)
            len <= 65535 -> {
                buf.write(0x80 or 126)
                buf.write((len shr 8) and 0xFF)
                buf.write(len and 0xFF)
            }
            else -> {
                buf.write(0x80 or 127)
                for (shift in 56 downTo 0 step 8) buf.write(((len.toLong() shr shift) and 0xFFL).toInt())
            }
        }
        buf.write(mask)
        for (i in payload.indices) {
            buf.write((payload[i].toInt() xor mask[i % 4].toInt()) and 0xFF)
        }
        synchronized(out) {
            out.write(buf.toByteArray())
            out.flush()
        }
    }

    private fun readExact(inp: BufferedInputStream, count: Int): ByteArray {
        val out = ByteArray(count)
        var offset = 0
        while (offset < count) {
            val r = inp.read(out, offset, count - offset)
            if (r < 0) throw EOFException()
            offset += r
        }
        return out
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
            if (len > 1_048_576L) return null
            val maskKey = if (masked) readExact(inp, 4) else null
            val payload = readExact(inp, len.toInt())
            if (maskKey != null) {
                for (i in payload.indices) payload[i] = (payload[i].toInt() xor maskKey[i % 4].toInt()).toByte()
            }
            when (opcode) {
                0x8 -> return null // Close
                0x9 -> {
                    // Ping -> send Pong (masked)
                    val pongMask = ByteArray(4)
                    val pb = ByteArrayOutputStream(payload.size + 8)
                    pb.write(0x8A)
                    pb.write(0x80 or payload.size.coerceAtMost(125))
                    pb.write(pongMask)
                    pb.write(payload, 0, payload.size.coerceAtMost(125))
                    synchronized(out) { out.write(pb.toByteArray()); out.flush() }
                    continue
                }
                0xA -> continue // Pong
                0x1, 0x0 -> {
                    full.write(payload)
                    if (fin) return full.toString("UTF-8")
                }
            }
        }
    }

    companion object {
        const val CUSTOM_EVENT_TYPE = "hassclock_alarm_action"

        /**
         * Pure, unit-testable parser for HA WebSocket events -> HassClock alarm/timer action.
         */
        fun parseIncomingEvent(
            wsMsg: JSONObject,
            watchedEntityId: String,
            cfg: HaButtonConfig,
        ): ButtonPressAction? {
            val ev = wsMsg.optJSONObject("event") ?: return null
            val evType = ev.optString("event_type")
            val data = ev.optJSONObject("data") ?: return null

            // 1. Direct custom HA event (from Node-RED or HA automation): hassclock_alarm_action
            if (evType == CUSTOM_EVENT_TYPE) {
                val act = data.optString("action", "").trim().lowercase()
                return when (act) {
                    "dismiss", "stop", "off" -> ButtonPressAction.DISMISS
                    "snooze", "single" -> ButtonPressAction.SNOOZE
                    "snooze_short", "short", "double" -> ButtonPressAction.SNOOZE_SHORT
                    "long", "hold" -> cfg.longAction
                    else -> classifyPressGesture(act, cfg)
                }
            }

            // 2. HA state_changed for a configured entity (event.*, input_button.*, button.*, sensor.*_action)
            if (evType != "state_changed" || watchedEntityId.isBlank()) return null
            val eid = data.optString("entity_id", "")
            if (!eid.equals(watchedEntityId, ignoreCase = true)) return null
            val oldState = data.optJSONObject("old_state")
            val newState = data.optJSONObject("new_state") ?: return null
            val newVal = newState.optString("state", "")
            val oldVal = oldState?.optString("state", "").orEmpty()
            if (newVal.isBlank() || newVal == "unavailable" || newVal == "unknown") return null

            return when {
                eid.startsWith("event.") -> {
                    if (newVal == oldVal) return null
                    val gesture = newState.optJSONObject("attributes")?.optString("event_type", "").orEmpty()
                    classifyPressGesture(gesture, cfg)
                }
                eid.startsWith("input_button.") || eid.startsWith("button.") -> {
                    if (newVal == oldVal) return null
                    if (cfg.singleAction != ButtonPressAction.OFF) cfg.singleAction else ButtonPressAction.DISMISS
                }
                eid.startsWith("sensor.") -> {
                    classifyPressGesture(newVal, cfg)
                }
                else -> null
            }
        }

        fun classifyPressGesture(raw: String, cfg: HaButtonConfig): ButtonPressAction? {
            val g = raw.trim().lowercase()
            if (g.isEmpty()) return null
            return when {
                g.contains("hold") || g.contains("long") -> cfg.longAction
                g.contains("double") || g.contains("triple") || g.contains("multi") -> cfg.doubleAction
                g.contains("single") || g.contains("short") || g.contains("press") || g.contains("click") || g == "toggle" || g == "on" -> cfg.singleAction
                else -> null
            }
        }
    }
}
