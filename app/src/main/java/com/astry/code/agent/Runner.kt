package com.astry.code.agent

import com.astry.code.data.Agent
import com.astry.code.data.Msg
import com.astry.code.data.objects
import com.astry.code.data.str
import com.astry.code.llm.Endpoint
import com.astry.code.llm.LlmClient
import com.astry.code.llm.parseArgs
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import org.json.JSONObject

data class Approval(val agent: Agent, val tool: Tool, val args: JSONObject)

interface RunEvents {
    fun onDelta(text: String, reasoning: String)
    suspend fun onMessage(m: Msg)
    /** Asked before every changing tool; the implementation applies the user's autonomy setting. */
    suspend fun approve(a: Approval): Boolean
}

/** The agent loop: ask the model, run the tools it calls, feed results back, repeat until it answers. */
class Runner(private val llm: LlmClient, private val tools: ToolRunner, private val agents: () -> List<Agent>, private val system: suspend (Agent) -> String) {

    suspend fun run(agent: Agent, endpoint: Endpoint, start: List<Msg>, ev: RunEvents, nested: Boolean = false): Msg {
        val history = start.toMutableList()
        // One level of delegation only, so agents can't call each other in circles.
        val allowed = if (nested) agent.tools - "ask_agent" - "save_memory" else agent.tools
        val schemas = toolSchemas(allowed)
        val prompt = system(agent)
        var broken = 0
        repeat(MAX_STEPS) {
            val reply = llm.chat(endpoint, prompt, history, schemas, ev::onDelta)
            ev.onMessage(reply); history += reply
            val calls = reply.toolCalls.objects()
            if (calls.isEmpty()) return reply
            broken = if (calls.any { args(it) != null }) 0 else broken + 1
            val quick = calls.all { TOOL[it.getJSONObject("function").getString("name")]?.risk == Risk.READ }
            val results = if (quick) coroutineScope { calls.map { c -> async { exec(agent, endpoint, c, allowed, ev) } }.awaitAll() }
            else calls.map { exec(agent, endpoint, it, allowed, ev) }
            results.forEach { ev.onMessage(it); history += it }
            if (broken == 3) return Msg(role = "assistant", error = "لم يستطع النموذج إكمال طلب الأداة بعد 3 محاولات. اطلب العمل على أجزاء أصغر، أو اختر نموذجاً أقوى مثل ASTRY Pro.").also { ev.onMessage(it) }
        }
        return Msg(role = "assistant", error = "وصل الوكيل إلى حد $MAX_STEPS خطوة. اكتب «أكمل» ليتابع.").also { ev.onMessage(it) }
    }

    private fun args(call: JSONObject): JSONObject? = parseArgs(call.getJSONObject("function").getString("arguments").ifBlank { "{}" })

    private suspend fun exec(agent: Agent, endpoint: Endpoint, call: JSONObject, allowed: Set<String>, ev: RunEvents): Msg {
        val f = call.getJSONObject("function")
        val name = f.getString("name")
        val args = args(call)
        val tool = TOOL[name]
        val out = when {
            tool == null || name !in allowed -> "Error: tool '$name' is not available to you."
            args == null -> "Error: this call arrived incomplete, so nothing was done. Send it again. If it was cut off for its length, first save a shorter working version, then extend it with several edits."
            tool.risk >= Risk.CHANGE && !ev.approve(Approval(agent, tool, args)) -> "The user declined this action. Do not retry it; ask what they want instead."
            name == "ask_agent" -> delegate(endpoint, args, ev)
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

    private companion object { const val MAX_STEPS = 40 }
}
