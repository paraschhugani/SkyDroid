package dev.skydroid

import org.json.JSONObject

/** One ordered WebRTC connection, one active spoken task. A partial tool argument or
 * a transcript is never executable. Ignore duplicates and old responses on interruption. */
internal class LiveDelegation {
    data class Call(val delegation: String, val response: String, val id: String,
                    val name: String, val arguments: String, val epoch: Long)
    private var delegation = ""
    private var response = ""
    private val seen = LinkedHashSet<String>()
    var epoch = 0L
        private set
    private var heard: Long? = null
    private var expires = 0L
    fun close() { epoch++; delegation = ""; response = ""; expires = 0L; heard = null }

    fun active(call: Call, now: Long) = delegation.isNotEmpty() && call.epoch == epoch &&
        call.delegation == delegation && call.response == response && now < expires

    private fun id(raw: String) = raw.takeIf { it.matches(Regex("[A-Za-z0-9_-]{1,192}")) }

    fun accept(input: JSONObject, now: Long): Call? {
        when (input.optString("type")) {
            "session.input_transcript.delta" -> {
                if (input.optString("delta").isNotBlank()) heard = now
                return null
            }
            "session.delegation.created" -> {
                val d = input.optJSONObject("delegation") ?: return null
                val key = id(d.optString("id")) ?: return null
                if (key == delegation) return null
                val recent = heard?.let { now - it in 0L..30000L } == true
                close()
                if (d.optString("target") != "responses" || !recent) return null
                delegation = key
                response = id(d.optString("response_id")).orEmpty()
                expires = now + 90000L
                return null
            }
            "session.delegation.cancelled", "session.delegation.canceled", "session.closed" -> {
                close()
                return null
            }
            "response.event" -> Unit
            else -> return null
        }
        if (delegation.isEmpty() || input.optString("delegation_id") != delegation || now >= expires) return null
        val event = input.optJSONObject("event") ?: return null
        when (event.optString("type")) {
            "response.created" -> {
                val next = id(event.optJSONObject("response")?.optString("id").orEmpty()) ?: return null
                if (next != response) { response = next; epoch++ }
                return null
            }
            "response.failed", "response.cancelled", "response.incomplete" -> { close(); return null }
            "response.output_item.done" -> Unit
            else -> return null
        }
        if (response.isEmpty() || event.optString("response_id", response) != response) return null
        val item = event.optJSONObject("item") ?: return null
        if (item.optString("type") != "function_call" || item.optString("status", "completed") != "completed") return null
        val callId = id(item.optString("call_id")) ?: return null
        if (seen.size >= 512 || !seen.add(callId)) return null
        return Call(delegation, response, callId, item.optString("name"), item.optString("arguments"), epoch)
    }

    fun result(call: Call, output: String) = listOf(
        JSONObject().put("type", "response.item.create").put("event_id", "out_" + call.id)
            .put("item", JSONObject().put("type", "function_call_output").put("call_id", call.id)
                .put("output", output.take(6800))),
        JSONObject().put("type", "response.create").put("event_id", "next_" + call.id)
    )
}

internal data class LiveAction(val action: String, val revision: Int, val ref: Int, val text: String) {
    companion object {
        fun parse(call: LiveDelegation.Call): LiveAction? {
            if (call.name != "phone_action" || call.arguments.length > 3200) return null
            val obj = runCatching { JSONObject(call.arguments) }.getOrNull() ?: return null
            if (obj.length() != 4) return null
            val verb = obj.opt("action") as? String ?: return null
            val rev = obj.opt("revision") as? Int ?: return null
            val ref = obj.opt("ref") as? Int ?: return null
            val text = obj.opt("text") as? String ?: return null
            if (text.any(Char::isISOControl) || rev < 0 || ref < 0) return null
            val safe = when (verb) {
                "read_screen", "home", "back", "recents", "stop" -> ref == 0 && text.isEmpty()
                "open" -> ref == 0 && text.isNotBlank() && text.length <= 68 && text.none { it in "/:;|\\\"" }
                "tap" -> rev > 0 && ref > 0 && text.isEmpty()
                "type" -> rev > 0 && ref > 0 && text.isNotBlank() && text.length <= 400
                "scroll" -> rev > 0 && ref == 0 && text in setOf("up", "down", "left", "right")
                else -> false
            }
            return if (safe) LiveAction(verb, rev, ref, text) else null
        }
    }
}
