package com.astry.code

import android.app.Application
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.provider.OpenableColumns
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.astry.code.agent.Approval
import com.astry.code.agent.CLOUD_PROMPT
import com.astry.code.agent.CLOUD_TOOLS
import com.astry.code.agent.Cloud
import com.astry.code.agent.Connection
import com.astry.code.agent.Mcp
import com.astry.code.agent.NO_PHONE_PROMPT
import com.astry.code.agent.PHONE_PROMPT
import com.astry.code.agent.PHONE_TOOLS
import com.astry.code.agent.SKILL_TOOL
import com.astry.code.agent.downloadSkills
import com.astry.code.agent.publicOnly
import com.astry.code.agent.readSkills
import com.astry.code.agent.skillsPrompt
import com.astry.code.data.Skill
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
import com.astry.code.data.Project
import com.astry.code.files.SafFs
import com.astry.code.llm.ASTRY_MODEL
import com.astry.code.llm.Endpoint
import com.astry.code.llm.LlmClient
import com.astry.code.llm.LlmException
import com.astry.code.llm.PROVIDERS
import com.astry.code.llm.Provider
import com.astry.code.llm.astryUrl
import com.astry.code.llm.CAESARS
import com.astry.code.llm.CAESAR_MORE
import com.astry.code.llm.caesar
import com.astry.code.llm.canStandIn
import com.astry.code.llm.checkUrl
import com.astry.code.llm.isFree
import com.astry.code.llm.strength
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
private const val FRAMES = 12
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
    /** Files still being prepared; a long video takes a few seconds. */
    var attaching by mutableIntStateOf(0); private set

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
    var backup by mutableStateOf(set.backup); private set
    /** Which model stepped in for the chosen one in this turn, for the user to see. */
    var stoodIn by mutableStateOf<String?>(null); private set
    var effort by mutableStateOf(set.effort); private set
    var textScale by mutableStateOf(set.textScale); private set
    /** A finished cloud page or film being tried inside the app. */
    var preview by mutableStateOf<String?>(null)
    /** A chat waiting for the user to choose where to save it. */
    var exporting by mutableStateOf<Chat?>(null)
    var projects by mutableStateOf<List<Project>>(emptyList()); private set
    /** The project the list is narrowed to; new chats start in it. */
    var projectFilter by mutableStateOf<Long?>(null)
    /** The project of the open chat. */
    var chatProject by mutableStateOf<Long?>(null); private set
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

    init { io({ refreshAgents(); refreshProjects(); refreshChats(); refreshSkills() }) {} }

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
        if (!set.reviewAdded) {
            db.agents().filter { "save_cloud_file" in it.tools }.forEach { db.saveAgent(it.copy(tools = it.tools + "review_file")) }
            set.reviewAdded = true
        }
        val saved = db.agents().associateBy { it.id }
        val l = BUILT_IN_AGENTS.map { saved[it.id] ?: it } + saved.values.filter { it.custom }
        withContext(Dispatchers.Main) { agents = l }
    }

    // ---- chats
    fun search(q: String) { query = q; io({ refreshChats() }) {} }

    fun newChat(agent: String = agentId) {
        stop(); chatId = null; stoodIn = null; chatProject = projectFilter; messages.clear(); attachments.clear(); agentId = agent; screen = Screen.HOME; drawer = false
    }

    fun openChat(c: Chat) {
        if (c.id != chatId) {
            stop(); messages.clear(); attachments.clear(); stoodIn = null; chatId = c.id; chatProject = c.projectId; agentId = c.agentId
            io({ db.messages(c.id) }) { if (chatId == c.id) { messages.clear(); messages.addAll(it) } }
        }
        screen = Screen.HOME; drawer = false
    }

    fun renameChat(c: Chat, t: String) = io({ db.rename(c.id, t.trim().ifEmpty { c.title }); refreshChats() }) {}

    fun pin(c: Chat) = io({ db.pin(c.id, !c.pinned); refreshChats() }) {}

    private suspend fun refreshProjects() { val l = db.projects(); withContext(Dispatchers.Main) { projects = l } }
    fun moveChat(c: Chat, project: Long?) = io({ db.setProject(c.id, project); refreshChats() }) { if (chatId == c.id) chatProject = project }
    fun saveProject(p: Project) = io({ db.saveProject(p).also { refreshProjects() } }) { id -> if (p.id == 0L) { projectFilter = id; if (chatId == null) chatProject = id } }
    fun deleteProject(p: Project) = io({ db.deleteProject(p.id); refreshProjects(); refreshChats() }) {
        if (projectFilter == p.id) projectFilter = null
        if (chatProject == p.id) chatProject = null
    }

    /** Writes the conversation the user sees, without tool traffic, as Markdown. */
    fun export(c: Chat, to: Uri) = io({
        val text = "# ${c.title}\n\n" + db.messages(c.id).filter { it.role != "tool" && it.content.isNotBlank() }.joinToString("\n\n") { "**${if (it.role == "user") "أنت" else "ASTRY"}:**\n\n${it.content}" } + "\n"
        (a.contentResolver.openOutputStream(to, "wt") ?: error("تعذّر حفظ الملف")).use { it.write(text.toByteArray()) }
    }) { toast = "حُفظت المحادثة" }

    fun deleteChat(c: Chat) {
        if (c.id == chatId) newChat()
        io({
            db.messages(c.id).flatMap { it.attachments }.flatMap { it.files }.forEach { File(it).delete() }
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

    /** Free models only, so stepping in never spends the user's money: other free ones on OpenRouter if a key is saved, then the built-in one. */
    private suspend fun backups(e: Endpoint): List<Endpoint> {
        if (!backup) return emptyList()
        val or = PROVIDERS.first { it.id == "openrouter" }
        val free = if (!set.hasKey(or.id)) emptyList() else {
            val at = Endpoint(or, or.url, set.key(or.id), "", effort)
            val chosen = set.model(or.id)
            runCatching { llm.models(at) }.getOrDefault(emptyList()).filter { isFree(it) && canStandIn(it) && it != e.model }
                .sortedByDescending { if (it == chosen) 100 else strength(it) }.take(3).map { at.copy(model = it) }
        }
        // Another free model on the same key, in case only the chosen one is busy.
        val kin = if (e.provider.id != "caesar") emptyList() else CAESARS.filter { it.name != e.model && isFree(it.name) }.sortedByDescending { strength(it.base) }.take(2).map { e.copy(model = it.name) }
        val own = PROVIDERS.first()
        return kin + free + if (e.provider.id == own.id || checkUrl(url(own)) != null) emptyList() else listOf(Endpoint(own, url(own), "", ASTRY_MODEL, 0, device(own)))
    }

    /** Returns false when nothing was sent (no text, or the provider still needs setup). */
    fun send(text: String = input): Boolean {
        val t = text.trim()
        if (running || attaching > 0 || (t.isEmpty() && attachments.isEmpty())) return false
        val e = endpoint() ?: return false
        val m = Msg(role = "user", content = t, attachments = attachments.toList())
        input = ""; attachments.clear()
        start(e, m)
        return true
    }

    fun retry() {
        messages.lastOrNull { it.role == "user" }?.let { again(it, it.content) }
    }

    /** Sends [old] once more with [text]. Everything after it is replaced by the new reply. */
    fun again(old: Msg, text: String) {
        val i = messages.indexOfFirst { it.id == old.id && it.role == "user" }
        if (running || i < 0 || (text.isBlank() && old.attachments.isEmpty())) return
        val e = endpoint() ?: return
        val m = old.copy(content = text.trim())
        val c = chatId ?: return
        while (messages.size > i) messages.removeAt(messages.size - 1)
        start(e, m, before = { db.deleteFrom(c, m.id) })
    }

    private fun start(e: Endpoint, user: Msg, before: suspend () -> Unit = {}) {
        val ag = agent
        val fresh = chatId == null
        WorkService.start(a)
        running = true; runApproved = false; stoodIn = null; streamText = ""; streamReasoning = ""
        messages.add(user)
        val slot = messages.size - 1
        val run = Runner(llm, tools, { agents.map(::limited) }, { apps }, ::backups, ::systemPrompt)
        job = viewModelScope.launch {
            var chat = chatId
            var live = "" // the unfinished reply, kept if the run is cut
            try {
                withContext(Dispatchers.IO) {
                    before()
                    val c = chat ?: db.newChat(user.content.lineSequence().first().take(60).ifEmpty { user.attachments.firstOrNull()?.name ?: "محادثة" }, ag.id, chatProject)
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
                    override fun onSwitch(to: Endpoint) { viewModelScope.launch { if (chatId == id) stoodIn = to.model.takeIf { to != e } } }
                    override suspend fun onMessage(m: Msg) {
                        live = ""
                        val s = withContext(NonCancellable + Dispatchers.IO) { db.add(id, m) }
                        withContext(Dispatchers.Main) { if (chatId == id) { messages.add(s); streamText = ""; streamReasoning = "" } }
                    }
                    override suspend fun approve(a: Approval): Boolean = withContext(Dispatchers.Main) { ask(a) }
                }
                val history = messages.toList()
                if (connections.isNotEmpty()) openApps()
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
        val t = runCatching { llm.chat(e.copy(effort = 0, model = when (e.provider.id) { "astry" -> ASTRY_MODEL; "caesar" -> CAESARS.first().name; else -> e.model }), TITLE_PROMPT, listOf(Msg(role = "user", content = user.content.take(2000))), JSONArray()) { _, _ -> } }.getOrNull()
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

    private fun limited(x: Agent) = x.copy(tools = (if (phoneFiles) x.tools else x.tools - PHONE_TOOLS).let { if (skills.any { s -> s.on }) it + SKILL_TOOL else it })

    private suspend fun systemPrompt(x: Agent): String = withContext(Dispatchers.IO) {
        buildString {
            append(BASE_PROMPT).append("\n\n# Your role: ${x.name}\n").append(x.prompt)
            append("\n\nToday is ${LocalDate.now()}.")
            if (provider.id == "caesar") caesar(model)?.let { append(" The app calls you ${it.name}. You run on the model ${it.base}; say so if asked.") }
            if (userName.isNotBlank()) append(" The user's name is $userName.")
            if ("save_cloud_file" in x.tools) append(CLOUD_PROMPT)
            if ("make_video" in x.tools) append(VIDEO_PROMPT)
            if (phoneFiles) {
                val shared = runCatching { fs.roots() }.getOrDefault(emptyList())
                append(PHONE_PROMPT).append("\nShared folders: ").append(if (shared.isEmpty()) "none yet" else shared.joinToString { it.path })
            } else append(NO_PHONE_PROMPT)
            if (apps.isNotEmpty()) append("\n\n# Connected apps\nThe user connected: ${apps.joinToString { it.app.name }}. Their tools start with the app's name in brackets. Use them when the task is about that app.")
            db.skills().filter { it.on }.let { if (it.isNotEmpty()) append(skillsPrompt(it)) }
            if ("ask_agent" in x.tools) append("\n\n# Agents for ask_agent\n").append(agents.filter { it.id != x.id }.joinToString("\n") { "- ${it.id}: ${it.name} — ${it.role}" })
            if (systemPrompt.isNotBlank()) append("\n\n# System prompt written by the user\nIt takes priority over the role and style above.\n").append(systemPrompt)
            projects.firstOrNull { it.id == chatProject }?.let { p ->
                append("\n\n# Project: ${p.name}\nThis chat belongs to the user's project.")
                if (p.instructions.isNotBlank()) append(" Its instructions, written by the user:\n").append(p.instructions)
            }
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

    @androidx.annotation.VisibleForTesting internal fun showForTest(p: Provider, l: List<String>) { provider = p; model = set.model(p.id); models = l }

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
                val named = if (p.id == "caesar") CAESARS.map { it.name } else emptyList()
                val l = (named + try {
                    llm.models(Endpoint(p, url(p), set.key(p.id), "", device = device(p)))
                } catch (x: LlmException) {
                    // The named models are known without the list, so only a refused key matters here.
                    if (named.isEmpty() || x.status == 401) throw x
                    CAESAR_MORE
                }).distinct()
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
    fun chooseTextScale(v: Float) { textScale = v; set.textScale = v }
    fun chooseEffort(v: Int) { effort = v; set.effort = v }
    fun chooseAutonomous(v: Boolean) { autonomous = v; set.autonomous = v }
    fun chooseBackup(v: Boolean) { backup = v; set.backup = v }
    fun choosePhoneFiles(v: Boolean) { phoneFiles = v; set.phoneFiles = v }
    fun saveProfile(name: String, rules: String) { userName = name.trim(); instructions = rules.trim(); set.userName = userName; set.instructions = instructions }

    fun saveSystemPrompt(s: String) { systemPrompt = s.trim(); set.systemPrompt = systemPrompt }

    // ---- connected apps
    /** Apps that answered. One that can't be reached is left out of the run and shown as such in the settings. */
    @Volatile private var apps: List<Mcp> = emptyList()
    var connections by mutableStateOf(set.connections); private set
    var appTools by mutableStateOf<Map<String, Int>>(emptyMap()); private set
    var appErrors by mutableStateOf<Map<String, String>>(emptyMap()); private set
    var linking by mutableStateOf(false); private set

    private suspend fun openApps() = withContext(Dispatchers.IO) {
        connections.filter { c -> apps.none { it.app.id == c.id } }.forEach { c ->
            val m = Mcp(a.http, c, set.key("app_" + c.id))
            try {
                m.connect(); apps = apps + m
                withContext(Dispatchers.Main) { appTools = appTools + (c.id to m.tools.size); appErrors = appErrors - c.id }
            } catch (e: CancellationException) { throw e } catch (e: Exception) {
                withContext(Dispatchers.Main) { appErrors = appErrors + (c.id to (e.message ?: "تعذّر الاتصال")) }
            }
        }
    }

    fun appTool(name: String) = apps.firstNotNullOfOrNull { m -> m.tools.firstOrNull { it.name == name }?.label }
    fun checkApps() = io({ openApps() }) {}

    /** Connects first and saves only what works. [done] gets null, or why it failed. */
    fun link(name: String, url: String, key: String, done: (String?) -> Unit) {
        checkUrl(url.trim())?.let { done(it); return }
        if (linking) return
        linking = true
        viewModelScope.launch {
            val c = Connection("a" + UUID.randomUUID().toString().take(4), name.trim().ifEmpty { "تطبيق" }, url.trim())
            val why = withContext(Dispatchers.IO) {
                try {
                    val m = Mcp(a.http, c, key.trim()).apply { connect() }
                    if (key.isNotBlank()) set.setKey("app_" + c.id, key.trim())
                    set.connections = set.connections + c; apps = apps + m
                    withContext(Dispatchers.Main) { connections = set.connections; appTools = appTools + (c.id to m.tools.size) }
                    null
                } catch (e: CancellationException) { throw e } catch (e: Exception) { e.message ?: "تعذّر الاتصال" }
            }
            linking = false; done(why)
        }
    }

    fun unlink(c: Connection) {
        apps = apps.filter { it.app.id != c.id }; set.connections = set.connections - c; set.setKey("app_" + c.id, "")
        connections = set.connections; appTools = appTools - c.id; appErrors = appErrors - c.id
    }

    // ---- skills
    var skills by mutableStateOf<List<Skill>>(emptyList()); private set
    var skillsBusy by mutableStateOf(false); private set
    /** Read from a file or link, but some have the name of an installed one: waits for the user's answer. */
    var skillsWaiting by mutableStateOf<List<Skill>>(emptyList())

    private suspend fun refreshSkills() { val l = db.skills(); withContext(Dispatchers.Main) { skills = l } }
    fun saveSkill(s: Skill) = io({ db.saveSkill(s); refreshSkills() }) {}
    fun deleteSkill(s: Skill) = io({ db.deleteSkill(s.id); refreshSkills() }) {}
    fun sameName(s: Skill) = skills.firstOrNull { it.id != s.id && it.name.equals(s.name, true) }

    fun installSkill(link: String) = bring { downloadSkills(publicOnly(a.http), link) }
    fun installSkill(uri: Uri) = bring {
        val name = a.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null } ?: "سكل"
        (a.contentResolver.openInputStream(uri) ?: error("تعذّر فتح الملف")).use { readSkills(it, name) }
    }

    private fun bring(read: () -> List<Skill>) {
        if (skillsBusy) return
        skillsBusy = true
        // A pack starts switched off, so dozens of descriptions don't ride along with every message.
        io({ read().let { l -> if (l.size > 1) l.map { it.copy(on = false) } else l } }) { l -> if (l.any { sameName(it) != null }) skillsWaiting = l else keepSkills(l) }.invokeOnCompletion { skillsBusy = false }
    }

    fun keepSkills(l: List<Skill>) {
        skillsWaiting = emptyList()
        io({ l.forEach { s -> db.saveSkill(s.copy(on = sameName(s)?.on ?: s.on)) }; refreshSkills() }) { toast = if (l.size == 1) "أُضيف سكل «${l[0].name}»" else "أُضيف ${l.size} سكل. فعّل ما تحتاجه منها." }
    }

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
        val type = cr.getType(uri).orEmpty()
        if (type.startsWith("image/")) Attachment(name, path = saveImage(uri, "attachments", 1568))
        else if (type.startsWith("video/")) saveVideo(uri, name)
        else {
            val b = (cr.openInputStream(uri) ?: error("تعذّر فتح الملف")).use { s ->
                val out = java.io.ByteArrayOutputStream(); val buf = ByteArray(16384)
                while (true) { val r = s.read(buf); if (r < 0) break; out.write(buf, 0, r); check(out.size() <= 512 * 1024) { "الملف أكبر من 512 ك.ب. أضف مجلده من «ملفاتي» ليقرأه الوكيل على أجزاء." } }
                out.toByteArray()
            }
            Attachment(name, text = SafFs.decode(b) ?: error("المرفقات المدعومة: الصور والفيديو والملفات النصية."))
        }
    }) { attachments.add(it) }.also { attaching++; it.invokeOnCompletion { attaching-- } }

    /** Takes stills evenly across the whole video. The video itself is neither copied nor sent. */
    private fun saveVideo(uri: Uri, name: String): Attachment {
        val r = MediaMetadataRetriever()
        try {
            r.setDataSource(a, uri)
            val ms = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0
            check(ms > 0) { "تعذّرت قراءة هذا الفيديو." }
            val n = (ms / 500).toInt().coerceIn(1, FRAMES)
            val at = List(n) { ms * (2 * it + 1) / (2 * n) }
            val shots = at.mapNotNull { t ->
                val b = r.getFrameAtTime(t * 1000, MediaMetadataRetriever.OPTION_CLOSEST) ?: r.getFrameAtTime(t * 1000) ?: return@mapNotNull null
                val k = minOf(1f, 640f / maxOf(b.width, b.height))
                val small = if (k < 1f) Bitmap.createScaledBitmap(b, (b.width * k).toInt().coerceAtLeast(1), (b.height * k).toInt().coerceAtLeast(1), true) else b
                val f = File(a.filesDir, "attachments/${UUID.randomUUID()}.jpg").apply { parentFile!!.mkdirs() }
                f.outputStream().use { small.compress(Bitmap.CompressFormat.JPEG, 72, it) }
                if (small !== b) small.recycle()
                b.recycle()
                f.path to (t / 1000).toInt()
            }
            check(shots.isNotEmpty()) { "تعذّرت قراءة هذا الفيديو." }
            return Attachment(name, path = shots.first().first, frames = shots.map { it.first }, times = shots.map { it.second }, seconds = ((ms + 500) / 1000).toInt())
        } catch (e: IllegalStateException) { throw e } catch (_: RuntimeException) { error("تعذّرت قراءة هذا الفيديو.") } finally { r.release() }
    }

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
