package com.astry.code

import android.app.Application
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.Build
import android.provider.OpenableColumns
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.astry.code.agent.Approval
import com.astry.code.agent.CLOUD_PROMPT
import com.astry.code.agent.CLOUD_TOOLS
import com.astry.code.agent.Cloud
import com.astry.code.agent.NO_PHONE_PROMPT
import com.astry.code.agent.PHONE_PROMPT
import com.astry.code.agent.PHONE_TOOLS
import com.astry.code.agent.VIDEO_PROMPT
import com.astry.code.agent.BASE_PROMPT
import com.astry.code.agent.BUILT_IN_AGENTS
import com.astry.code.agent.Risk
import com.astry.code.agent.RunEvents
import com.astry.code.agent.Runner
import com.astry.code.agent.TITLE_PROMPT
import com.astry.code.agent.ToolRunner
import com.astry.code.data.Agent
import com.astry.code.data.Attachment
import com.astry.code.data.Chat
import com.astry.code.data.Memory
import com.astry.code.data.Msg
import com.astry.code.files.SafFs
import com.astry.code.llm.ASTRY_MODEL
import com.astry.code.llm.Endpoint
import com.astry.code.llm.LlmClient
import com.astry.code.llm.PROVIDERS
import com.astry.code.llm.Provider
import com.astry.code.llm.astryUrl
import com.astry.code.llm.checkUrl
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import java.io.File
import java.time.LocalDate
import java.util.UUID

enum class Screen { HOME, FILES, AGENTS, SETTINGS }
data class Pending(val approval: Approval, val answer: CompletableDeferred<Boolean>)

class AppVm(app: Application) : AndroidViewModel(app) {
    private val a = app as App
    val fs: SafFs get() = a.fs
    private val db get() = a.db
    private val set get() = a.settings
    private val llm by lazy { LlmClient(a.http) }
    private val tools by lazy { ToolRunner(a.fs, a.db, a.http, Cloud(a.http, { url(PROVIDERS.first()) }, { set.device })) }

    // ---- UI state
    var screen by mutableStateOf(Screen.HOME)
    var drawer by mutableStateOf(false)
    /** False = the home tab with the logo, true = the agent tab with its greeting. Only matters for an empty chat. */
    var agentTab by mutableStateOf(false)
    var modelSheet by mutableStateOf(false)
    var providerSheet by mutableStateOf(false)
    var toast by mutableStateOf<String?>(null)
    var input by mutableStateOf("")
    val attachments = mutableStateListOf<Attachment>()

    var chats by mutableStateOf<List<Chat>>(emptyList()); private set
    var query by mutableStateOf(""); private set
    var chatId by mutableStateOf<Long?>(null); private set
    val messages = mutableStateListOf<Msg>()
    var streamText by mutableStateOf(""); private set
    var streamReasoning by mutableStateOf(""); private set
    var running by mutableStateOf(false); private set
    var pending by mutableStateOf<Pending?>(null); private set
    var agents by mutableStateOf(BUILT_IN_AGENTS); private set
    var agentId by mutableStateOf("morphy"); private set
    val agent: Agent get() = agents.firstOrNull { it.id == agentId } ?: agents.first()
    var memories by mutableStateOf<List<Memory>>(emptyList()); private set

    var userName by mutableStateOf(set.userName); private set
    var instructions by mutableStateOf(set.instructions); private set
    var systemPrompt by mutableStateOf(set.systemPrompt); private set
    var autonomous by mutableStateOf(set.autonomous); private set
    var phoneFiles by mutableStateOf(set.phoneFiles); private set
    var effort by mutableStateOf(set.effort); private set
    var provider by mutableStateOf(PROVIDERS.first { it.id == set.providerId }); private set
    var model by mutableStateOf(set.model(set.providerId)); private set
    var models by mutableStateOf<List<String>>(emptyList()); private set
    var modelsLoading by mutableStateOf(false); private set
    var modelsError by mutableStateOf<String?>(null); private set
    val customUrl get() = set.customUrl
    val astryServer get() = url(PROVIDERS.first())

    private var job: Job? = null
    private var modelsJob: Job? = null
    private var runApproved = false
    private val approvalLock = Mutex()

    init { io({ refreshAgents(); refreshChats() }) {} }

    private fun <T> io(work: suspend () -> T, done: (T) -> Unit) = viewModelScope.launch {
        try {
            done(withContext(Dispatchers.IO) { work() })
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            toast = e.message ?: "حدث خطأ غير متوقع"
        }
    }

    private suspend fun refreshChats() { val q = query; val l = db.chats(q); withContext(Dispatchers.Main) { if (q == query) chats = l } }

    private suspend fun refreshAgents() {
        if (!set.cloudAdded) {
            db.agents().filter { "write_file" in it.tools }.forEach { db.saveAgent(it.copy(tools = it.tools + CLOUD_TOOLS)) }
            set.cloudAdded = true
        }
        val saved = db.agents().associateBy { it.id }
        val l = BUILT_IN_AGENTS.map { saved[it.id] ?: it } + saved.values.filter { it.custom }
        withContext(Dispatchers.Main) { agents = l }
    }

    // ---- chats
    fun search(q: String) { query = q; io({ refreshChats() }) {} }

    fun newChat(agent: String = agentId) {
        stop(); chatId = null; messages.clear(); attachments.clear(); agentId = agent; screen = Screen.HOME; drawer = false
    }

    fun openChat(c: Chat) {
        if (c.id != chatId) {
            stop(); messages.clear(); attachments.clear(); chatId = c.id; agentId = c.agentId
            io({ db.messages(c.id) }) { if (chatId == c.id) { messages.clear(); messages.addAll(it) } }
        }
        screen = Screen.HOME; drawer = false
    }

    fun renameChat(c: Chat, t: String) = io({ db.rename(c.id, t.trim().ifEmpty { c.title }); refreshChats() }) {}

    fun deleteChat(c: Chat) {
        if (c.id == chatId) newChat()
        io({
            db.messages(c.id).flatMap { it.attachments }.forEach { x -> x.path?.let { File(it).delete() } }
            db.deleteChat(c.id); refreshChats()
        }) {}
    }

    fun pickAgent(id: String) {
        agentId = id
        chatId?.let { c -> io({ db.setChatAgent(c, id); refreshChats() }) {} }
    }

    // ---- running
    private fun url(p: Provider) = when (p.id) {
        "custom" -> set.customUrl
        "astry" -> set.astryUrl.ifEmpty { astryUrl(p.url) }
        else -> p.url
    }

    private fun endpoint(): Endpoint? {
        val url = url(provider)
        val key = set.key(provider.id)
        if (checkUrl(url) != null || (provider.needsKey && key.isEmpty())) { providerSheet = true; return null }
        if (model.isEmpty()) { modelSheet = true; loadModels(); return null }
        return Endpoint(provider, url, key, model, effort, device(provider))
    }

    /** Returns false when nothing was sent (no text, or the provider still needs setup). */
    fun send(text: String = input): Boolean {
        val t = text.trim()
        if (running || (t.isEmpty() && attachments.isEmpty())) return false
        val e = endpoint() ?: return false
        val m = Msg(role = "user", content = t, attachments = attachments.toList())
        input = ""; attachments.clear()
        start(e, m)
        return true
    }

    fun retry() {
        val i = messages.indexOfLast { it.role == "user" }
        if (running || i < 0) return
        val e = endpoint() ?: return
        val m = messages[i]
        val c = chatId ?: return
        while (messages.size > i) messages.removeAt(messages.size - 1)
        start(e, m, before = { db.deleteFrom(c, m.id) })
    }

    private fun start(e: Endpoint, user: Msg, before: suspend () -> Unit = {}) {
        val ag = agent
        val fresh = chatId == null
        WorkService.start(a)
        running = true; runApproved = false; streamText = ""; streamReasoning = ""
        messages.add(user)
        val slot = messages.size - 1
        val run = Runner(llm, tools, { agents.map(::limited) }, ::systemPrompt)
        job = viewModelScope.launch {
            var chat = chatId
            var live = "" // the unfinished reply, kept if the run is cut
            try {
                withContext(Dispatchers.IO) {
                    before()
                    val c = chat ?: db.newChat(user.content.lineSequence().first().take(60).ifEmpty { user.attachments.firstOrNull()?.name ?: "محادثة" }, ag.id)
                    chat = c
                    val saved = db.add(c, user)
                    withContext(Dispatchers.Main) { chatId = c; messages[slot] = saved }
                    refreshChats()
                }
                val id = chat!!
                val ev = object : RunEvents {
                    private var last = 0L
                    override fun onDelta(text: String, reasoning: String) {
                        live = text
                        // At most ~20 updates a second: parsing Markdown for every token would stutter.
                        val now = System.nanoTime()
                        if (now - last < 50_000_000) return
                        last = now
                        viewModelScope.launch { if (chatId == id && running) { streamText = text; streamReasoning = reasoning } }
                    }
                    override suspend fun onMessage(m: Msg) {
                        live = ""
                        val s = withContext(NonCancellable + Dispatchers.IO) { db.add(id, m) }
                        withContext(Dispatchers.Main) { if (chatId == id) { messages.add(s); streamText = ""; streamReasoning = "" } }
                    }
                    override suspend fun approve(a: Approval): Boolean = withContext(Dispatchers.Main) { ask(a) }
                }
                val history = messages.toList()
                withContext(Dispatchers.IO) { run.run(limited(ag), e, history, ev) }
                running = false
                if (fresh) title(e, id, user)
            } catch (x: CancellationException) {
                saveCut(chat, live, "أوقفت الرد.")
                throw x
            } catch (x: Exception) {
                saveCut(chat, live, x.message ?: "حدث خطأ غير متوقع")
            } finally {
                if (job === coroutineContext[Job]) { running = false; pending = null; WorkService.stop(a) }
                withContext(NonCancellable + Dispatchers.IO) { refreshChats() }
            }
        }
    }

    /** Keeps whatever text had arrived when a reply was stopped or failed. */
    private suspend fun saveCut(chat: Long?, text: String, why: String) = withContext(NonCancellable) {
        val c = chat ?: return@withContext
        val here = chatId == c
        val m = Msg(role = "assistant", content = text, error = why)
        val s = withContext(Dispatchers.IO) { runCatching { db.add(c, m) }.getOrNull() }
        if (here && s != null) { messages.add(s); streamText = ""; streamReasoning = "" }
    }

    private suspend fun title(e: Endpoint, chat: Long, user: Msg) {
        if (user.content.length < 12) return
        val t = runCatching { llm.chat(e.copy(effort = 0, model = if (e.provider.id == "astry") ASTRY_MODEL else e.model), TITLE_PROMPT, listOf(Msg(role = "user", content = user.content.take(2000))), JSONArray()) { _, _ -> } }.getOrNull()
            ?.content?.trim()?.lineSequence()?.firstOrNull()?.trim('"', '«', '»', ' ')?.take(70)
        if (!t.isNullOrBlank()) withContext(Dispatchers.IO) { db.rename(chat, t) }
    }

    fun stop() {
        pending?.answer?.complete(false); pending = null
        job?.cancel(); job = null; running = false; WorkService.stop(a)
    }

    private suspend fun ask(a: Approval): Boolean = approvalLock.withLock {
        if (a.tool.risk < Risk.DELETE && (autonomous || runApproved)) return true
        val p = Pending(a, CompletableDeferred())
        pending = p
        try { p.answer.await() } finally { if (pending === p) pending = null }
    }

    fun answer(ok: Boolean, all: Boolean = false) { if (ok && all) runApproved = true; pending?.answer?.complete(ok) }

    private fun limited(x: Agent) = if (phoneFiles) x else x.copy(tools = x.tools - PHONE_TOOLS)

    private suspend fun systemPrompt(x: Agent): String = withContext(Dispatchers.IO) {
        buildString {
            append(BASE_PROMPT).append("\n\n# Your role: ${x.name}\n").append(x.prompt)
            append("\n\nToday is ${LocalDate.now()}.")
            if (userName.isNotBlank()) append(" The user's name is $userName.")
            if ("save_cloud_file" in x.tools) append(CLOUD_PROMPT)
            if ("make_video" in x.tools) append(VIDEO_PROMPT)
            if (phoneFiles) {
                val shared = runCatching { fs.roots() }.getOrDefault(emptyList())
                append(PHONE_PROMPT).append("\nShared folders: ").append(if (shared.isEmpty()) "none yet" else shared.joinToString { it.path })
            } else append(NO_PHONE_PROMPT)
            if ("ask_agent" in x.tools) append("\n\n# Agents for ask_agent\n").append(agents.filter { it.id != x.id }.joinToString("\n") { "- ${it.id}: ${it.name} — ${it.role}" })
            if (systemPrompt.isNotBlank()) append("\n\n# System prompt written by the user\nIt takes priority over the role and style above.\n").append(systemPrompt)
            if (instructions.isNotBlank()) append("\n\n# The user's standing instructions\n").append(instructions)
            val mem = db.memories()
            if (mem.isNotEmpty()) append("\n\n# Memory (facts saved earlier)\n").append(mem.joinToString("\n") { "- ${it.text}" })
        }
    }

    // ---- provider and model
    fun chooseProvider(p: Provider, key: String?, url: String): String? {
        if (p.id == "custom") { checkUrl(url.trim())?.let { return it }; set.customUrl = url.trim() }
        if (p.id == "astry") {
            if (url.isBlank() && p.url.isBlank()) return "الصق رابط سيرفر ASTRY."
            val u = astryUrl(url)
            if (u.isNotEmpty()) checkUrl(u)?.let { return it }
            // The built-in address stays unset, so a later version of the app can move it.
            set.astryUrl = if (u == astryUrl(p.url)) "" else u
        }
        if (key != null) runCatching { set.setKey(p.id, key.trim()) }.onFailure { return "تعذّر حفظ المفتاح بأمان على هذا الجهاز." }
        if (p.needsKey && set.key(p.id).isEmpty()) return "أدخل مفتاح API."
        set.providerId = p.id; provider = p; model = set.model(p.id); models = emptyList()
        loadModels()
        return null
    }

    private fun device(p: Provider) = if (p.id == "astry") set.device else ""
    fun hasKey(p: Provider) = set.hasKey(p.id)
    fun ready() = checkUrl(url(provider)) == null && (!provider.needsKey || hasKey(provider))

    fun loadModels() {
        if (!ready()) return
        modelsJob?.cancel()
        modelsLoading = true; modelsError = null
        val p = provider
        modelsJob = viewModelScope.launch {
            try {
                val l = llm.models(Endpoint(p, url(p), set.key(p.id), "", device = device(p)))
                models = l
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                modelsError = e.message
            }
            modelsLoading = false
        }
    }

    fun chooseModel(m: String) { model = m; set.setModel(provider.id, m) }
    fun chooseEffort(v: Int) { effort = v; set.effort = v }
    fun chooseAutonomous(v: Boolean) { autonomous = v; set.autonomous = v }
    fun choosePhoneFiles(v: Boolean) { phoneFiles = v; set.phoneFiles = v }
    fun saveProfile(name: String, rules: String) { userName = name.trim(); instructions = rules.trim(); set.userName = userName; set.instructions = instructions }

    fun saveSystemPrompt(s: String) { systemPrompt = s.trim(); set.systemPrompt = systemPrompt }

    // ---- memory
    fun loadMemories() = io({ db.memories() }) { memories = it }
    fun deleteMemory(m: Memory) = io({ db.deleteMemory(m.id); db.memories() }) { memories = it }

    // ---- agents
    fun saveAgent(x: Agent) = io({ db.saveAgent(x); refreshAgents() }) {}
    /** Deletes a user-made agent, or restores a built-in one to its original form. */
    fun resetAgent(x: Agent) = io({ x.avatar?.let { File(it).delete() }; db.deleteAgent(x.id); refreshAgents() }) { if (x.custom && agentId == x.id) pickAgent("morphy") }

    fun importAvatar(uri: Uri, done: (String) -> Unit) = io({ saveImage(uri, "avatars", 512) }, done)

    // ---- attachments
    fun attach(uri: Uri) = io({
        val cr = a.contentResolver
        val name = cr.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null } ?: "file"
        if (cr.getType(uri)?.startsWith("image/") == true) Attachment(name, path = saveImage(uri, "attachments", 1568))
        else {
            val b = (cr.openInputStream(uri) ?: error("تعذّر فتح الملف")).use { s ->
                val out = java.io.ByteArrayOutputStream(); val buf = ByteArray(16384)
                while (true) { val r = s.read(buf); if (r < 0) break; out.write(buf, 0, r); check(out.size() <= 512 * 1024) { "الملف أكبر من 512 ك.ب. أضف مجلده من «ملفاتي» ليقرأه الوكيل على أجزاء." } }
                out.toByteArray()
            }
            Attachment(name, text = SafFs.decode(b) ?: error("المرفقات المدعومة: الصور والملفات النصية."))
        }
    }) { attachments.add(it) }

    /** Decodes at reduced size, so a 50-megapixel photo never sits in memory whole. */
    private fun saveImage(uri: Uri, folder: String, max: Int): String {
        val cr = a.contentResolver
        val bmp = if (Build.VERSION.SDK_INT >= 28) ImageDecoder.decodeBitmap(ImageDecoder.createSource(cr, uri)) { d, i, _ ->
            d.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            val s = maxOf(i.size.width, i.size.height) / max.toFloat()
            if (s > 1) d.setTargetSize((i.size.width / s).toInt().coerceAtLeast(1), (i.size.height / s).toInt().coerceAtLeast(1))
        } else {
            val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            cr.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, o) }
            var n = 1; while (maxOf(o.outWidth, o.outHeight) / (n * 2) >= max) n *= 2
            cr.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = n }) } ?: error("تعذّر فتح الصورة")
        }
        val f = File(a.filesDir, "$folder/${UUID.randomUUID()}.jpg").apply { parentFile!!.mkdirs() }
        f.outputStream().use { bmp.compress(Bitmap.CompressFormat.JPEG, 86, it) }
        bmp.recycle()
        return f.path
    }

    /** Runs a file operation in the background and reports failures as a message. */
    fun <T> file(work: suspend SafFs.() -> T, done: (T) -> Unit) = io({ fs.work() }, done)
}
