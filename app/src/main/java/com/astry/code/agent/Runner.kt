package com.astry.code.agent

import com.astry.code.data.Agent
import com.astry.code.data.Msg
import com.astry.code.data.objects
import com.astry.code.data.str
import com.astry.code.llm.Endpoint
import com.astry.code.llm.LlmClient
import com.astry.code.llm.LlmException
import com.astry.code.llm.parseArgs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import org.json.JSONObject

data class Approval(val agent: Agent, val tool: Tool, val args: JSONObject)

interface RunEvents {
    fun onDelta(text: String, reasoning: String)
    suspend fun onMessage(m: Msg)
    /** Asked before every changing tool; the implementation applies the user's autonomy setting. */
    suspend fun approve(a: Approval): Boolean
    /** The chosen model could not answer; the rest of the turn uses [to]. */
    fun onSwitch(to: Endpoint) = Unit
}

private val PAGE = Regex("(?:```[\\w-]*[ \\t]*\\r?\\n)?((?:<!doctype html[^>]*>\\s*)?<html[\\s>].*?</html>)[ \\t]*(?:\\r?\\n```|(?=\\s*(?:\\n|$)))", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
private val TITLE = Regex("<title>([^<]{1,60})</title>", RegexOption.IGNORE_CASE)

/** Some models write a whole page in the chat instead of calling the tool. The page becomes that call, so the user still gets a file. */
internal fun pastedPage(m: Msg): Msg? {
    if (m.toolCalls != null || m.error != null) return null
    val hit = PAGE.findAll(m.content).lastOrNull() ?: return null
    val code = hit.groupValues[1]
    val title = TITLE.find(code)?.groupValues?.get(1)?.replace(Regex("[^\\p{L}\\p{N} _-]"), "")?.trim()?.replace(Regex("\\s+"), "-").orEmpty()
    val args = JSONObject().put("name", title.ifEmpty { "page" } + ".html").put("content", code)
    val call = JSONObject().put("id", "call_${System.nanoTime()}").put("type", "function").put("function", JSONObject().put("name", "save_cloud_file").put("arguments", args.toString()))
    return m.copy(content = m.content.removeRange(hit.range).trim(), toolCalls = org.json.JSONArray().put(call))
}

/** The agent loop: ask the model, run the tools it calls, feed results back, repeat until it answers. */
class Runner(private val llm: LlmClient, private val tools: ToolRunner, private val agents: () -> List<Agent>, private val apps: () -> List<Mcp> = { emptyList() }, private val backups: suspend (Endpoint) -> List<Endpoint> = { emptyList() }, private val system: suspend (Agent) -> String) {

    suspend fun run(agent: Agent, first: Endpoint, start: List<Msg>, ev: RunEvents, nested: Boolean = false): Msg {
        var endpoint = first
        val history = start.toMutableList()
        // One level of delegation only, so agents can't call each other in circles.
        val allowed = if (nested) agent.tools - "ask_agent" - "save_memory" else agent.tools
        // An agent limited to reading gets only the reading tools of the connected apps.
        val linked = apps().flatMap { m -> m.tools.filter { it.risk == Risk.READ || "save_cloud_file" in agent.tools }.map { it to m } }.associateBy { it.first.name }
        val schemas = toolSchemas(allowed, linked.values.map { it.first })
        val reviews = HashMap<String, Int>()
        val prompt = system(agent)
        var broken = 0
        repeat(MAX_STEPS) {
            val answer = try {
                llm.chat(endpoint, prompt, history, schemas, ev::onDelta)
            } catch (x: LlmException) {
                val (next, m) = instead(endpoint, x, prompt, history, schemas, ev) ?: throw x
                endpoint = next
                m
            }
            val pasted = if ("save_cloud_file" in allowed) pastedPage(answer) else null
            val reply = pasted ?: answer
            ev.onMessage(reply); history += reply
            val calls = reply.toolCalls.objects()
            if (calls.isEmpty()) return reply
            broken = if (calls.any { args(it) != null }) 0 else broken + 1
            val quick = calls.all { it.getJSONObject("function").getString("name").let { n -> TOOL[n] ?: linked[n]?.first }?.risk == Risk.READ }
            val results = if (quick) coroutineScope { calls.map { c -> async { exec(agent, endpoint, c, allowed, linked, ev) } }.awaitAll() }
            else reviewed(calls.map { exec(agent, endpoint, it, allowed, linked, ev) }, reviews)
            results.forEach { ev.onMessage(it); history += it }
            // The page is delivered and nothing is wrong with it, so there is nothing left to ask the model.
            if (pasted != null && results.none { it.content.startsWith("Error:") || "\n- " in it.content }) return reply
            if (broken == 3) return Msg(role = "assistant", error = "لم يستطع النموذج إكمال طلب الأداة بعد 3 محاولات. اطلب العمل على أجزاء أصغر، أو اختر نموذجاً أقوى مثل ASTRY Pro.").also { ev.onMessage(it) }
        }
        return Msg(role = "assistant", error = "وصل الوكيل إلى حد $MAX_STEPS خطوة. اكتب «أكمل» ليتابع.").also { ev.onMessage(it) }
    }

    /** Tries the backups in turn. Null when this failure isn't one another model could avoid, or when none of them answered. */
    private suspend fun instead(e: Endpoint, x: LlmException, prompt: String, history: List<Msg>, schemas: org.json.JSONArray, ev: RunEvents): Pair<Endpoint, Msg>? {
        if (x.status !in SWITCH && x.status !in 500..599) return null
        for (b in backups(e)) {
            ev.onDelta("", "")
            ev.onSwitch(b)
            try { return b to llm.chat(b, prompt, history, schemas, ev::onDelta) } catch (_: LlmException) { }
        }
        ev.onSwitch(e)
        return null
    }

    /** Looks at every page and film just made or changed, once per step, so the model hears about defects before the user sees them. */
    private suspend fun reviewed(results: List<Msg>, times: HashMap<String, Int>): List<Msg> {
        val out = results.toMutableList()
        val last = LinkedHashMap<String, Int>()
        results.forEachIndexed { i, m -> if (m.toolName in MAKERS) cloudLinks(m.content).forEach { last[it] = i } }
        for ((link, i) in last) {
            val n = times.merge(link.substringBeforeLast('/'), 1, Int::plus)!!
            if (n > MAX_REVIEWS) continue
            val r = tools.review(link) ?: continue
            val next = when {
                "\n- " !in r -> ""
                n < MAX_REVIEWS -> "\nFix the real problems now, then answer. Ignore a line that is wrong or intended."
                else -> "\nThis was the last review. Tell the user plainly about anything still wrong."
            }
            out[i] = out[i].copy(content = out[i].content + "\n\n" + r + next)
        }
        return out
    }

    private fun args(call: JSONObject): JSONObject? = parseArgs(call.getJSONObject("function").getString("arguments").ifBlank { "{}" })

    private suspend fun exec(agent: Agent, endpoint: Endpoint, call: JSONObject, allowed: Set<String>, linked: Map<String, Pair<Tool, Mcp>>, ev: RunEvents): Msg {
        val f = call.getJSONObject("function")
        val name = f.getString("name")
        val args = args(call)
        val tool = TOOL[name] ?: linked[name]?.first
        val out = when {
            tool == null || (name !in allowed && name !in linked) -> "Error: tool '$name' is not available to you."
            args == null -> "Error: this call arrived incomplete, so nothing was done. Send it again. If it was cut off for its length, first save a shorter working version, then extend it with several edits."
            tool.risk >= Risk.CHANGE && !ev.approve(Approval(agent, tool, args)) -> "The user declined this action. Do not retry it; ask what they want instead."
            name == "ask_agent" -> delegate(endpoint, args, ev)
            name in linked -> withContext(Dispatchers.IO) {
                try { linked.getValue(name).second.call(name, args) } catch (e: CancellationException) { throw e } catch (e: Exception) { "Error: ${e.message ?: e.javaClass.simpleName}" }
            }
            else -> tools.run(name, args)
        }
        return Msg(role = "tool", content = out, toolCallId = call.getString("id"), toolName = name)
    }

    private suspend fun delegate(endpoint: Endpoint, a: JSONObject, ev: RunEvents): String {
        val target = agents().firstOrNull { it.id == a.str("agent") } ?: return "Error: unknown agent. Available: " + agents().joinToString { it.id }
        val task = a.str("task") ?: return "Error: missing task"
        val made = LinkedHashMap<String, String>() // a file edited many times is listed once
        // Only approvals reach the user; the sub-run's own messages stay out of the chat.
        val quiet = object : RunEvents {
            override fun onDelta(text: String, reasoning: String) = Unit
            override suspend fun onMessage(m: Msg) { if (m.role == "tool") cloudLinks(m.content).forEach { made[it.substringBeforeLast('/')] = it } }
            override suspend fun approve(a: Approval) = ev.approve(a)
        }
        return try {
            run(target, endpoint, listOf(Msg(role = "user", content = task)), quiet, nested = true).let { it.content.ifBlank { it.error ?: "(no answer)" } } +
                made.values.joinToString("") { "\nurl: $it" }
        } catch (e: java.io.IOException) {
            "Error: ${e.message}"
        }
    }

    internal companion object { const val MAX_STEPS = 40; const val MAX_REVIEWS = 3; private val SWITCH = setOf(402, 404, 429, LlmClient.CUT); val MAKERS = setOf("save_cloud_file", "edit_cloud_file", "make_video") }
}
