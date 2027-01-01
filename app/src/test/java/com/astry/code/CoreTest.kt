package com.astry.code

import com.astry.code.agent.*
import com.astry.code.data.*
import com.astry.code.files.FsException
import com.astry.code.files.SafFs
import com.astry.code.llm.*
import com.astry.code.ui.Block
import com.astry.code.ui.inline
import com.astry.code.ui.parseMarkdown
import kotlinx.coroutines.*
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import org.json.JSONArray
import org.json.JSONObject
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = android.app.Application::class)
class CoreTest {
    private val server = MockWebServer()
    private val http = OkHttpClient()
    private val llm = LlmClient(http)
    private fun ep(effort: Int = 0) = Endpoint(PROVIDERS.last(), server.url("/v1").toString(), "k", "m", effort)
    private fun sse(vararg l: String) = MockResponse().setHeader("Content-Type", "text/event-stream").setBody(l.joinToString("") { "data: $it\n\n" })
    private fun text(s: String) = sse("""{"choices":[{"delta":{"content":${JSONObject.quote(s)}}}]}""", """{"choices":[{"delta":{},"finish_reason":"stop"}]}""", "[DONE]")
    private fun call(name: String, args: String, id: String = "c1") = sse(
        JSONObject().put("choices", JSONArray().put(JSONObject().put("delta", JSONObject().put("tool_calls", JSONArray().put(JSONObject().put("index", 0).put("id", id).put("function", JSONObject().put("name", name).put("arguments", args.take(5)))))))).toString(),
        JSONObject().put("choices", JSONArray().put(JSONObject().put("delta", JSONObject().put("tool_calls", JSONArray().put(JSONObject().put("index", 0).put("function", JSONObject().put("arguments", args.drop(5)))))))).toString(),
        """{"choices":[{"delta":{},"finish_reason":"tool_calls"}]}""", "[DONE]",
    )
    private val db by lazy { Db(RuntimeEnvironment.getApplication()) }

    @After fun close() { server.shutdown(); db.close() }

    @Test fun streamsTextAndSendsKey() = runBlocking {
        server.enqueue(sse("""{"choices":[{"delta":{"content":"مر"}}]}""", """{"choices":[{"delta":{"content":"حبا"}}]}""", """{"choices":[{"delta":{},"finish_reason":"stop"}]}""", "[DONE]"))
        val seen = ArrayList<String>()
        assertEquals("مرحبا", llm.chat(ep(), "s", listOf(Msg(role = "user", content = "hi")), JSONArray()) { t, _ -> seen += t }.content)
        assertEquals("مر", seen.first())
        assertEquals("Bearer k", server.takeRequest().getHeader("Authorization"))
    }

    @Test fun cutStreamIsRetriedThenAnError() = runBlocking {
        val half = """{"choices":[{"delta":{"content":"half"}}]}"""
        server.enqueue(sse(half)); server.enqueue(text("whole"))
        assertEquals("whole", llm.chat(ep(), "s", emptyList(), JSONArray()) { _, _ -> }.content)
        repeat(3) { server.enqueue(sse(half)) }
        val e = runCatching { llm.chat(ep(), "s", emptyList(), JSONArray()) { _, _ -> } }.exceptionOrNull()
        assertTrue("$e", e is LlmException)
    }

    @Test fun droppedConnectionIsRetried() = runBlocking {
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST))
        server.enqueue(text("long ".repeat(4000)).setSocketPolicy(SocketPolicy.DISCONNECT_DURING_RESPONSE_BODY))
        server.enqueue(text("back"))
        assertEquals("back", llm.chat(ep(), "s", emptyList(), JSONArray()) { _, _ -> }.content)
    }

    @Test fun retriesWithoutEffortWhenModelRejectsIt() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(400).setBody("""{"error":{"message":"Unsupported parameter: reasoning_effort"}}"""))
        server.enqueue(text("ok"))
        assertEquals("ok", llm.chat(ep(2), "s", emptyList(), JSONArray()) { _, _ -> }.content)
        assertEquals("high", JSONObject(server.takeRequest().body.readUtf8()).getString("reasoning_effort"))
        assertFalse(JSONObject(server.takeRequest().body.readUtf8()).has("reasoning_effort"))
    }

    @Test fun badKeyIsExplained() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(401).setBody("""{"error":{"message":"bad key"}}"""))
        val e = runCatching { llm.models(ep()) }.exceptionOrNull()!!
        assertTrue(e.message!!.contains("المفتاح مرفوض") && e.message!!.contains("bad key"))
    }

    @Test fun stopCancelsABlockedRequest() = runBlocking {
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
        val j = launch(Dispatchers.Default) { llm.chat(ep(), "s", emptyList(), JSONArray()) { _, _ -> } }
        server.takeRequest(5, TimeUnit.SECONDS)
        withTimeout(3000) { j.cancelAndJoin() }
    }

    private class Ev(val allow: Boolean = true) : RunEvents {
        val msgs = ArrayList<Msg>(); val asked = ArrayList<String>()
        override fun onDelta(text: String, reasoning: String) = Unit
        override suspend fun onMessage(m: Msg) { msgs += m }
        override suspend fun approve(a: Approval): Boolean { asked += a.tool.name; return allow }
    }
    private fun runner() = Runner(llm, ToolRunner(SafFs(RuntimeEnvironment.getApplication().contentResolver, { emptyList() }, {}), db, http), { BUILT_IN_AGENTS }) { "sys" }
    private fun agent(id: String) = BUILT_IN_AGENTS.first { it.id == id }

    @Test fun toolLoopRunsToolAndFeedsResultBack() = runBlocking {
        server.enqueue(call("save_memory", """{"fact":"likes tea"}""")); server.enqueue(text("done"))
        val ev = Ev()
        assertEquals("done", runner().run(agent("hermes"), ep(), listOf(Msg(role = "user", content = "x")), ev).content)
        assertEquals(listOf("save_memory"), ev.asked)
        assertEquals("likes tea", db.memories().single().text)
        server.takeRequest()
        val m = JSONObject(server.takeRequest().body.readUtf8()).getJSONArray("messages")
        assertEquals("tool", m.getJSONObject(m.length() - 1).getString("role"))
        assertEquals("c1", m.getJSONObject(m.length() - 1).getString("tool_call_id"))
    }

    @Test fun declinedToolDoesNotRun() = runBlocking {
        server.enqueue(call("save_memory", """{"fact":"nope"}""")); server.enqueue(text("ok"))
        runner().run(agent("hermes"), ep(), emptyList(), Ev(false))
        assertTrue(db.memories().isEmpty())
    }

    @Test fun readOnlyAgentCannotWriteEvenIfModelTries() = runBlocking {
        server.enqueue(call("delete_file", """{"path":"/a/b"}""")); server.enqueue(text("ok"))
        val ev = Ev()
        runner().run(agent("explore"), ep(), emptyList(), ev)
        assertTrue(ev.asked.isEmpty())
        assertTrue(ev.msgs.first { it.role == "tool" }.content.contains("not available"))
    }

    @Test fun delegatesToAnotherAgent() = runBlocking {
        server.enqueue(call("ask_agent", """{"agent":"explore","task":"look"}""")); server.enqueue(text("found it")); server.enqueue(text("final"))
        val ev = Ev()
        assertEquals("final", runner().run(agent("morphy"), ep(), emptyList(), ev).content)
        assertEquals("found it", ev.msgs.first { it.role == "tool" }.content)
    }

    @Test fun interruptedToolCallStillGetsAResult() {
        val calls = JSONArray().put(JSONObject().put("id", "a").put("function", JSONObject().put("name", "x"))).put(JSONObject().put("id", "b").put("function", JSONObject().put("name", "x")))
        val out = LlmClient.encode("s", listOf(Msg(role = "assistant", toolCalls = calls), Msg(role = "tool", content = "A", toolCallId = "a"), Msg(role = "user", content = "go")), "openai")
        assertEquals(listOf("system", "assistant", "tool", "tool", "user"), (0 until out.length()).map { out.getJSONObject(it).getString("role") })
    }

    private fun parts(finish: String, vararg p: Triple<String?, String?, String>): Msg = LlmClient.Accumulator().apply {
        p.forEach { (id, name, args) ->
            val f = JSONObject().put("arguments", args); if (name != null) f.put("name", name)
            val t = JSONObject().put("index", 0).put("function", f); if (id != null) t.put("id", id)
            accept(JSONObject().put("choices", JSONArray().put(JSONObject().put("delta", JSONObject().put("tool_calls", JSONArray().put(t))))))
        }
        accept(JSONObject("""{"choices":[{"delta":{},"finish_reason":"$finish"}]}"""))
    }.result()
    private fun Msg.calls() = toolCalls.objects().map { it.getJSONObject("function").run { getString("name") to getString("arguments") } }

    @Test fun repeatedToolNameIsNotDoubled() {
        val want = listOf("write_file" to """{"a":1}""")
        assertEquals(want, parts("tool_calls", Triple("1", "write_file", ""), Triple("1", "write_file", """{"a":"""), Triple(null, "write_file", "1}")).calls())
        assertEquals(want, parts("tool_calls", Triple("1", "write_", ""), Triple(null, "file", """{"a":1}""")).calls())
    }

    @Test fun twoCallsOnOneIndexStaySeparate() {
        assertEquals(listOf("x" to """{"a":1}""", "x" to """{"a":2}"""), parts("tool_calls", Triple("1", "x", """{"a":1}"""), Triple("2", "x", """{"a":2}""")).calls())
        assertEquals(listOf("x" to "", "y" to ""), parts("tool_calls", Triple("1", "x", ""), Triple("2", "y", "")).calls())
    }

    @Test fun cutOffCallIsRetriedAndNeverPoisonsTheChat() = runBlocking {
        val cut = """{"choices":[{"delta":{"tool_calls":[{"index":0,"id":"c1","function":{"name":"save_memory","arguments":"{\"fact\":\"half"}}]},"finish_reason":"length"}]}"""
        server.enqueue(sse(cut, "[DONE]")); server.enqueue(text("ok"))
        val ev = Ev()
        assertEquals("ok", runner().run(agent("hermes"), ep(), emptyList(), ev).content)
        assertTrue(ev.asked.isEmpty() && db.memories().isEmpty() && ev.msgs[0].error == null)
        server.takeRequest()
        val m = JSONObject(server.takeRequest().body.readUtf8()).getJSONArray("messages")
        assertEquals("{}", m.getJSONObject(1).getJSONArray("tool_calls").getJSONObject(0).getJSONObject("function").getString("arguments"))
        assertTrue(m.getJSONObject(2).getString("content").contains("incomplete"))
        repeat(3) { server.enqueue(sse(cut, "[DONE]")) }
        assertTrue(runner().run(agent("hermes"), ep(), emptyList(), Ev()).error!!.contains("3 محاولات"))
    }

    @Test fun aFreeModelFinishesTheTurn() = runBlocking {
        val tools = ToolRunner(SafFs(RuntimeEnvironment.getApplication().contentResolver, { emptyList() }, {}), db, http)
        val used = ArrayList<String>()
        val ev = object : RunEvents {
            override fun onDelta(text: String, reasoning: String) = Unit
            override suspend fun onMessage(m: Msg) = Unit
            override suspend fun approve(a: Approval) = true
            override fun onSwitch(to: Endpoint) { used += to.model }
        }
        suspend fun turn() = Runner(llm, tools, { BUILT_IN_AGENTS }, backups = { listOf(it.copy(model = "b1"), it.copy(model = "b2")) }) { "sys" }.run(agent("hermes"), ep(), listOf(Msg(role = "user", content = "hi")), ev)
        fun fail(code: Int) = MockResponse().setResponseCode(code).setBody("""{"error":{"message":"no"}}""")
        // The first backup is busy too. The second one calls a tool, and then also gives the answer.
        server.enqueue(fail(429)); server.enqueue(fail(503)); server.enqueue(call("ask_agent", """{"agent":"nobody","task":"x"}""")); server.enqueue(text("done"))
        assertEquals("done", turn().content)
        assertEquals(listOf("b1", "b2"), used)
        assertEquals(listOf("m", "b1", "b2", "b2"), List(4) { JSONObject(server.takeRequest().body.readUtf8()).getString("model") })
        // Nobody answers: the user reads why their own model failed.
        used.clear(); server.enqueue(fail(429)); server.enqueue(fail(503)); server.enqueue(fail(503))
        assertEquals(429, runCatching { turn() }.exceptionOrNull().let { (it as LlmException).status })
        assertEquals("m", used.last()); repeat(3) { server.takeRequest() }
        // A refused key is the user's to fix; another model must not hide it.
        used.clear(); server.enqueue(fail(401))
        assertEquals(401, runCatching { turn() }.exceptionOrNull().let { (it as LlmException).status })
        assertTrue(used.isEmpty())
    }

    @Test fun caesarNamesReachTheProviderAsItsOwnIds() = runBlocking {
        val p = PROVIDERS.first { it.id == "caesar" }
        for (c in CAESARS) {
            server.enqueue(text("ok"))
            llm.chat(Endpoint(p, server.url("/v1").toString(), "k", c.name), "s", listOf(Msg(role = "user", content = "hi")), JSONArray()) { _, _ -> }
            val r = server.takeRequest()
            assertEquals(c.id, JSONObject(r.body.readUtf8()).getString("model")); assertEquals("Bearer k", r.getHeader("Authorization"))
        }
        assertEquals(listOf("glm-5.4"), CAESARS.filter { !isFree(it.name) }.map { it.id })
        assertEquals(CAESARS.size, (CAESARS.map { it.name }.toSet().size + CAESARS.map { it.id }.toSet().size) / 2)
        assertTrue(CAESARS.all { it.base.isNotBlank() } && PROVIDERS.last().id == "custom" && PROVIDERS.map { it.id }.toSet().size == PROVIDERS.size)
        // A firewall page is not shown to the user as a bad key.
        server.enqueue(MockResponse().setResponseCode(403).setBody("<!DOCTYPE html><title>Attention</title>"))
        val x = runCatching { llm.models(Endpoint(p, server.url("/v1").toString(), "k", "")) }.exceptionOrNull() as LlmException
        assertTrue(x.message!!, x.status == 503 && "<" !in x.message!! && "المفتاح" !in x.message!!)
    }

    @Test fun modelsAreRankedByName() {
        val l = listOf("nvidia/nemotron-3-nano-omni:free", "meta/llama-3.3-70b:free", "z-ai/glm-5.3:free", "openai/gpt-oss-120b:free", "minimax/minimax-m3", "meta/llama-guard-4:free", "x/unknown")
        assertEquals(listOf("z-ai/glm-5.3:free", "openai/gpt-oss-120b:free", "meta/llama-3.3-70b:free"), l.filter { isFree(it) && canStandIn(it) }.sortedByDescending(::strength))
        assertTrue(strength(l[0]) < 0 && strength(l[4]) > 0 && strength(l[6]) == 0)
    }

    @Test fun filmCodeGetsHelpersAndReadableErrors() {
        val code = "```js\nfunction draw(ctx, t) {\n  ctx.moveTo(1);\n}\n```"
        val sent = filmCode(code)
        assertTrue(sent.lines()[1] == "function draw(ctx, t) {" && "```" !in sent && "function eye(" in sent.lines()[0] && sent.lines().size == 5)
        java.io.File("build/film.js").writeText(sent) // run in a real browser by hand
        val e = filmError("The scene code failed: TypeError: 2 arguments required\n at draw (eval at film (about:blank:1:464), <anonymous>:5:7)", code)
        assertTrue(e, "line 2 of your code: ctx.moveTo(1);" in e)
        assertEquals("busy", filmError("busy", code))
    }

    @Test fun cloudFilesAreMadeWithoutAskingAndEditedInPlace() = runBlocking {
        val id = "A".repeat(20)
        fun file() = MockResponse().setBody("""{"id":"$id","name":"a.html","size":9,"url":"https://s.dev/f/$id/a.html"}""")
        server.enqueue(call("save_cloud_file", """{"name":"a.html","content":"<b>1</b>"}""")); server.enqueue(file()); server.enqueue(MockResponse().setBody("""{"problems":["title too dark"],"seen":true}"""))
        server.enqueue(call("edit_cloud_file", """{"id":"$id","old_text":"1","new_text":"2"}""")); server.enqueue(MockResponse().setBody("""{"content":"<b>1</b>"}""")); server.enqueue(file()); server.enqueue(MockResponse().setBody("""{"problems":[],"seen":true}"""))
        server.enqueue(text("done"))
        val ev = Ev()
        val tools = ToolRunner(SafFs(RuntimeEnvironment.getApplication().contentResolver, { emptyList() }, {}), db, http, Cloud(http, { server.url("/v1").toString() }, { "dev" }))
        Runner(llm, tools, { BUILT_IN_AGENTS }) { "sys" }.run(agent("hermes"), ep(), listOf(Msg(role = "user", content = "make a page")), ev)
        assertTrue(ev.asked.isEmpty())
        // The model hears about the defect by itself, and the second look is clean.
        assertTrue(ev.msgs[1].content, "- title too dark" in ev.msgs[1].content && "Fix the real problems" in ev.msgs[1].content)
        assertTrue(ev.msgs[3].content.endsWith(REVIEW_OK))
        assertEquals(listOf("https://s.dev/f/$id/a.html"), cloudLinks(ev.msgs[1].content))
        val r = List(8) { server.takeRequest() }
        assertEquals("/v1/files", r[1].path); assertEquals("dev", r[1].getHeader("X-Astry-Device"))
        assertEquals("/v1/review", r[2].path); assertEquals(20, JSONObject(r[2].body.readUtf8()).getString("id").length)
        assertEquals("/v1/files/$id", r[4].path)
        assertEquals("<b>2</b>", JSONObject(r[5].body.readUtf8()).getString("content"))
    }

    @Test fun pageWrittenInTheChatBecomesAFile() = runBlocking {
        val id = "B".repeat(20)
        val page = "<!DOCTYPE html>\n<html dir=\"rtl\"><head><title>نيون درفت!</title></head><body><script>const a = `x`;</script></body>\n</html>"
        fun file() = MockResponse().setBody("""{"id":"$id","name":"a.html","size":9,"url":"https://s.dev/f/$id/a.html"}""")
        val tools = ToolRunner(SafFs(RuntimeEnvironment.getApplication().contentResolver, { emptyList() }, {}), db, http, Cloud(http, { server.url("/v1").toString() }, { "dev" }))
        // This model refuses tools, so it is asked again without them.
        server.enqueue(MockResponse().setResponseCode(404).setBody("""{"error":{"message":"No endpoints found that support tool use."}}"""))
        server.enqueue(text("تفضل اللعبة:\n```html\n$page\n```\nاستمتع")); server.enqueue(file()); server.enqueue(MockResponse().setBody("""{"problems":[],"seen":true}"""))
        val ev = Ev()
        Runner(llm, tools, { BUILT_IN_AGENTS }) { "sys" }.run(agent("hermes"), ep(), listOf(Msg(role = "user", content = "x")), ev)
        assertEquals(listOf("assistant", "tool"), ev.msgs.map { it.role })
        assertFalse("<html" in ev.msgs[0].content); assertTrue("تفضل" in ev.msgs[0].content && "استمتع" in ev.msgs[0].content)
        assertEquals(listOf("https://s.dev/f/$id/a.html"), cloudLinks(ev.msgs[1].content))
        assertTrue(JSONObject(server.takeRequest().body.readUtf8()).has("tools")); assertFalse(JSONObject(server.takeRequest().body.readUtf8()).has("tools"))
        JSONObject(server.takeRequest().body.readUtf8()).let { assertEquals(page, it.getString("content")); assertEquals("نيون-درفت.html", it.getString("name")) }
        // Unfenced pages count; fragments, half pages and prose about HTML don't.
        fun saved(s: String) = pastedPage(Msg(role = "assistant", content = s))
        assertNotNull(saved(page))
        listOf("```html\n<div>x</div>\n```", "```html\n<!doctype html><html><body>", "استخدم `<html>` ثم `</html>` في الملف").forEach { assertNull(it, saved(it)) }
    }

    /** A small MCP server: sessions, both answer formats, and three kinds of tool. */
    private inner class FakeApp : okhttp3.mockwebserver.Dispatcher() {
        val calls = java.util.Collections.synchronizedList(ArrayList<String>()); var session = "s1"
        override fun dispatch(r: okhttp3.mockwebserver.RecordedRequest): MockResponse {
            if (r.getHeader("Authorization") != "Bearer good") return MockResponse().setResponseCode(401)
            val o = JSONObject(r.body.readUtf8()); val id = o.optInt("id")
            if (o.getString("method") != "initialize" && r.getHeader("Mcp-Session-Id") != session) return MockResponse().setResponseCode(404)
            fun json(s: String) = MockResponse().setHeader("Content-Type", "application/json").setBody("""{"jsonrpc":"2.0","id":$id,"result":$s}""")
            return when (o.getString("method")) {
                "initialize" -> json("""{"protocolVersion":"2025-06-18","capabilities":{}}""").setHeader("Mcp-Session-Id", session)
                "tools/list" -> json("""{"tools":[{"name":"get.issue","description":"d","inputSchema":{"type":"object","properties":{"n":{"type":"integer"}}},"annotations":{"readOnlyHint":true}},{"name":"make","inputSchema":{"type":"object"}},{"name":"drop","annotations":{"destructiveHint":true}}]}""")
                "tools/call" -> { calls += o.getJSONObject("params").toString(); MockResponse().setHeader("Content-Type", "text/event-stream").setBody("event: message\ndata: {\"jsonrpc\":\"2.0\",\"method\":\"notifications/progress\"}\n\ndata: {\"jsonrpc\":\"2.0\",\"id\":$id,\"result\":{\"content\":[{\"type\":\"text\",\"text\":\"issue 7\"}]}}\n\n") }
                else -> MockResponse().setResponseCode(202)
            }
        }
    }

    @Test fun connectedAppsWorkInARunAndAskBeforeChanging() = runBlocking {
        val site = MockWebServer(); val fake = FakeApp(); site.dispatcher = fake
        val app = Connection("a1", "Git", site.url("/mcp").toString())
        assertTrue(assertThrows(java.io.IOException::class.java) { Mcp(http, app, "bad").connect() }.message!!.contains("المفتاح"))
        val m = Mcp(http, app, "good").apply { connect() }
        assertEquals(listOf(Risk.READ, Risk.CHANGE, Risk.DELETE), m.tools.map { it.risk })
        assertEquals("a1_get_issue", m.tools[0].name)
        fake.session = "s2" // the app forgot us: the next call opens a new session by itself
        server.enqueue(call("a1_get_issue", """{"n":7}""")); server.enqueue(call("a1_make", "{}")); server.enqueue(text("ok"))
        val ev = Ev(false)
        val tools = ToolRunner(SafFs(RuntimeEnvironment.getApplication().contentResolver, { emptyList() }, {}), db, http)
        Runner(llm, tools, { BUILT_IN_AGENTS }, { listOf(m) }) { "sys" }.run(agent("hermes"), ep(), emptyList(), ev)
        assertEquals("issue 7", ev.msgs[1].content)
        assertEquals(listOf("a1_make"), ev.asked); assertEquals(1, fake.calls.size)
        assertTrue(fake.calls[0].contains("get.issue"))
        assertTrue("a1_drop" in server.takeRequest().body.readUtf8())
        site.shutdown()
    }

    @Test fun onlyTheNewestVideoSendsItsStills() {
        val f = java.io.File.createTempFile("still", ".jpg").apply { writeText("x") }.path
        val v = Attachment("a.mp4", f, frames = listOf(f, f), times = listOf(5, 65), seconds = 70)
        val back = Attachment.parse(JSONObject(v.json().toString())); assertEquals(v, back)
        val out = LlmClient.encode("s", listOf(Msg(1, "user", "one", attachments = listOf(v)), Msg(2, "user", "two", attachments = listOf(v))), "astry")
        assertTrue(out.getJSONObject(1).get("content").toString().contains("no longer attached"))
        val c = out.getJSONObject(2).getJSONArray("content")
        assertEquals(3, c.length()); assertTrue(c.getJSONObject(0).getString("text").contains("0:05, 1:05") && c.getJSONObject(0).getString("text").contains("1:10"))
    }

    private fun zip(vararg f: Pair<String, String>) = java.io.ByteArrayOutputStream().also { o ->
        java.util.zip.ZipOutputStream(o).use { z -> f.forEach { (n, t) -> z.putNextEntry(java.util.zip.ZipEntry(n)); z.write(t.toByteArray()); z.closeEntry() } }
    }.toByteArray().inputStream()

    @Test fun skillsAreReadFromTextAndZip() {
        val s = parseSkill("---\r\nname: pdf tools\ndescription: >-\n  Use for\n  PDFs\nlicense: x\n---\n# Do it\nstep", "f")
        assertEquals("pdf-tools", s.name); assertEquals("Use for PDFs", s.description); assertEquals("# Do it\nstep", s.body)
        assertEquals("a: \"b\"", parseSkill("---\nname: n\ndescription: \"a: \\\"b\\\"\"\n---\nx", "f").description)
        assertEquals("تقرير", parseSkill("# تقرير\nاكتب بإيجاز", "f").name)
        assertThrows(IllegalArgumentException::class.java) { parseSkill("---\nname: n\n---\n", "f") }
        val md = "---\nname: %s\ndescription: d\n---\nbody"
        val pack = readSkills(zip("r-1/README.md" to "no", "r-1/skills/a/SKILL.md" to md.format("a"), "r-1/skills/a/ref/x.md" to "X", "r-1/skills/a/bin" to "\u0000\u0001", "r-1/skills/b/SKILL.md" to md.format("b"), "r-1/other/SKILL.md" to md.format("c")), "z", "skills")
        assertEquals(listOf("a", "b"), pack.map { it.name }); assertEquals(mapOf("ref/x.md" to "X"), pack[0].files)
        assertEquals("a", readSkills(zip("SKILL.md" to md.format("a"), "n.txt" to "N"), "z").single().also { assertEquals(setOf("n.txt"), it.files.keys) }.name)
        assertThrows(IllegalStateException::class.java) { readSkills(zip("a.txt" to "x"), "z") }
        assertThrows(IllegalStateException::class.java) { readSkills("<!DOCTYPE html><html>".byteInputStream(), "z") }
        assertEquals("https://codeload.github.com/o/r/zip/main" to "skills/a", skillSource("github.com/o/r/tree/main/skills/a"))
        assertEquals("https://codeload.github.com/o/r/zip/main" to "skills/a", skillSource("https://github.com/o/r/blob/main/skills/a/SKILL.md"))
        assertEquals("https://codeload.github.com/o/r/zip/HEAD" to "", skillSource("https://github.com/o/r"))
        assertThrows(IllegalArgumentException::class.java) { skillSource("http://192.168.1.1/x.md") }
    }

    @Test fun agentsReadSkillsThatAreOn() = runBlocking {
        db.saveSkill(Skill(0, "Ads", "d", "make it short", mapOf("ref/a.md" to "extra"))); db.saveSkill(Skill(0, "off", "d", "x", on = false))
        db.saveSkill(Skill(0, "ads", "new", "make it short")) // same name: replaced, not doubled
        assertEquals(listOf("off", "ads"), db.skills().map { it.name })
        db.saveSkill(db.skills()[1].copy(files = mapOf("ref/a.md" to "extra")))
        val tools = ToolRunner(SafFs(RuntimeEnvironment.getApplication().contentResolver, { emptyList() }, {}), db, http)
        val out = tools.run(SKILL_TOOL, JSONObject().put("name", "/Ads"))
        assertTrue(out, "make it short" in out && "ref/a.md" in out)
        assertEquals("extra", tools.run(SKILL_TOOL, JSONObject().put("name", "ads").put("file", "ref/a.md")))
        assertTrue(tools.run(SKILL_TOOL, JSONObject().put("name", "off")).startsWith("Error"))
    }

    /** A phone that has 1.3 must keep its chats. */
    @Test fun olderDatabaseGainsSkills() {
        val app = RuntimeEnvironment.getApplication(); app.deleteDatabase("astry.db")
        app.openOrCreateDatabase("astry.db", 0, null).use { o ->
            o.execSQL("CREATE TABLE memory(id INTEGER PRIMARY KEY AUTOINCREMENT, text TEXT NOT NULL)"); o.execSQL("INSERT INTO memory(text) VALUES('kept')")
            o.execSQL("CREATE TABLE chats(id INTEGER PRIMARY KEY AUTOINCREMENT, title TEXT NOT NULL, agent TEXT NOT NULL, updated INTEGER NOT NULL)"); o.execSQL("INSERT INTO chats(title,agent,updated) VALUES('old','morphy',5)")
            o.execSQL("CREATE TABLE messages(id INTEGER PRIMARY KEY AUTOINCREMENT, chat INTEGER NOT NULL REFERENCES chats(id) ON DELETE CASCADE, role TEXT NOT NULL, content TEXT NOT NULL, extra TEXT NOT NULL)"); o.version = 1
        }
        Db(app).use { d -> assertEquals("kept", d.memories().single().text); assertTrue(d.skills().isEmpty()); d.chats().single().let { assertEquals("old", it.title); assertFalse(it.pinned); assertNull(it.projectId) } }
        app.deleteDatabase("astry.db")
    }

    @Test fun projectsAndPins() {
        val p = db.saveProject(com.astry.code.data.Project(0, "قناة", "مختصر"))
        val a = db.newChat("a", "morphy", p); val b = db.newChat("b", "morphy")
        db.pin(a, true); db.saveProject(com.astry.code.data.Project(p, "قناتي", "x"))
        assertEquals(listOf(a, b), db.chats().map { it.id }); assertEquals(p, db.chats()[0].projectId); assertEquals("قناتي", db.projects().single().name)
        db.setProject(b, p); db.deleteProject(p)
        assertEquals(2, db.chats().size); assertTrue(db.chats().all { it.projectId == null })
    }

    @Test fun databaseRoundTrip() {
        val c = db.newChat("t", "morphy")
        db.add(c, Msg(role = "user", content = "100% sure", attachments = listOf(Attachment("a.txt", text = "x"))))
        val a = db.add(c, Msg(role = "assistant", content = "yes", reasoning = "r", toolCalls = JSONArray().put(JSONObject().put("id", "1"))))
        assertEquals("a.txt", db.messages(c)[0].attachments.single().name)
        assertEquals("1", db.messages(c)[1].toolCalls!!.getJSONObject(0).getString("id"))
        assertEquals(1, db.chats("100%").size); assertEquals(0, db.chats("100_").size)
        db.deleteFrom(c, a.id); assertEquals(1, db.messages(c).size)
        db.deleteChat(c); assertEquals(0, db.messages(c).size)
    }

    @Test fun editNeedsAUniqueMatch() {
        assertEquals("a X c", ToolRunner.applyEdit("a b c", "b", "X", false))
        assertThrows(IllegalArgumentException::class.java) { ToolRunner.applyEdit("b b", "b", "X", false) }
        assertThrows(IllegalArgumentException::class.java) { ToolRunner.applyEdit("a", "z", "X", false) }
        assertEquals("X X", ToolRunner.applyEdit("b b", "b", "X", true))
    }

    @Test fun globsNamesAndText() {
        assertTrue(SafFs.globRegex("src/**/*.kt").matches("src/a/b/C.kt")); assertTrue(SafFs.globRegex("src/**/*.kt").matches("src/C.kt"))
        assertFalse(SafFs.globRegex("*.kt").matches("a/C.kt")); assertTrue(SafFs.globRegex("*.{x").matches("a.{x"))
        assertThrows(FsException::class.java) { SafFs.checkName("a/b") }
        assertNull(SafFs.decode(byteArrayOf(0x50, 0, 1))); assertNull(SafFs.decode(byteArrayOf(0xFF.toByte(), 0xFE.toByte()))); assertEquals("سلام", SafFs.decode("سلام".toByteArray()))
    }

    @Test fun plainHttpOnlyOnPrivateNetworks() {
        listOf("http://192.168.1.5:8642/v1", "http://localhost/v1", "http://10.0.2.2:1/v1", "https://a.com/v1").forEach { assertNull(it, checkUrl(it)) }
        listOf("http://a.com/v1", "http://172.32.0.1/v1", "nope").forEach { assertNotNull(it, checkUrl(it)) }
        listOf("127.0.0.1", "169.254.169.254", "::1", "fd00::1").forEach { assertTrue(it, isPrivateHost(it)) }
        assertFalse(isPrivateHost("8.8.8.8")); assertFalse(isPrivateHost("1.2.3.example"))
    }

    @Test fun astryAddressInAnyForm() {
        val full = "https://a.b.workers.dev/v1"
        listOf("a.b.workers.dev", " https://a.b.workers.dev/ ", full, "$full/").forEach { assertEquals(full, com.astry.code.llm.astryUrl(it)) }
        assertEquals("", com.astry.code.llm.astryUrl(" "))
    }

    @Test fun markdown() {
        val b = parseMarkdown("# T\n\nhello **w**\n- a\n  - b\n1. c\n\n| x | y |\n|---|---|\n| 1 | 2 |\n\n```kt\nval a = 1\n")
        assertEquals(listOf("Head", "Para", "Item", "Item", "Item", "Table", "Code"), b.map { it.javaClass.simpleName })
        assertEquals("val a = 1\n", (b.last() as Block.Code).code)
        assertEquals("w and code", inline("**w** and `code`").text)
        assertEquals("2 * 3 * 4 snake_case_name", inline("2 * 3 * 4 snake_case_name").text)
    }

    @Test fun arabicLinesStayRightToLeft() {
        val rtl = androidx.compose.ui.text.style.TextDirection.Rtl
        listOf("`code` داخلي", "Kotlin لغة حديثة وسهلة", "مرحبا").forEach { assertEquals(it, rtl, com.astry.code.ui.direction(it)) }
        listOf("The word سلام means peace in Arabic", "plain", "42").forEach { assertNotEquals(it, rtl, com.astry.code.ui.direction(it)) }
    }

    @Test fun sixteenDistinctAgents() {
        assertEquals(16, BUILT_IN_AGENTS.map { it.id }.toSet().size)
        BUILT_IN_AGENTS.forEach { assertTrue(it.id, ALL_TOOLS.containsAll(it.tools)) }
    }
}
