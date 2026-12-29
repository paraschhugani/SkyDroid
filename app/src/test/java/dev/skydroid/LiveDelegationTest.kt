package dev.skydroid

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class LiveDelegationTest {
    private val d = LiveDelegation()
    private fun heard() = d.accept(JSONObject("""{"type":"session.input_transcript.delta","delta":"do it"}"""), 1)
    private fun begin(id: String = "job") = d.accept(JSONObject("""{"type":"session.delegation.created","delegation":{"id":"$id","target":"responses","response_id":"res"}}"""), 2)
    private fun envelope(id: String = "job", kind: String = "response.output_item.done"): JSONObject {
        val item = JSONObject().put("type","function_call").put("call_id","c_1").put("name","phone_action")
            .put("arguments", """{"action":"tap","revision":1,"ref":3,"text":""}""")
        return JSONObject().put("type","response.event").put("delegation_id",id)
            .put("event",JSONObject().put("type",kind).put("item",item))
    }
    @Test fun aTranscriptAndPartialArgumentsCannotTriggerATool() {
        assertNull(heard()); assertNull(begin())
        assertNull(d.accept(envelope(kind="response.function_call_arguments.done"), 3))
        assertNull(d.accept(envelope(id="other"), 4))
        assertNull(d.accept(envelope(kind="response.output_item.added"), 5))
        val call = checkNotNull(d.accept(envelope(), 6))
        assertEquals(LiveAction("tap",1,3,""), LiveAction.parse(call))
        assertNull(d.accept(envelope(), 7))
        val reply = d.result(call, "ok")
        assertEquals("response.item.create", reply.first().getString("type"))
        assertEquals("c_1", reply.first().getJSONObject("item").getString("call_id"))
        assertEquals("response.create", reply.last().getString("type"))
        assertFalse(reply.last().has("model"))
    }
    @Test fun permissionStateExpiresAndNewRequestSupersedesOld() {
        begin()
        assertNull(d.accept(envelope(), 3))
        heard(); begin()
        val old = checkNotNull(d.accept(envelope(), 4))
        assertTrue(d.active(old, 5))
        assertFalse(d.active(old, 90003))
        heard(); begin("job2")
        assertFalse(d.active(old, 8))
        assertNull(d.accept(envelope(), 9))
        d.close()
        assertNull(d.accept(envelope("job2"), 10))
    }
    @Test fun onlyNarrowNavigationActionsAreAccepted() {
        heard(); begin()
        val call = checkNotNull(d.accept(envelope(), 4))
        fun parse(verb: String, rev: Int, ref: Int, value: String) = LiveAction.parse(
            call.copy(arguments = JSONObject().put("action",verb).put("revision",rev).put("ref",ref).put("text",value).toString()))
        assertNotNull(parse("open",0,0,"Settings"))
        assertNotNull(parse("type",3,1,"battery"))
        assertNull(parse("type",3,0,"battery"))
        assertNull(parse("open",0,0,"https://example.net"))
        assertNull(parse("tap",0,1,""))
        assertNull(parse("read_clip",0,0,""))
        assertNull(parse("open",0,0,"Clock\nback"))
        assertNull(parse("scroll",2,0,"far"))
        assertNull(LiveAction.parse(call.copy(name = "something_else")))
    }
}
