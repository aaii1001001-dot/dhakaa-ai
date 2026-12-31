package com.astry.code.agent

import com.astry.code.data.str
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit

private val LINK = Regex("""https?://[^\s"]+/f/[\w-]{20}/[^\s"]+""")

const val REVIEW_OK = "Review: no visible problems."

/** Links to cloud files inside a tool result. */
fun cloudLinks(s: String): List<String> = LINK.findAll(s).map { it.value }.toList()

/** Files and films made on the ASTRY server, whose address ends in /v1. They work with every model, not only the built-in ones. */
class Cloud(http: OkHttpClient, private val base: () -> String, private val device: () -> String) {
    // A film can take over a minute to render.
    private val http = http.newBuilder().followRedirects(false).readTimeout(150, TimeUnit.SECONDS).writeTimeout(60, TimeUnit.SECONDS).build()

    private fun call(path: String, body: JSONObject? = null): JSONObject {
        val r = Request.Builder().url(base().trimEnd('/') + path).header("X-Astry-Device", device())
        if (body != null) r.post(body.toString().toRequestBody("application/json".toMediaType()))
        http.newCall(r.build()).execute().use { x ->
            val o = runCatching { JSONObject(x.body!!.string()) }.getOrNull()
            if (!x.isSuccessful || o == null) throw IOException(o?.optJSONObject("error")?.str("message") ?: "the ASTRY server answered ${x.code}")
            return o
        }
    }

    private fun done(o: JSONObject) = "Saved ${o.getString("name")} (${o.getLong("size")} bytes)\nid: ${o.getString("id")}\nurl: ${o.getString("url")}"

    fun save(name: String?, content: String, id: String?): String =
        done(call("/files", JSONObject().put("content", content).apply { if (name != null) put("name", name); if (!id.isNullOrBlank()) put("id", id) }))

    fun read(id: String): String {
        require(id.matches(Regex("[\\w-]{20}"))) { "not a cloud file id" }
        return call("/files/$id").getString("content")
    }

    fun review(id: String): String {
        val o = call("/review", JSONObject().put("id", id))
        val p = o.getJSONArray("problems").let { l -> List(l.length()) { l.getString(it) } }
        return when {
            p.isNotEmpty() -> "Review of the finished file, as it looks on a phone:\n" + p.joinToString("\n") { "- $it" }
            o.getBoolean("seen") -> REVIEW_OK
            else -> "Review: the measurements found no problem, but the picture could not be looked at."
        }
    }

    fun video(a: JSONObject): String {
        val code = a.str("code").orEmpty()
        val body = JSONObject().apply { listOf("name", "seconds", "width", "height", "fps").forEach { k -> if (a.has(k)) put(k, a.get(k)) } }.put("code", filmCode(code))
        return try { done(call("/video", body)) } catch (e: IOException) { throw IOException(filmError(e.message.orEmpty(), code)) }
    }
}
