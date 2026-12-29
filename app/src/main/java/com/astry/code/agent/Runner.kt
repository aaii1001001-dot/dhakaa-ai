package com.astry.code.agent

import com.astry.code.data.Agent
import com.astry.code.data.Msg
import com.astry.code.data.objects
import com.astry.code.data.str
import com.astry.code.llm.Endpoint
import com.astry.code.llm.LlmClient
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
        repeat(MAX_STEPS) {
            val reply = llm.chat(endpoint, prompt, history, schemas, ev::onDelta)
            ev.onMessage(reply); history += reply
            val calls = reply.toolCalls.objects()
            if (calls.isEmpty()) return reply
            val quick = calls.all { TOOL[it.getJSONObject("function").getString("name")]?.risk == Risk.READ }
            val results = if (quick) coroutineScope { calls.map { c -> async { exec(agent, endpoint, c, allowed, ev) } }.awaitAll() }
            else calls.map { exec(agent, endpoint, it, allowed, ev) }
            results.forEach { ev.onMessage(it); history += it }
        }
        return Msg(role = "assistant", error = "وصل الوكيل إلى حد $MAX_STEPS خطوة. اكتب «أكمل» ليتابع.").also { ev.onMessage(it) }
    }

    private suspend fun exec(agent: Agent, endpoint: Endpoint, call: JSONObject, allowed: Set<String>, ev: RunEvents): Msg {
        val f = call.getJSONObject("function")
        val name = f.getString("name")
        val args = runCatching { JSONObject(f.getString("arguments").ifBlank { "{}" }) }.getOrNull()
        val tool = TOOL[name]
        val out = when {
            tool == null || name !in allowed -> "Error: tool '$name' is not available to you."
            args == null -> "Error: the arguments are not valid JSON. Send the call again."
            tool.risk != Risk.READ && !ev.approve(Approval(agent, tool, args)) -> "The user declined this action. Do not retry it; ask what they want instead."
            name == "ask_agent" -> delegate(endpoint, args, ev)
            else -> tools.run(name, args)
        }
        return Msg(role = "tool", content = out, toolCallId = call.getString("id"), toolName = name)
    }

    private suspend fun delegate(endpoint: Endpoint, a: JSONObject, ev: RunEvents): String {
        val target = agents().firstOrNull { it.id == a.str("agent") } ?: return "Error: unknown agent. Available: " + agents().joinToString { it.id }
        val task = a.str("task") ?: return "Error: missing task"
        // Only approvals reach the user; the sub-run's own messages stay out of the chat.
        val quiet = object : RunEvents {
            override fun onDelta(text: String, reasoning: String) = Unit
            override suspend fun onMessage(m: Msg) = Unit
            override suspend fun approve(a: Approval) = ev.approve(a)
        }
        return try {
            run(target, endpoint, listOf(Msg(role = "user", content = task)), quiet, nested = true).let { it.content.ifBlank { it.error ?: "(no answer)" } }
        } catch (e: java.io.IOException) {
            "Error: ${e.message}"
        }
    }

    private companion object { const val MAX_STEPS = 40 }
}
