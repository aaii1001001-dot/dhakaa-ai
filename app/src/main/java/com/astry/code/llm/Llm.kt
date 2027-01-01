package com.astry.code.llm

import android.util.Base64
import com.astry.code.BuildConfig
import com.astry.code.data.Msg
import com.astry.code.data.objects
import com.astry.code.data.str
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit

/** Null unless [s] is one complete JSON object. Android's parser alone would accept text after it. */
fun parseArgs(s: String): JSONObject? = runCatching {
    val t = org.json.JSONTokener(s)
    (t.nextValue() as? JSONObject)?.takeIf { t.nextClean() == '\u0000' }
}.getOrNull()

data class Provider(val id: String, val name: String, val url: String, val keyUrl: String = "", val needsKey: Boolean = true)

/** The built-in model used until another is chosen, served by the worker in `server/`. */
const val ASTRY_MODEL = "ASTRY Nova 1.0"

val PROVIDERS = listOf(
    Provider("astry", "ASTRY", BuildConfig.ASTRY_URL, needsKey = false),
    Provider("caesar", "\u200FASTRY سيزر", "https://api.apinex.bond/v1", "https://apinex.bond/keys"),
    Provider("opencode", "OpenCode Zen", "https://opencode.ai/zen/v1", "https://opencode.ai/auth"),
    Provider("nous", "Nous (Hermes)", "https://inference-api.nousresearch.com/v1", "https://portal.nousresearch.com"),
    Provider("openrouter", "OpenRouter", "https://openrouter.ai/api/v1", "https://openrouter.ai/keys"),
    Provider("anthropic", "Claude (Anthropic)", "https://api.anthropic.com/v1", "https://console.anthropic.com/settings/keys"),
    Provider("openai", "OpenAI", "https://api.openai.com/v1", "https://platform.openai.com/api-keys"),
    Provider("gemini", "Google Gemini", "https://generativelanguage.googleapis.com/v1beta/openai", "https://aistudio.google.com/apikey"),
    Provider("deepseek", "DeepSeek", "https://api.deepseek.com/v1", "https://platform.deepseek.com/api_keys"),
    Provider("groq", "Groq", "https://api.groq.com/openai/v1", "https://console.groq.com/keys"),
    Provider("nvidia", "NVIDIA", "https://integrate.api.nvidia.com/v1", "https://build.nvidia.com/settings/api-keys"),
    Provider("mistral", "Mistral", "https://api.mistral.ai/v1", "https://console.mistral.ai/api-keys"),
    Provider("cerebras", "Cerebras", "https://api.cerebras.ai/v1", "https://cloud.cerebras.ai"),
    Provider("xai", "Grok (xAI)", "https://api.x.ai/v1", "https://console.x.ai"),
    Provider("huggingface", "Hugging Face", "https://router.huggingface.co/v1", "https://huggingface.co/settings/tokens"),
    Provider("custom", "خادمك الخاص", "", needsKey = false),
)

/** A model shown under ASTRY's name. [id] is what APInex calls it and [base] is what it is, which the app always shows. */
data class Caesar(val name: String, val id: String, val base: String, val about: String)

/** The names begin with a mark that keeps "ASTRY" first on a right-to-left line. All accept tools, and images unless it says otherwise, by the provider's public catalogue. */
val CAESARS = listOf(
    Caesar("\u200FASTRY سيزر 1.3", "free/glm-5.3-flash", "GLM 5.3 Flash", "سريع · مجاني"),
    Caesar("\u200FASTRY سيزر 1.5", "free/qwen-3.8-max", "Qwen 3.8 Max", "متوسط · مجاني"),
    Caesar("\u200FASTRY سيزر 5.5", "free/kimi-k3", "Kimi K3", "قوي · مجاني"),
    Caesar("\u200FASTRY سيزر 6.8", "glm-5.4", "GLM 5.4", "الأقوى · مدفوع من رصيدك"),
    Caesar("\u200FASTRY أوكتافيوس 1.0", "free/glm-5.3", "GLM 5.3", "الأقوى في الكود · مجاني · لا يرى الصور"),
    Caesar("\u200FASTRY نيرو 1.0", "free/deepseek-v4-pro-0813", "DeepSeek V4 Pro", "كود وتفكير · مجاني · لا يرى الصور"),
    Caesar("\u200FASTRY صقر 1.0", "free/deepseek-v4.1-flash-1214", "DeepSeek V4.1 Flash", "سريع ومتوازن · مجاني"),
    Caesar("\u200FASTRY تيتان 1.0", "free/hy4", "HY 4", "مهام طويلة · مجاني"),
    Caesar("\u200FASTRY ماركوس 1.0", "free/kimi-k2.8", "Kimi K2.8", "وكلاء وأدوات · مجاني"),
    Caesar("\u200FASTRY ليث 1.0", "free/mimo-v2.6-pro", "MiMo V2.6 Pro", "استخدام يومي · مجاني"),
    Caesar("\u200FASTRY رعد 1.0", "free/minimax-m3", "MiniMax M3", "كتابة وأفكار · مجاني"),
    Caesar("\u200FASTRY برق 1.0", "free/hy4.1-flash", "Hy 4.1 Flash", "سريع وموفّر · مجاني"),
    Caesar("\u200FASTRY ومضة 1.0", "free/minimax-m3.1-flash", "MiniMax M3.1 Flash", "سريع وموفّر · مجاني"),
    Caesar("\u200FASTRY شهاب 1.0", "free/mimo-v2.6-flash", "MiMo V2.6 Flash", "ردود سريعة · مجاني"),
    Caesar("\u200FASTRY أطلس 1.0", "free/qwen4-35B-A3B", "Qwen4 35B", "خفيف وموفّر · مجاني"),
)

/** Free there under their makers' names, so they are listed even when the provider's list can't be read. */
val CAESAR_MORE = listOf("free/claude-opus-4.6", "free/claude-sonnet-4.6", "free/gemini-3.1-pro", "free/gemini-3.8-flash", "free/gpt-6-luna", "free/muse-spark-1.3")
const val CAESAR = "\u200FASTRY سيزر 5.5"

fun caesar(model: String) = CAESARS.firstOrNull { it.name == model }

/** Where a request goes. */
data class Endpoint(val provider: Provider, val url: String, val key: String, val model: String, val effort: Int = 0, val device: String = "")

class LlmException(message: String, val status: Int = 0) : IOException(message)

/** Accepts the server address as Cloudflare shows it: with or without the scheme and the /v1 path. */
fun astryUrl(s: String): String {
    val t = s.trim().trimEnd('/')
    if (t.isEmpty()) return ""
    val u = if ("://" in t) t else "https://$t"
    return if (u.endsWith("/v1")) u else "$u/v1"
}

/** Returns an Arabic explanation when [url] can't be used. Plain http is only for the user's own network. */
fun checkUrl(url: String): String? {
    val u = url.toHttpUrlOrNull() ?: return "الرابط غير صحيح. مثال: https://example.com/v1"
    return if (!u.isHttps && !isPrivateHost(u.host)) "استخدم https. الاتصال غير المشفر مسموح فقط لخادم داخل شبكتك." else null
}

fun isPrivateHost(h: String): Boolean {
    if (h == "localhost" || h.endsWith(".local") || h.endsWith(".internal")) return true
    if (':' in h) return h == "::1" || h == "::" || h.startsWith("fc") || h.startsWith("fd") || h.startsWith("fe80") || h.startsWith("::ffff")
    val p = h.split('.').map { it.toIntOrNull() ?: return false }
    if (p.size != 4) return false
    return p[0] == 10 || p[0] == 127 || p[0] == 0 || (p[0] == 172 && p[1] in 16..31) || (p[0] == 192 && p[1] == 168) ||
        (p[0] == 169 && p[1] == 254) || (p[0] == 100 && p[1] in 64..127)
}

/** Streams chat completions with tool calls from any OpenAI-compatible server. */
class LlmClient(base: OkHttpClient) {
    // Redirects are off so an API key header is never replayed to another host.
    private val http = base.newBuilder().followRedirects(false).connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(180, TimeUnit.SECONDS).build()

    private fun request(e: Endpoint, path: String) = Request.Builder().url(e.url.trimEnd('/') + path).apply {
        // A random id made by this app, used by the ASTRY server only to count its daily free requests.
        if (e.provider.id == "astry" && e.device.isNotEmpty()) header("X-Astry-Device", e.device)
        if (e.key.isNotEmpty()) {
            if (e.provider.id == "anthropic" && path == "/models") {
                header("x-api-key", e.key); header("anthropic-version", "2023-06-01")
            } else header("Authorization", "Bearer ${e.key}")
        }
    }

    private suspend fun <T> call(req: Request, use: suspend (Response) -> T): T = withContext(Dispatchers.IO) {
        val c = http.newCall(req)
        // The blocking read can't see coroutine cancellation, so a sibling aborts the socket when "stop" is pressed.
        val watcher = launch(Dispatchers.Default) { try { awaitCancellation() } finally { c.cancel() } }
        try {
            c.execute().use { use(it) }
        } catch (x: CancellationException) {
            throw x
        } catch (x: LlmException) {
            throw x
        } catch (x: IOException) {
            ensureActive()
            throw LlmException("تعذّر الاتصال بالخادم. تحقق من الإنترنت ثم أعد المحاولة. (${x.message ?: x.javaClass.simpleName})", CUT)
        } finally {
            watcher.cancel()
        }
    }

    suspend fun models(e: Endpoint): List<String> = call(request(e, "/models").build()) { r ->
        if (!r.isSuccessful) throw failure(r, e)
        val body = r.body!!.string()
        val list = runCatching { JSONObject(body).getJSONArray("data").objects().mapNotNull { it.str("id") } }.getOrNull()
            ?: throw LlmException("الخادم رد بصيغة غير متوقعة لقائمة النماذج.")
        list.distinct().sorted()
    }

    /** Streams one assistant turn. [onDelta] receives the text and reasoning accumulated so far. */
    suspend fun chat(e: Endpoint, system: String, history: List<Msg>, tools: JSONArray, onDelta: (String, String) -> Unit): Msg {
        val body = JSONObject().put("model", caesar(e.model)?.id ?: e.model).put("stream", true).put("messages", encode(system, history, e.provider.id))
        if (tools.length() > 0) body.put("tools", tools)
        if (e.effort > 0) body.put("reasoning_effort", if (e.effort == 1) "medium" else "high")
        return try {
            send(e, body, onDelta)
        } catch (x: LlmException) {
            // Some free models can't call tools at all. They can still answer, and a page they write is saved by the runner.
            if (x.status in setOf(400, 404) && body.has("tools") && NO_TOOLS.containsMatchIn(x.message.orEmpty())) {
                body.remove("tools")
                return send(e, body, onDelta)
            }
            // Models without adjustable thinking reject the parameter; the request is still valid without it.
            if (x.status != 400 || !body.has("reasoning_effort") || !Regex("reasoning|effort|think", RegexOption.IGNORE_CASE).containsMatchIn(x.message.orEmpty())) throw x
            body.remove("reasoning_effort")
            send(e, body, onDelta)
        }
    }

    /** The phone drops connections when it changes networks, and some servers close a stream half-way. Nothing has run by then, so asking again is safe. */
    private suspend fun send(e: Endpoint, body: JSONObject, onDelta: (String, String) -> Unit): Msg {
        repeat(2) {
            try { return sendOnce(e, body, onDelta) } catch (x: LlmException) { if (x.status != CUT) throw x }
            onDelta("", "")
            delay(RETRY_MS * (it + 1))
        }
        return sendOnce(e, body, onDelta)
    }

    private suspend fun sendOnce(e: Endpoint, body: JSONObject, onDelta: (String, String) -> Unit): Msg {
        val req = request(e, "/chat/completions").header("Accept", "text/event-stream")
            .post(body.toString().toRequestBody("application/json".toMediaType())).build()
        return call(req) { r ->
            if (!r.isSuccessful) throw failure(r, e)
            val acc = Accumulator()
            val src = r.body!!.source()
            var finished = false
            while (true) {
                currentCoroutineContext().ensureActive()
                val line = src.readUtf8Line() ?: break
                if (!line.startsWith("data:")) continue
                val data = line.substring(5).trim()
                if (data == "[DONE]") { finished = true; break }
                val o = runCatching { JSONObject(data) }.getOrNull() ?: continue
                o.opt("error")?.takeIf { it != JSONObject.NULL }?.let { throw LlmException(errorText(o) ?: "$it", o.optJSONObject("error")?.optInt("code") ?: 0) }
                if (acc.accept(o)) finished = true
                onDelta(acc.text.toString(), acc.reasoning.toString())
            }
            if (!finished) throw LlmException("انقطع الرد قبل اكتماله. أعد المحاولة.", CUT)
            acc.result()
        }
    }

    private fun failure(r: Response, e: Endpoint): LlmException {
        val raw = runCatching { r.body?.string() }.getOrNull().orEmpty()
        val detail = runCatching { errorText(JSONObject(raw)) }.getOrNull() ?: raw.take(200)
        // The ASTRY server already explains itself in Arabic, and it has no key to blame.
        if (e.provider.id == "astry" && detail.isNotBlank() && r.header("Content-Type").orEmpty().contains("json")) return LlmException(detail, r.code)
        // A firewall's web page, not the model's answer: the key is not to blame, and a backup may step in.
        if (raw.trimStart().startsWith("<")) return LlmException("${e.provider.name}: حماية الموقع رفضت الاتصال (${r.code}). أعد المحاولة، أو بدّل بين الواي فاي وبيانات الجوال.", 503)
        val lead = when (r.code) {
            401, 403 -> "المفتاح مرفوض. راجع مفتاح API في الإعدادات."
            402 -> "رصيد حسابك لدى المزود لا يكفي."
            404 -> "النموذج أو الرابط غير موجود."
            413 -> "المحادثة أكبر من حد النموذج. ابدأ محادثة جديدة."
            429 -> "تجاوزت حد الاستخدام. انتظر قليلاً ثم أعد المحاولة."
            in 500..599 -> "خادم المزود فيه مشكلة الآن."
            else -> "رفض الخادم الطلب."
        }
        return LlmException("$lead (${r.code})" + if (detail.isBlank()) "" else "\n$detail", r.code)
    }

    private fun errorText(o: JSONObject): String? = o.optJSONObject("error")?.str("message") ?: o.str("error") ?: o.str("message")

    /** Joins streamed fragments; tool-call arguments arrive split over many events. */
    internal class Accumulator {
        val text = StringBuilder()
        val reasoning = StringBuilder()
        private val calls = ArrayList<JSONObject>()
        private val open = HashMap<Int, JSONObject>()
        private var finish: String? = null

        /** True when an event that names a tool begins another call, although it reuses the index of [call]. */
        private fun startsNew(call: JSONObject, id: String): Boolean {
            val f = call.getJSONObject("function")
            if (f.getString("name").isEmpty()) return false
            val args = f.getString("arguments")
            return if (args.isBlank()) id.isNotEmpty() && call.getString("id").let { it.isNotEmpty() && it != id } else parseArgs(args) != null
        }

        fun accept(o: JSONObject): Boolean {
            val c = o.optJSONArray("choices")?.optJSONObject(0) ?: return false
            val d = c.optJSONObject("delta") ?: c.optJSONObject("message")
            if (d != null) {
                d.str("content")?.let(text::append)
                (d.str("reasoning_content") ?: d.str("reasoning"))?.let(reasoning::append)
                d.optJSONArray("tool_calls").objects().forEachIndexed { n, t ->
                    val i = t.optInt("index", n)
                    val f = t.optJSONObject("function")
                    val name = f?.str("name").orEmpty()
                    var call = open[i]
                    if (call == null || (name.isNotEmpty() && startsNew(call, t.str("id").orEmpty()))) {
                        call = JSONObject().put("id", "").put("type", "function").put("function", JSONObject().put("name", "").put("arguments", ""))
                        open[i] = call; calls += call
                    }
                    t.str("id")?.takeIf { it.isNotEmpty() }?.let { call.put("id", it) }
                    // Gemini signs its calls here and rejects the next turn if the signature is missing.
                    t.optJSONObject("extra_content")?.let { call.put("extra_content", it) }
                    if (f != null) {
                        val g = call.getJSONObject("function")
                        // Some servers repeat the whole name in later events instead of sending it once.
                        if (name != g.getString("name")) g.put("name", g.getString("name") + name)
                        f.str("arguments")?.let { g.put("arguments", g.getString("arguments") + it) }
                    }
                }
            }
            c.str("finish_reason")?.let { finish = it }
            return finish != null
        }

        fun result(): Msg {
            val ok = calls.filter { it.getJSONObject("function").getString("name").isNotEmpty() }
            // A reply cut off by the length limit can hold half a tool call. It stays unreadable, so the
            // runner refuses it and tells the model to send it again in smaller parts.
            if (finish == "length") ok.lastOrNull()?.getJSONObject("function")?.let { if (it.getString("arguments").isBlank()) it.put("arguments", "{") }
            ok.forEachIndexed { i, c -> if (c.getString("id").isEmpty()) c.put("id", "call_${System.nanoTime()}_$i") }
            val note = when (finish) {
                "length" -> if (ok.isEmpty()) "توقف الرد لأنه بلغ حد الطول. اكتب «أكمل» للمتابعة." else null
                "content_filter" -> "أوقف المزود هذا الرد بسبب سياسة المحتوى."
                else -> if (text.isBlank() && ok.isEmpty()) "أرجع النموذج رداً فارغاً. أعد المحاولة أو غيّر النموذج." else null
            }
            return Msg(role = "assistant", content = text.toString(), reasoning = reasoning.toString(), toolCalls = if (ok.isEmpty()) null else JSONArray(ok), error = note)
        }
    }

    companion object {
        private const val BUDGET = 400_000
        /** The connection was lost, as opposed to a refusal by the server. */
        const val CUT = -1
        private val NO_TOOLS = Regex("support (?:for )?(?:tool|function)|(?:tools?|functions?)(?: use| calling| choice)? (?:is|are) not supported|not support (?:tool|function)", RegexOption.IGNORE_CASE)
        private const val RETRY_MS = 1500L
        /** The ASTRY server refuses requests over 200,000 characters. */
        private const val ASTRY_BUDGET = 120_000

        internal fun encode(system: String, history: List<Msg>, provider: String): JSONArray {
            val out = JSONArray().put(JSONObject().put("role", "system").put("content", system))
            // Newest tool results matter most: past the budget, older ones are replaced by a marker.
            var used = 0
            val budget = if (provider == "astry") ASTRY_BUDGET else BUDGET
            val keep = HashSet<Msg>()
            history.asReversed().forEach { m ->
                used += m.content.length
                if (m.role != "tool" || used < budget) keep += m
            }
            // Stills are large, so only the newest message with a video sends them again.
            val film = history.lastOrNull { m -> m.attachments.any { it.frames.isNotEmpty() } }
            var i = 0
            while (i < history.size) {
                val m = history[i++]
                when (m.role) {
                    "user" -> out.put(JSONObject().put("role", "user").put("content", userContent(m, m === film)))
                    "assistant" -> {
                        if (m.content.isBlank() && m.toolCalls == null) continue
                        val o = JSONObject().put("role", "assistant").put("content", m.content.ifEmpty { if (m.toolCalls != null) JSONObject.NULL else "" })
                        if (m.toolCalls != null) o.put("tool_calls", JSONArray(m.toolCalls.objects().map(::readable)))
                        if (provider == "deepseek" && m.toolCalls != null) o.put("reasoning_content", m.reasoning)
                        out.put(o)
                        // The API needs exactly one result per call, also when the user stopped the run half-way.
                        val results = HashMap<String?, Msg>()
                        while (i < history.size && history[i].role == "tool") history[i++].let { results[it.toolCallId] = it }
                        m.toolCalls.objects().forEach { c ->
                            val r = results[c.getString("id")]
                            val text = when {
                                r == null -> "Cancelled by the user before it ran."
                                r in keep -> r.content
                                else -> "[Older result removed to save space. Call the tool again if needed.]"
                            }
                            out.put(JSONObject().put("role", "tool").put("tool_call_id", c.getString("id")).put("content", text))
                        }
                    }
                }
            }
            return out
        }

        /** Servers refuse the whole conversation when one old call isn't valid JSON, so that one is emptied. */
        private fun readable(c: JSONObject): JSONObject {
            val f = c.optJSONObject("function") ?: return c
            if (parseArgs(f.optString("arguments")) != null) return c
            return JSONObject(c.toString()).put("function", JSONObject(f.toString()).put("arguments", "{}"))
        }

        private fun clock(s: Int) = "%d:%02d".format(java.util.Locale.US, s / 60, s % 60)

        private fun userContent(m: Msg, film: Boolean): Any {
            val text = buildString {
                append(m.content)
                m.attachments.filter { it.text != null }.forEach { append("\n\n<file name=\"${it.name}\">\n${it.text}\n</file>") }
                m.attachments.filter { it.frames.isNotEmpty() }.forEach { a ->
                    append("\n\n<video name=\"${a.name}\" length=\"${clock(a.seconds)}\">\n")
                    append(if (film) "You are watching it as ${a.frames.size} stills in order, attached below, taken at ${a.times.joinToString { clock(it) }}. Its sound is not available to you: say so if the answer depends on it." else "Its stills were shown to you earlier and are no longer attached.")
                    append("\n</video>")
                }
            }
            val images = m.attachments.flatMap { a -> if (a.frames.isEmpty() || film) a.files else emptyList() }.map(::File).filter(File::exists)
            if (images.isEmpty()) return text
            return JSONArray().apply {
                if (text.isNotBlank()) put(JSONObject().put("type", "text").put("text", text))
                images.forEach {
                    put(JSONObject().put("type", "image_url").put("image_url", JSONObject().put("url", "data:image/jpeg;base64," + Base64.encodeToString(it.readBytes(), Base64.NO_WRAP))))
                }
            }
        }
    }
}

private val STRONG = listOf(
    Regex("glm-5(?!.*(air|flash))|claude-(opus|sonnet)|gpt-(5|6)|gemini-3.*pro") to 10,
    Regex("deepseek-v4|kimi-k[23]|qwen3.*(coder|max)|flint") to 8,
    Regex("glm-|deepseek|minimax|qwen3.*(\\d{3}b|plus)|nemotron.*(ultra|super)|gpt-oss-120b") to 6,
    Regex("llama-(3\\.3|4)|gemma-4-31|qwen3|gpt-oss") to 3,
)
private val SMALL = Regex("(?<![a-z])(nano|mini|tiny|lite|small|micro)(?![a-z])|(?<![\\d.])([1-9]|1\\d)b(?![a-z])")
private val NOT_CHAT = Regex("guard|safety|embed|rerank|ocr|whisper|tts|image|audio|moderation|lyria|router|/free")

fun isFree(model: String) = model.endsWith(":free") || (caesar(model)?.id ?: model).startsWith("free/")

/** A rough order by name for coding and agent work, not a measurement. Below zero: too small for long tasks. */
fun strength(model: String): Int = if (caesar(model) != null) 20 else model.lowercase().let { m ->
    if (NOT_CHAT.containsMatchIn(m) || SMALL.containsMatchIn(m)) -1 else STRONG.firstOrNull { it.first.containsMatchIn(m) }?.second ?: 0
}

fun canStandIn(model: String) = strength(model) > 0
