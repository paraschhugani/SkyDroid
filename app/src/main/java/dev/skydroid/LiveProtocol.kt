package dev.skydroid

import org.json.JSONObject

internal object LiveProtocol {
    const val MAX_SDP = 90 * 1024
    fun offer(sdp: String, video: Boolean, session: String): String {
        require(validSdp(sdp, video))
        return JSONObject()
            .put("session", JSONObject(session))
            .put("transport", JSONObject().put("type", "webrtc").put("sdp", sdp))
            .toString()
    }
    fun validSdp(sdp: String, video: Boolean): Boolean {
        if (sdp.length > MAX_SDP || !sdp.startsWith("v=0\r\n")) return false
        val parts = sdp.split("\r\nm=").drop(1)
        fun has(kind: String) = parts.any { it.startsWith("$kind ") && !it.startsWith("$kind 0 ") }
        return has("audio") && has("application") && (if (video) has("video") &&
            parts.any { it.startsWith("video ") && it.contains(" H264/90000", ignoreCase = true) }
            else parts.none { it.startsWith("video ") })
    }
    fun answer(json: String, video: Boolean): String {
        val result = JSONObject(json)
        require(result.getJSONObject("session").getString("id").isNotBlank())
        val transport = result.getJSONObject("transport")
        require(transport.getString("type") == "webrtc")
        return transport.getString("sdp").also { require(validSdp(it, video)) }
    }

    /** Captions can overlap and need not be whole words. They never authorize or trigger actions. */
    class Captions {
        private class Speaker {
            var last = -1L
            var text = ""
            fun append(value: String, start: Long, end: Long) {
                text = (if (last >= 0L && start - last > 2500L) value else text + value).takeLast(650)
                last = end
            }
        }
        private val you = Speaker()
        private val assistant = Speaker()
        fun add(event: JSONObject): String? {
            val speaker = when (event.optString("type")) {
                "session.input_transcript.delta" -> you
                "session.output_transcript.delta" -> assistant
                else -> return null
            }
            val start = event.optLong("start_ms", -1)
            val end = event.optLong("end_ms", -1)
            val delta = event.optString("delta")
            if (start < 0 || end < start || delta.isEmpty()) return null
            speaker.append(delta, start, end)
            return listOfNotNull(
                you.text.takeIf(String::isNotBlank)?.let { "You  ·  " + it.trim() },
                assistant.text.takeIf(String::isNotBlank)?.let { "SkyDroid  ·  " + it.trim() }
            ).joinToString("\n\n")
        }
    }
}
