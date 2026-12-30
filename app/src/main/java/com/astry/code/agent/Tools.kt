package com.astry.code.agent

import com.astry.code.data.Agent
import com.astry.code.data.Db
import com.astry.code.data.str
import com.astry.code.files.SafFs
import com.astry.code.llm.isPrivateHost
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Dns
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.net.InetAddress
import java.net.UnknownHostException

/** How much the user is asked before a tool runs. */
enum class Risk { READ, /** Makes files on the ASTRY server only, so nothing of the user's can be lost. Not asked about. */ CLOUD, CHANGE, DELETE }

class Tool(val name: String, val label: String, val risk: Risk, val description: String, val params: List<Triple<String, String, Boolean>>, /** Replaces [params] for tools of connected apps. */ val schema: JSONObject? = null)

val TOOLS: List<Tool> = listOf(
    Tool("save_cloud_file", "ملف سحابي", Risk.CLOUD, "Create a file in the cloud and get its link. The user sees a card to open, download or share it. Extensions: html, css, js, json, svg, md, txt, csv. Pass id to replace the whole content of an earlier file.", listOf(Triple("name", "string", true), Triple("content", "string", true), Triple("id", "string", false))),
    Tool("read_cloud_file", "قراءة ملف سحابي", Risk.READ, "Read the source of a cloud file you made earlier, by its id.", listOf(Triple("id", "string", true))),
    Tool("edit_cloud_file", "تعديل ملف سحابي", Risk.CLOUD, "Replace old_text with new_text in a cloud file. Its link stays the same. old_text must match exactly once unless replace_all is true.", listOf(Triple("id", "string", true), Triple("old_text", "string", true), Triple("new_text", "string", true), Triple("replace_all", "boolean", false))),
    Tool("review_file", "مراجعة بالعين", Risk.READ, "Open a cloud html or mp4 file as the user sees it and list its visible problems. New files and changes are already reviewed automatically, so use this only when the user asks for a review.", listOf(Triple("id", "string", true))),
    Tool("make_video", "رندر فيديو", Risk.CLOUD, "Render a silent MP4 in the cloud and get its link. code is JavaScript that defines function draw(ctx, t, W, H, duration), which paints one frame on a 2D canvas for time t in seconds. Defaults: 8 seconds, 720x1280, 30 fps. Limits: 20 seconds, 1280 pixels a side, 30 fps.", listOf(Triple("name", "string", true), Triple("code", "string", true), Triple("seconds", "number", false), Triple("width", "integer", false), Triple("height", "integer", false), Triple("fps", "integer", false))),
    Tool("list_files", "عرض مجلد", Risk.READ, "List a folder. Use \"/\" to see which folders the user has shared.", listOf(Triple("path", "string", true))),
    Tool("read_file", "قراءة ملف", Risk.READ, "Read a text file. Returns numbered lines. Use offset (1-based first line) and limit for long files.", listOf(Triple("path", "string", true), Triple("offset", "integer", false), Triple("limit", "integer", false))),
    Tool("find_files", "بحث عن ملفات", Risk.READ, "Find files by name with a glob such as *.kt or src/**/*.ts.", listOf(Triple("path", "string", true), Triple("glob", "string", true))),
    Tool("search_files", "بحث في المحتوى", Risk.READ, "Search file contents with a regular expression. Optional glob filters file names.", listOf(Triple("path", "string", true), Triple("pattern", "string", true), Triple("glob", "string", false))),
    Tool("write_file", "كتابة ملف", Risk.CHANGE, "Create a file or replace its whole content. Parent folders are created. Prefer edit_file for existing files.", listOf(Triple("path", "string", true), Triple("content", "string", true))),
    Tool("edit_file", "تعديل ملف", Risk.CHANGE, "Replace old_text with new_text in a file. old_text must match exactly once (without line numbers) unless replace_all is true.", listOf(Triple("path", "string", true), Triple("old_text", "string", true), Triple("new_text", "string", true), Triple("replace_all", "boolean", false))),
    Tool("make_folder", "إنشاء مجلد", Risk.CHANGE, "Create a folder, with its parents.", listOf(Triple("path", "string", true))),
    Tool("copy_file", "نسخ", Risk.CHANGE, "Copy a file or folder to a new full path.", listOf(Triple("from", "string", true), Triple("to", "string", true))),
    Tool("move_file", "نقل أو إعادة تسمية", Risk.CHANGE, "Move or rename a file or folder to a new full path.", listOf(Triple("from", "string", true), Triple("to", "string", true))),
    Tool("delete_file", "حذف", Risk.DELETE, "Permanently delete a file or folder. The user is always asked first.", listOf(Triple("path", "string", true))),
    Tool(SKILL_TOOL, "سكل", Risk.READ, "Read the instructions of an installed skill, or one of its files.", listOf(Triple("name", "string", true), Triple("file", "string", false))),
    Tool("web_fetch", "فتح صفحة ويب", Risk.CHANGE, "Fetch a public https page and return its text.", listOf(Triple("url", "string", true))),
    Tool("save_memory", "حفظ في الذاكرة", Risk.CHANGE, "Save one durable fact about the user or their projects, as a declarative sentence. It is shown to you in every future chat.", listOf(Triple("fact", "string", true))),
    Tool("ask_agent", "تكليف وكيل", Risk.READ, "Give a self-contained task to another agent and get its final answer. It does not see this conversation, so include every needed path and detail.", listOf(Triple("agent", "string", true), Triple("task", "string", true))),
)
val TOOL = TOOLS.associateBy { it.name }

val READ_TOOLS = setOf("read_cloud_file", "list_files", "read_file", "find_files", "search_files", "web_fetch")
val CLOUD_TOOLS = setOf("review_file", "save_cloud_file", "read_cloud_file", "edit_cloud_file", "make_video")
/** Offered only when the user turns on phone files in the settings. */
val PHONE_TOOLS = setOf("list_files", "read_file", "find_files", "search_files", "write_file", "edit_file", "make_folder", "copy_file", "move_file", "delete_file")
/** [SKILL_TOOL] is left out: every agent has it whenever a skill is on. */
val ALL_TOOLS = TOOLS.map { it.name }.toSet() - SKILL_TOOL
val FILE_TOOLS = ALL_TOOLS - "ask_agent"

fun toolSchemas(names: Set<String>, apps: List<Tool> = emptyList()): JSONArray = JSONArray(
    (TOOLS.filter { it.name in names } + apps).map { t ->
        val props = JSONObject()
        t.params.forEach { (n, type, _) -> props.put(n, JSONObject().put("type", type)) }
        JSONObject().put("type", "function").put(
            "function",
            JSONObject().put("name", t.name).put("description", t.description).put(
                "parameters",
                t.schema ?: JSONObject().put("type", "object").put("properties", props).put("required", JSONArray(t.params.filter { it.third }.map { it.first })),
            ),
        )
    },
)

/** Resolved addresses are checked too, so a public name can't point the app at the home network. */
fun publicOnly(http: OkHttpClient): OkHttpClient = http.newBuilder().dns(object : Dns {
    override fun lookup(hostname: String): List<InetAddress> = Dns.SYSTEM.lookup(hostname).also { l ->
        if (l.any { isPrivateHost(it.hostAddress.orEmpty().substringBefore('%')) }) throw UnknownHostException("private address")
    }
}).followSslRedirects(false).build()

class ToolRunner(private val fs: SafFs, private val db: Db, http: OkHttpClient, private val cloud: Cloud? = null) {
    private val web = publicOnly(http)

    /** Never throws except for cancellation: failures go back to the model as text it can act on. */
    suspend fun run(name: String, a: JSONObject): String = withContext(Dispatchers.IO) {
        try {
            exec(name, a)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            "Error: ${e.message ?: e.javaClass.simpleName}"
        }
    }

    /** What is visibly wrong with a file just made; null when it isn't something to look at. */
    suspend fun review(link: String): String? = withContext(Dispatchers.IO) {
        if (cloud == null || !link.substringAfterLast('.').matches(Regex("html|mp4"))) return@withContext null
        try { cloud.review(link.substringBeforeLast('/').substringAfterLast('/')) } catch (e: CancellationException) { throw e } catch (e: Exception) { "Review: not available now (${e.message})" }
    }

    private fun cloud() = cloud ?: throw IllegalStateException("the cloud is not available")

    private fun JSONObject.need(k: String): String = str(k) ?: throw IllegalArgumentException("Missing argument '$k'")

    private suspend fun exec(name: String, a: JSONObject): String = when (name) {
        "list_files" -> {
            val path = a.str("path").orEmpty()
            if (path.trim('/', ' ', '.').isEmpty()) {
                val r = fs.roots()
                if (r.isEmpty()) "No folder is shared yet. Ask the user to open \"ملفاتي\" and add a folder." else r.joinToString("\n") { it.path + "/" }
            } else fs.list(fs.get(path)).let { l ->
                if (l.isEmpty()) "(empty folder)" else l.take(500).joinToString("\n") { if (it.isDir) it.name + "/" else "${it.name}  ${it.size} bytes" } + if (l.size > 500) "\n… ${l.size - 500} more" else ""
            }
        }
        "read_file" -> {
            val lines = fs.text(fs.get(a.need("path"))).split('\n')
            val from = (a.optInt("offset", 1) - 1).coerceIn(0, lines.size)
            val out = StringBuilder()
            var i = from
            val end = minOf(lines.size.toLong(), from + a.optInt("limit", 2000).coerceAtLeast(1).toLong()).toInt()
            while (i < end && out.length < MAX_OUT) { out.append(i + 1).append('\t').append(lines[i].take(2000)).append('\n'); i++ }
            if (i < lines.size) out.append("… ${lines.size - i} more lines; continue with offset=${i + 1}")
            out.toString()
        }
        "find_files" -> fs.findNames(fs.get(a.need("path")), a.need("glob")).joinToString("\n") { it.path + if (it.isDir) "/" else "" }.ifEmpty { "No match" }
        "search_files" -> fs.grep(fs.get(a.need("path")), Regex(a.need("pattern")), a.str("glob")).joinToString("\n") { "${it.path}:${it.line}: ${it.text}" }.ifEmpty { "No match" }.take(MAX_OUT)
        "write_file" -> a.need("content").let { "Wrote ${it.length} characters to ${fs.writePath(a.need("path"), it).path}" }
        "edit_file" -> {
            val n = fs.get(a.need("path"))
            val new = applyEdit(fs.text(n), a.need("old_text"), a.need("new_text"), a.optBoolean("replace_all"))
            fs.write(n, new)
            "Edited ${n.path}"
        }
        "save_cloud_file" -> cloud().save(a.need("name"), a.need("content"), a.str("id"))
        "read_cloud_file" -> cloud().read(a.need("id")).let { if (it.length <= MAX_READ) it else it.take(MAX_READ) + "\n… ${it.length - MAX_READ} more characters" }
        "edit_cloud_file" -> a.need("id").let { id -> cloud().save(null, applyEdit(cloud().read(id), a.need("old_text"), a.need("new_text"), a.optBoolean("replace_all")), id) }
        "make_video" -> cloud().video(a)
        "review_file" -> cloud().review(a.need("id"))
        "make_folder" -> "Created ${fs.mkdirs(a.need("path")).path}"
        "copy_file", "move_file" -> {
            val src = fs.get(a.need("from"))
            val to = a.need("to").trimEnd('/')
            val dst = fs.find(to)
            val (dir, nm) = if (dst?.isDir == true) dst to src.name else fs.mkdirs(to.substringBeforeLast('/')) to to.substringAfterLast('/')
            if (name == "copy_file") "Copied to ${fs.copy(src, dir, nm).path}" else "Moved to ${fs.move(src, dir, nm).path}"
        }
        "delete_file" -> fs.get(a.need("path")).let { fs.delete(it); "Deleted ${it.path}" }
        SKILL_TOOL -> useSkill(db.skills().filter { it.on }, a.need("name"), a.str("file"))
        "web_fetch" -> fetch(a.need("url"))
        "save_memory" -> { db.addMemory(a.need("fact").take(500)); "Saved" }
        else -> "Error: unknown tool $name"
    }

    private fun fetch(url: String): String {
        val u = url.toHttpUrlOrNull()
        if (u == null || !u.isHttps || isPrivateHost(u.host)) return "Error: only public https URLs are allowed"
        web.newCall(Request.Builder().url(u).header("User-Agent", "Mozilla/5.0 (Android) ASTRYcode").build()).execute().use { r ->
            val src = r.body!!.source()
            src.request(1_500_000)
            val raw = src.buffer.snapshot(minOf(src.buffer.size, 1_500_000L).toInt()).utf8()
            val type = r.header("Content-Type").orEmpty()
            val text = if ("html" in type) htmlText(raw) else if (raw.contains('\u0000')) return "Error: not a text page ($type)" else raw
            return "HTTP ${r.code} ${r.request.url}\n\n" + text.take(MAX_OUT)
        }
    }

    companion object {
        const val MAX_OUT = 40_000
        const val MAX_READ = 90_000

        fun applyEdit(t: String, old: String, new: String, all: Boolean): String {
            require(old.isNotEmpty()) { "old_text is empty" }
            val n = t.windowedCount(old)
            require(n > 0) { "old_text was not found. Read the file again and copy the exact text." }
            require(all || n == 1) { "old_text occurs $n times. Add surrounding lines to make it unique, or set replace_all." }
            return t.replace(old, new)
        }

        private fun String.windowedCount(s: String): Int { var c = 0; var i = indexOf(s); while (i >= 0) { c++; i = indexOf(s, i + s.length) }; return c }

        fun htmlText(h: String): String = h
            .replace(Regex("(?is)<(script|style|noscript|svg|head)\\b.*?</\\1>"), " ")
            .replace(Regex("(?i)<(br|/p|/div|/li|/tr|/h[1-6])[^>]*>"), "\n")
            .replace(Regex("<[^>]*>"), " ")
            .replace("&nbsp;", " ").replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"").replace("&#39;", "'").replace("&amp;", "&")
            .replace(Regex("[ \\t\\x0B\\f\\r]+"), " ").replace(Regex(" ?\\n[ \\n]*"), "\n").trim()
    }
}

/** One line for the chat and the approval card: what the call is about to touch. */
fun describe(name: String, a: JSONObject, agents: List<Agent>): String = when (name) {
    "copy_file", "move_file" -> "${a.str("from")} ← ${a.str("to")}"
    "search_files" -> "${a.str("pattern")} في ${a.str("path")}"
    "find_files" -> "${a.str("glob")} في ${a.str("path")}"
    "web_fetch" -> a.str("url").orEmpty()
    "save_cloud_file", "make_video" -> a.str("name").orEmpty()
    "read_cloud_file", "edit_cloud_file", "review_file" -> ""
    SKILL_TOOL -> listOfNotNull(a.str("name"), a.str("file")).joinToString(" / ")
    "save_memory" -> a.str("fact").orEmpty()
    "ask_agent" -> (agents.firstOrNull { it.id == a.str("agent") }?.name ?: a.str("agent").orEmpty()) + ": " + a.str("task").orEmpty().take(120)
    in TOOL -> a.str("path").orEmpty()
    // A tool of a connected app: show everything it is about to send.
    else -> a.keys().asSequence().joinToString("\n") { "$it: ${a.get(it)}" }.take(1500)
}
