package com.astry.code.agent

import com.astry.code.BuildConfig
import com.astry.code.data.objects
import com.astry.code.data.str
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit

/** An app the user connected: a server that speaks the Model Context Protocol over HTTP. */
data class Connection(val id: String, val name: String, val url: String) {
    fun json(): JSONObject = JSONObject().put("id", id).put("name", name).put("url", url)

    companion object { fun parse(o: JSONObject) = Connection(o.getString("id"), o.getString("name"), o.getString("url")) }
}

/** Talks to one connected app. The key goes to that address only: redirects are off. */
class Mcp(http: OkHttpClient, val app: Connection, private val key: String) {
    private val http = http.newBuilder().followRedirects(false).readTimeout(90, TimeUnit.SECONDS).build()
    private var session: String? = null
    private var version: String? = null
    private var ids = 0
    /** Tools by the name the model sees, with the name the app knows. */
    private var names: Map<String, String> = emptyMap()
    @Volatile var tools: List<Tool> = emptyList(); private set

    private class SessionLost : IOException()

    private fun post(body: JSONObject, id: Int?): JSONObject? {
        val r = Request.Builder().url(app.url).header("Accept", "application/json, text/event-stream")
        if (key.isNotEmpty()) r.header("Authorization", if (' ' in key) key else "Bearer $key")
        session?.let { r.header("Mcp-Session-Id", it) }
        version?.let { r.header("MCP-Protocol-Version", it) }
        http.newCall(r.post(body.toString().toRequestBody("application/json".toMediaType())).build()).execute().use { x ->
            if (x.code == 404 && session != null) throw SessionLost()
            if (!x.isSuccessful) throw IOException(
                when (x.code) {
                    401, 403 -> "رفض ${app.name} المفتاح، أو أن الصلاحية ناقصة."
                    404, 405 -> "رابط ${app.name} ليس رابط MCP صحيحاً."
                    else -> "رد ${app.name} بخطأ ${x.code}."
                },
            )
            x.header("Mcp-Session-Id")?.let { session = it }
            if (id == null) return null
            val src = x.body!!.source()
            fun answer(s: String) = runCatching { JSONObject(s) }.getOrNull()?.takeIf { it.optInt("id", -1) == id && (it.has("result") || it.has("error")) }
            if (!x.header("Content-Type").orEmpty().contains("event-stream")) return answer(src.readUtf8()) ?: throw IOException("رد ${app.name} بصيغة غير متوقعة.")
            val data = StringBuilder()
            while (true) {
                val line = src.readUtf8Line()
                if (line != null && line.startsWith("data:")) { data.append(line.substring(5).removePrefix(" ")).append('\n'); continue }
                if (line.isNullOrEmpty()) { answer(data.toString())?.let { return it }; data.clear() }
                if (line == null) throw IOException("انقطع رد ${app.name}.")
            }
        }
    }

    private fun ask(method: String, params: JSONObject): JSONObject {
        val id = ++ids
        val o = post(JSONObject().put("jsonrpc", "2.0").put("id", id).put("method", method).put("params", params), id)!!
        o.optJSONObject("error")?.let { throw IOException("${app.name}: ${it.str("message") ?: "error"}") }
        return o.getJSONObject("result")
    }

    /** Opens a session and learns the app's tools. */
    @Synchronized fun connect() {
        session = null; version = null
        val r = ask("initialize", JSONObject().put("protocolVersion", "2025-06-18").put("capabilities", JSONObject()).put("clientInfo", JSONObject().put("name", "ASTRYcode").put("version", BuildConfig.VERSION_NAME)))
        version = r.str("protocolVersion")
        post(JSONObject().put("jsonrpc", "2.0").put("method", "notifications/initialized"), null)
        val all = ArrayList<JSONObject>()
        var cursor: String? = null
        do {
            val p = ask("tools/list", JSONObject().apply { if (cursor != null) put("cursor", cursor) })
            all += p.optJSONArray("tools").objects(); cursor = p.str("nextCursor")
        } while (!cursor.isNullOrEmpty() && all.size < MAX_TOOLS)
        val seen = LinkedHashMap<String, String>()
        tools = all.take(MAX_TOOLS).map { t ->
            val own = t.getString("name")
            val name = "${app.id}_${own.replace(Regex("[^\\w-]"), "_")}".take(64)
            seen[name] = own
            val hint = t.optJSONObject("annotations")
            Tool(
                name, "${app.name}: ${t.str("title") ?: hint?.str("title") ?: own}",
                when { hint?.optBoolean("readOnlyHint") == true -> Risk.READ; hint?.optBoolean("destructiveHint") == true -> Risk.DELETE; else -> Risk.CHANGE },
                "[${app.name}] " + t.str("description").orEmpty().take(400), emptyList(),
                t.optJSONObject("inputSchema") ?: JSONObject().put("type", "object").put("properties", JSONObject()),
            )
        }.distinctBy { it.name }
        names = seen
    }

    @Synchronized fun call(name: String, args: JSONObject): String {
        val p = JSONObject().put("name", names[name] ?: return "Error: tool '$name' no longer exists").put("arguments", args)
        val r = try { ask("tools/call", p) } catch (_: SessionLost) { connect(); ask("tools/call", p) }
        val text = r.optJSONArray("content").objects().joinToString("\n") { it.str("text") ?: it.optJSONObject("resource")?.str("text") ?: "[${it.str("type")}]" }
            .ifBlank { r.optJSONObject("structuredContent")?.toString() ?: "Done" }
        return (if (r.optBoolean("isError")) "Error: " else "") + text.take(ToolRunner.MAX_OUT)
    }

    private companion object { const val MAX_TOOLS = 40 }
}
