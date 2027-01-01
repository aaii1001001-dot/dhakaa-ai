package com.astry.code.ui

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.OpenInNew
import androidx.compose.material.icons.outlined.*
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.astry.code.AppVm
import com.astry.code.BuildConfig
import com.astry.code.Screen
import com.astry.code.agent.ALL_TOOLS
import com.astry.code.agent.BUILT_IN_AGENTS
import com.astry.code.agent.SKILL_TOOL
import com.astry.code.agent.STARTER_SKILLS
import com.astry.code.agent.TOOLS
import com.astry.code.agent.parseSkill
import com.astry.code.agent.skillName
import com.astry.code.data.Agent
import com.astry.code.data.Skill
import com.astry.code.llm.PROVIDERS
import com.astry.code.llm.caesar
import com.astry.code.llm.isFree
import com.astry.code.llm.strength
import java.util.UUID
import kotlin.math.roundToInt

val EFFORT = listOf("عادي", "متوسط", "عميق")

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun Sheet(title: String, onClose: () -> Unit, content: @Composable ColumnScope.() -> Unit) =
    ModalBottomSheet(onClose, sheetState = rememberModalBottomSheetState(true), containerColor = Color(0xFF121214), scrimColor = Color(0xB3000000)) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
            Text(title, Modifier.fillMaxWidth().padding(bottom = 8.dp), fontSize = 19.sp, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center)
            content()
        }
    }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ModelSheet(vm: AppVm) = Sheet("اختر النموذج", { vm.modelSheet = false }) {
    var q by remember { mutableStateOf("") }
    Group {
        RowItem(vm.provider.name, if (vm.ready()) "اضغط لتغيير المزود أو المفتاح" else if (vm.provider.needsKey) "أضف مفتاح API للبدء" else "أضف رابط السيرفر للبدء", Icons.Outlined.Cloud, trailing = { Icon(Icons.Rounded.UnfoldMore, null, tint = Dim) }) { vm.modelSheet = false; vm.providerSheet = true }
    }
    Spacer(Modifier.height(10.dp))
    Column(Modifier.fillMaxWidth().background(Card, RoundedCornerShape(20.dp)).then(if (vm.effort == 2) Modifier.border(1.dp, Ice.copy(alpha = .6f), RoundedCornerShape(20.dp)) else Modifier).padding(16.dp, 12.dp)) {
        Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween) { Text("التفكير", fontWeight = FontWeight.Medium); Text(EFFORT[vm.effort], color = if (vm.effort == 2) Ice else Dim) }
        Slider(vm.effort.toFloat(), { vm.chooseEffort(it.roundToInt()) }, Modifier.semantics { contentDescription = "مستوى التفكير" }, valueRange = 0f..2f, steps = 1, colors = SliderDefaults.colors(thumbColor = Pearl, activeTrackColor = Ice, inactiveTrackColor = Line, activeTickColor = Color.Black, inactiveTickColor = Dim))
        Text("النماذج التي لا تدعم هذا الخيار تعمل بمستواها المعتاد.", color = Dim, fontSize = 12.5.sp)
    }
    Spacer(Modifier.height(10.dp))
    if (vm.models.size > 8) Field(q, { q = it }, "ابحث عن نموذج", leading = Icons.Rounded.Search)
    var free by remember { mutableStateOf(false) }
    val anyFree = remember(vm.models) { vm.models.any(::isFree) }
    if (anyFree) Row(Modifier.padding(top = 10.dp), Arrangement.spacedBy(8.dp)) {
        listOf("الكل" to false, "المجاني فقط" to true).forEach { (t, v) -> PillBtn(t, Modifier.semantics { selected = free == v }, color = if (free == v) Pearl else CardHigh) { free = v } }
    }
    val shown = remember(vm.models, q, free) { vm.models.filter { (it.contains(q.trim(), true) || caesar(it)?.base?.contains(q.trim(), true) == true) && (!free || isFree(it)) }.sortedByDescending(::strength) }
    LazyColumn(Modifier.fillMaxWidth().heightIn(min = 120.dp, max = 420.dp), contentPadding = PaddingValues(vertical = 10.dp)) {
        if (vm.modelsLoading) item { Column(Modifier.fillMaxWidth().padding(16.dp), horizontalAlignment = Alignment.CenterHorizontally) { Logo(96.dp, breathing = true); Text("جارٍ تحميل النماذج…", color = Dim) } }
        vm.modelsError?.let { e -> item { Column(Modifier.fillMaxWidth().padding(8.dp), Arrangement.spacedBy(10.dp)) { Text(e, color = Red, fontSize = 14.sp); PillBtn("إعادة المحاولة", solid = false) { vm.loadModels() } } } }
        items(shown, key = { it }) { m ->
            val s = strength(m)
            RowItem(m, caesar(m)?.let { "${it.about} · مبني على \u2068${it.base}\u2069" } ?: listOfNotNull(if (isFree(m)) "مجاني" else null, if (s >= 6) "من الأقوى للكود والوكلاء" else if (s < 0) "صغير: للأسئلة السريعة، يتعثر في الألعاب والفيديو" else null).joinToString(" · ").ifEmpty { null }, trailing = { if (m == vm.model) Icon(Icons.Rounded.Check, "المختار", tint = Ice) }) { vm.chooseModel(m); vm.modelSheet = false }
        }
        // Some servers don't publish a list; the exact name can still be typed.
        if (q.isNotBlank() && q.trim() !in vm.models) item { RowItem("استخدم «${q.trim()}»", "اسم نموذج غير موجود في القائمة", Icons.Rounded.Add) { vm.chooseModel(q.trim()); vm.modelSheet = false } }
        if (!vm.modelsLoading && vm.models.isEmpty() && vm.ready()) item { Field(q, { q = it }, "أو اكتب اسم النموذج") }
    }
}

@Composable
fun ProviderSheet(vm: AppVm) = Sheet("المزود", { vm.providerSheet = false }) {
    val ctx = LocalContext.current
    var p by remember { mutableStateOf(vm.provider) }
    var key by remember(p) { mutableStateOf("") }
    var url by remember(p) { mutableStateOf(if (p.id == "astry") vm.astryServer else vm.customUrl) }
    var error by remember(p) { mutableStateOf<String?>(null) }
    val has = remember(p) { vm.hasKey(p) }
    Column(Modifier.verticalScroll(rememberScrollState()).padding(bottom = 20.dp), Arrangement.spacedBy(10.dp)) {
        @OptIn(ExperimentalLayoutApi::class)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            PROVIDERS.forEach { x -> PillBtn(x.name, Modifier.semantics { selected = x == p }, if (vm.hasKey(x)) Icons.Rounded.Check else null, color = if (x == p) Pearl else CardHigh) { p = x } }
        }
        if (p.id == "custom") {
            Field(url, { url = it }, "http://192.168.1.10:8642/v1", keyboard = KeyboardOptions(keyboardType = KeyboardType.Uri))
            Text("أي خادم متوافق مع OpenAI: خادم Hermes Agent أو Ollama أو LM Studio على جهازك. المفتاح اختياري.", color = Dim, fontSize = 13.sp)
        }
        if (p.id == "astry") {
            Text("نماذج جاهزة في التطبيق: Nova للاستخدام اليومي، وPro للكود والمهام الصعبة ويستهلك الحصة أسرع 3 مرات. لا تحتاج مفتاحاً، ولها حد يومي مجاني. تمر رسائلك عبر سيرفر ASTRY على Cloudflare.", color = Dim, fontSize = 14.sp, lineHeight = 22.sp)
            Field(url, { url = it }, "رابط السيرفر: astry-server.xxx.workers.dev", keyboard = KeyboardOptions(keyboardType = KeyboardType.Uri))
        } else Field(key, { key = it }, if (has) "المفتاح محفوظ. اكتب مفتاحاً جديداً لتغييره" else "مفتاح API", keyboard = KeyboardOptions(keyboardType = KeyboardType.Password), transform = PasswordVisualTransformation())
        if (p.id == "caesar") Text("سيزر ونيرو وصقر وبقية العائلة تعمل عبر موقع APInex، وهو وسيط مستقل عن ASTRY وعن أصحاب النماذج. تمر رسائلك عليه، فلا ترسل فيها كلمات مرور أو أشياء خاصة. المفتاح يبدأ بـ sk-apx.", color = Dim, fontSize = 14.sp, lineHeight = 22.sp)
        if (p.id != "astry") Text("يُشفَّر المفتاح ويبقى في هذا الهاتف، ولا يُرسل إلا إلى ${if (p.id == "caesar") "APInex" else p.name}.", color = Dim, fontSize = 13.sp)
        error?.let { Text(it, color = Red, fontSize = 14.sp) }
        PillBtn("حفظ واتصال", Modifier.fillMaxWidth()) {
            error = vm.chooseProvider(p, key.ifBlank { null }, url)
            if (error == null) { vm.providerSheet = false; vm.modelSheet = true }
        }
        if (p.keyUrl.isNotEmpty()) PillBtn("احصل على مفتاح", Modifier.fillMaxWidth(), Icons.AutoMirrored.Outlined.OpenInNew, solid = false) { runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(p.keyUrl))) } }
        if (has) PillBtn("حذف المفتاح المحفوظ", Modifier.fillMaxWidth(), Icons.Outlined.Delete, solid = false) { vm.chooseProvider(p, "", url); vm.providerSheet = false }
    }
}

@Composable
private fun Toggle(on: Boolean, label: String, onChange: (Boolean) -> Unit) = Switch(on, onChange, Modifier.semantics { contentDescription = label }, colors = SwitchDefaults.colors(checkedThumbColor = Color.Black, checkedTrackColor = Pearl, uncheckedThumbColor = Dim, uncheckedTrackColor = CardHigh, uncheckedBorderColor = Line))

@Composable
fun SettingsScreen(vm: AppVm) {
    val ctx = LocalContext.current
    var page by remember { mutableStateOf("") }
    var name by remember { mutableStateOf(vm.userName) }
    var rules by remember { mutableStateOf(vm.instructions) }
    DisposableEffect(Unit) { onDispose { vm.saveProfile(name, rules) } }
    androidx.lifecycle.compose.LifecycleEventEffect(androidx.lifecycle.Lifecycle.Event.ON_STOP) { vm.saveProfile(name, rules) }
    // Set by an editor with unsaved text, so the arrow asks before leaving it.
    var guard by remember { mutableStateOf<(() -> Unit)?>(null) }
    val back = { if (page.isEmpty()) vm.screen = Screen.HOME else page = "" }
    BackHandler(!vm.drawer, back)
    Column(Modifier.fillMaxSize().systemBarsPadding().imePadding().padding(horizontal = 14.dp)) {
        TopBar(when (page) { "memory" -> "الذاكرة"; "system" -> "برومبت النظام"; "licenses" -> "التراخيص"; "apps" -> "التطبيقات"; "skills" -> "السكلات"; else -> "الإعدادات" }, guard ?: back)
        Column(Modifier.verticalScroll(rememberScrollState()).padding(bottom = 32.dp)) {
            when (page) {
                "memory" -> {
                    LaunchedEffect(Unit) { vm.loadMemories() }
                    Text("حقائق حفظها الوكلاء عنك، وتُرسل مع كل محادثة.", Modifier.padding(8.dp), color = Dim, fontSize = 14.sp)
                    if (vm.memories.isEmpty()) Text("لا يوجد شيء محفوظ. قل لوكيلك «تذكّر أن…».", Modifier.fillMaxWidth().padding(32.dp), color = Dim, textAlign = TextAlign.Center)
                    else Group { vm.memories.forEach { m -> RowItem(m.text, trailing = { RoundBtn(Icons.Outlined.Delete, "حذف", tint = Dim) { vm.deleteMemory(m) } }) } }
                }
                "system" -> SystemPromptPage(vm)
                "apps" -> AppsPage(vm)
                "skills" -> SkillsPage(vm) { guard = it }
                "licenses" -> {
                    val text by produceState("") { value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { ctx.assets.open("licenses.txt").bufferedReader().readText() } }
                    Text(text, Modifier.padding(8.dp), color = Dim, fontSize = 12.5.sp, lineHeight = 19.sp)
                }
                else -> {
                    Section("أنت")
                    Field(name, { name = it }, "اسمك")
                    Spacer(Modifier.height(8.dp))
                    Field(rules, { rules = it }, "تعليمات دائمة لكل الوكلاء، مثل: رد باللهجة السعودية وباختصار", single = false, minHeight = 110.dp)
                    Section("الذكاء")
                    Group {
                        RowItem("النموذج", vm.model.ifEmpty { "لم تختر نموذجاً" }, Icons.Outlined.AutoAwesome) { vm.modelSheet = true; if (vm.models.isEmpty()) vm.loadModels() }
                        RowItem("المزود والمفتاح", vm.provider.name, Icons.Outlined.Key) { vm.providerSheet = true }
                        RowItem("برومبت النظام", if (vm.systemPrompt.isEmpty()) "غير مكتوب" else vm.systemPrompt.lineSequence().first(), Icons.Outlined.Terminal) { page = "system" }
                        RowItem("التطبيقات", if (vm.connections.isEmpty()) "اربط GitHub وغيره بالوكلاء" else vm.connections.joinToString("، ") { it.name }, Icons.Outlined.Extension) { page = "apps" }
                        RowItem("السكلات", if (vm.skills.isEmpty()) "علّم الوكلاء طريقة شغلك" else "${vm.skills.count { it.on }} مفعّل من ${vm.skills.size}", Icons.Outlined.School) { page = "skills" }
                        RowItem("الوكلاء", "${vm.agents.size} وكيلاً", Icons.Outlined.Groups) { vm.screen = Screen.AGENTS }
                        RowItem("الذاكرة", "ما يتذكره الوكلاء عنك", Icons.Outlined.Psychology) { page = "memory" }
                    }
                    Section("الموافقات")
                    Group {
                        RowItem("ملفات الجوال", "مغلق: يعمل الوكلاء في السحابة فقط. مفتوح: يصلون أيضاً إلى المجلدات التي أضفتها في «ملفاتي».", Icons.Outlined.Folder, trailing = { Toggle(vm.phoneFiles, "ملفات الجوال", vm::choosePhoneFiles) })
                        RowItem("احتياطي مجاني", "إذا خلصت حصة نموذجك أو تعطل، يكمل نموذج مجاني من OpenRouter (إذا حفظت مفتاحه) أو ASTRY. تنتقل المحادثة إلى ذلك المزود.", Icons.Outlined.Cloud, trailing = { Toggle(vm.backup, "احتياطي مجاني", vm::chooseBackup) })
                        RowItem("يشتغل وحده", "يعدّل الملفات ويفتح صفحات الويب بدون سؤالك. الحذف يحتاج موافقتك دائماً.", Icons.Outlined.Bolt, trailing = { Toggle(vm.autonomous, "يشتغل وحده", vm::chooseAutonomous) })
                    }
                    Section("التطبيق")
                    Group {
                        RowItem("حجم الخط", when { vm.textScale < 1f -> "صغير"; vm.textScale > 1.2f -> "كبير جداً"; vm.textScale > 1f -> "كبير"; else -> "عادي" }, Icons.Outlined.FormatSize, trailing = {
                            Row { listOf(.9f to "ص", 1f to "ع", 1.15f to "ك", 1.3f to "ك+").forEach { (v, t) ->
                                Box(Modifier.size(48.dp).clip(CircleShape).background(if (vm.textScale == v) Pearl else Color.Transparent).clickable(role = Role.RadioButton) { vm.chooseTextScale(v) }.semantics { contentDescription = "حجم الخط ${v}"; selected = vm.textScale == v }, Alignment.Center) { Text(t, color = if (vm.textScale == v) Color.Black else Dim, fontSize = 14.sp) }
                            } }
                        })
                        RowItem("الإصدار", BuildConfig.VERSION_NAME, Icons.Outlined.Info)
                        RowItem("التراخيص", "المشاريع المفتوحة المستخدمة", Icons.Outlined.Gavel) { page = "licenses" }
                    }
                }
            }
        }
    }
}

private class AppKind(val name: String, val url: String, val help: String, val site: String)

private val APP_KINDS = listOf(
    AppKind("GitHub", "https://api.githubcopilot.com/mcp/", "أنشئ Personal access token من GitHub واختر المستودعات والصلاحيات التي تريدها فقط، ثم الصقه هنا.", "https://github.com/settings/personal-access-tokens/new"),
    AppKind("Zapier", "", "من Zapier أنشئ MCP Server وأضف إليه تطبيقاتك، مثل Gmail وGoogle Sheets، ثم انسخ رابطه إلى هنا. المفتاح مطلوب فقط إذا أعطاك Zapier مفتاحاً منفصلاً.", "https://mcp.zapier.com"),
    AppKind("تطبيق آخر", "", "أي تطبيق يعطيك رابط MCP (HTTP) مع مفتاح أو بدونه. التطبيقات التي تطلب تسجيل الدخول من المتصفح غير مدعومة بعد.", ""),
)

@Composable
private fun AppsPage(vm: AppVm) {
    val ctx = LocalContext.current
    var kind by remember { mutableStateOf(APP_KINDS.first()) }
    var name by remember(kind) { mutableStateOf(if (kind === APP_KINDS.last()) "" else kind.name) }
    var url by remember(kind) { mutableStateOf(kind.url) }
    var key by remember(kind) { mutableStateOf("") }
    var error by remember(kind) { mutableStateOf<String?>(null) }
    LaunchedEffect(Unit) { vm.checkApps() }
    Text("اربط تطبيقاتك ليستخدمها الوكلاء من المحادثة. أي إجراء يغيّر شيئاً يحتاج موافقتك، إلا إذا فعّلت «يشتغل وحده».", Modifier.padding(8.dp), color = Dim, fontSize = 14.sp, lineHeight = 22.sp)
    if (vm.connections.isNotEmpty()) Group {
        vm.connections.forEach { c ->
            RowItem(c.name, vm.appErrors[c.id] ?: vm.appTools[c.id]?.let { "متصل · $it أداة" } ?: "جارٍ الاتصال…", Icons.Outlined.Extension, trailing = { RoundBtn(Icons.Outlined.Delete, "فصل ${c.name}", tint = Dim) { vm.unlink(c) } })
        }
    }
    Section("ربط تطبيق جديد")
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) { APP_KINDS.forEach { k -> PillBtn(k.name, Modifier.semantics { selected = k === kind }, color = if (k === kind) Pearl else CardHigh) { kind = k } } }
        Text(kind.help, Modifier.padding(horizontal = 8.dp), color = Dim, fontSize = 13.5.sp, lineHeight = 21.sp)
        if (kind.site.isNotEmpty()) PillBtn("افتح ${kind.name}", Modifier.fillMaxWidth(), Icons.AutoMirrored.Outlined.OpenInNew, solid = false) { runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(kind.site))) } }
        if (kind === APP_KINDS.last()) Field(name, { name = it }, "اسم التطبيق")
        if (kind.url.isEmpty()) Field(url, { url = it }, "رابط MCP", keyboard = KeyboardOptions(keyboardType = KeyboardType.Uri))
        Field(key, { key = it }, if (kind.url.isEmpty()) "المفتاح (اختياري)" else "المفتاح", keyboard = KeyboardOptions(keyboardType = KeyboardType.Password), transform = PasswordVisualTransformation())
        Text("يُشفَّر المفتاح ويبقى في هذا الهاتف، ولا يُرسل إلا إلى التطبيق نفسه.", Modifier.padding(horizontal = 8.dp), color = Dim, fontSize = 13.sp)
        error?.let { Text(it, Modifier.padding(horizontal = 8.dp), color = Red, fontSize = 14.sp) }
        PillBtn(if (vm.linking) "جارٍ الربط…" else "اربط", Modifier.fillMaxWidth(), enabled = !vm.linking && url.isNotBlank() && (kind.url.isEmpty() || key.isNotBlank())) {
            error = null
            vm.link(name, url, key) { why -> if (why == null) { key = ""; vm.toast = "تم ربط $name" } else error = why }
        }
    }
}

@Composable
private fun SkillsPage(vm: AppVm, guard: ((() -> Unit)?) -> Unit) {
    var edit by remember { mutableStateOf<Skill?>(null) }
    var link by remember { mutableStateOf<String?>(null) }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { u -> if (u != null) vm.installSkill(u) }
    edit?.let { SkillEditor(vm, it, guard) { edit = null }; return }
    Text("السكل تعليمات لنوع معيّن من الشغل. يستخدمه الوكيل وحده عندما يناسب طلبك، أو اكتب /اسم-السكل في رسالتك.", Modifier.padding(8.dp), color = Dim, fontSize = 14.sp, lineHeight = 22.sp)
    if (vm.skills.isNotEmpty()) Group {
        vm.skills.forEach { s -> RowItem(s.name, s.description.take(120).ifEmpty { null }, trailing = { Toggle(s.on, s.name) { on -> vm.saveSkill(s.copy(on = on)) } }) { edit = s } }
    }
    Section("إضافة سكل")
    Group {
        RowItem("اكتب سكل", "اكتبه بنفسك أو الصقه", Icons.Outlined.Edit) { edit = Skill(0, "", "", "") }
        RowItem("من رابط", "رابط GitHub أو رابط ملف SKILL.md", Icons.Outlined.Link) { link = "" }
        RowItem("من ملف", "SKILL.md أو zip", Icons.Outlined.UploadFile) { pick.launch(arrayOf("*/*")) }
    }
    if (vm.skillsBusy) Text("جارٍ إضافة السكل…", Modifier.padding(12.dp), color = Dim, fontSize = 14.sp)
    val ready = STARTER_SKILLS.filter { vm.sameName(it) == null }
    if (ready.isNotEmpty()) {
        Section("جاهزة")
        Group { ready.forEach { s -> RowItem(s.name, s.description, trailing = { RoundBtn(Icons.Rounded.Add, "أضف ${s.name}", bg = CardHigh) { vm.keepSkills(listOf(s)) } }) } }
    }
    Text("أضف السكلات من مصدر تثق فيه، لأن الوكيل يتبع تعليماتها.", Modifier.padding(8.dp, 12.dp), color = Dim, fontSize = 13.sp)
    link?.let { l ->
        Dialog("سكل من رابط", { link = null }, "أضف", onConfirm = { if (l.isNotBlank()) { vm.installSkill(l); link = null } }) { Field(l, { link = it }, "https://github.com/…", keyboard = KeyboardOptions(keyboardType = KeyboardType.Uri)) }
    }
    val waiting = vm.skillsWaiting
    if (waiting.isNotEmpty()) Dialog("استبدال الموجود؟", { vm.skillsWaiting = emptyList() }, "استبدال", danger = true, onConfirm = { vm.keepSkills(waiting) }) {
        Text("عندك سكل بنفس الاسم: ${waiting.filter { vm.sameName(it) != null }.joinToString("، ") { it.name }}. ستحل النسخة الجديدة مكانه وتُفقد تعديلاتك عليه.", color = Dim)
    }
}

@Composable
private fun SkillEditor(vm: AppVm, start: Skill, guard: ((() -> Unit)?) -> Unit, onClose: () -> Unit) {
    var name by remember { mutableStateOf(start.name) }
    var about by remember { mutableStateOf(start.description) }
    var body by remember { mutableStateOf(start.body) }
    var ask by remember { mutableStateOf("") }
    val next = start.copy(name = skillName(name), description = about.trim(), body = body.trim())
    val changed = name != start.name || about != start.description || body != start.body
    val leave = { if (changed) ask = "leave" else onClose() }
    val current by rememberUpdatedState(leave)
    DisposableEffect(Unit) { guard { current() }; onDispose { guard(null) } }
    BackHandler(onBack = leave)
    Section("الاسم"); Field(name, { name = it }, "مثل: تقرير-أسبوعي")
    Section("متى يُستخدم؟"); Field(about, { about = it }, "مثل: عند كتابة تقرير أسبوعي للمدير", single = false)
    Section("التعليمات"); Field(body, { t ->
        // A whole SKILL.md pasted here fills the fields from its header.
        val whole = if (name.isBlank() && t.trimStart().startsWith("---")) runCatching { parseSkill(t, "") }.getOrNull()?.takeIf { it.body != t.trim() } else null
        if (whole != null) { name = whole.name; about = whole.description; body = whole.body } else body = t
    }, "اكتب الخطوات والأسلوب الذي تريده بالتفصيل", single = false, minHeight = 260.dp, style = androidx.compose.material3.LocalTextStyle.current.copy(fontSize = 14.sp, lineHeight = 23.sp))
    if (start.files.isNotEmpty()) { Section("ملفات مرفقة"); Text(start.files.keys.joinToString("\n"), Modifier.padding(horizontal = 8.dp), color = Dim, fontSize = 13.sp, lineHeight = 21.sp) }
    val taken = name.isNotBlank() && vm.sameName(next) != null
    if (taken) Text("عندك سكل بهذا الاسم.", Modifier.padding(8.dp), color = Red, fontSize = 14.sp)
    PillBtn("حفظ", Modifier.fillMaxWidth().padding(top = 14.dp), enabled = name.isNotBlank() && about.isNotBlank() && body.isNotBlank() && !taken) { vm.saveSkill(next); onClose() }
    if (start.id != 0L) PillBtn("حذف السكل", Modifier.fillMaxWidth().padding(top = 8.dp), Icons.Outlined.Delete, solid = false) { ask = "delete" }
    if (ask == "delete") Dialog("حذف ${start.name}؟", { ask = "" }, "حذف", danger = true, onConfirm = { vm.deleteSkill(start); onClose() }) { Text("سيُحذف السكل وملفاته من هذا الهاتف.", color = Dim) }
    if (ask == "leave") Dialog("لم تحفظ التعديلات", { ask = "" }, "تجاهلها", danger = true, onConfirm = onClose) { Text("إذا خرجت الآن ستفقد ما كتبته.", color = Dim) }
}

/** Saved when leaving the page, so closing the app or pressing back never loses what was written. */
@Composable
private fun SystemPromptPage(vm: AppVm) {
    var text by remember { mutableStateOf(vm.systemPrompt) }
    DisposableEffect(Unit) { onDispose { vm.saveSystemPrompt(text) } }
    androidx.lifecycle.compose.LifecycleEventEffect(androidx.lifecycle.Lifecycle.Event.ON_STOP) { vm.saveSystemPrompt(text) }
    Text("يُرسل مع كل رسالة، لكل الوكلاء وكل النماذج، وله الأولوية على شخصية الوكيل وأسلوبه. اتركه فارغاً لإيقافه.", Modifier.padding(8.dp), color = Dim, fontSize = 14.sp, lineHeight = 22.sp)
    Field(text, { text = it }, "مثال: أنت مساعد برمجي سعودي. رد بلهجتي، ابدأ بالحل مباشرة، واشرح الكود في سطرين.", single = false, minHeight = 320.dp)
    Row(Modifier.fillMaxWidth().padding(top = 10.dp), Arrangement.spacedBy(10.dp), Alignment.CenterVertically) {
        Text("${text.length} حرف", Modifier.weight(1f).padding(horizontal = 8.dp), color = Dim, fontSize = 13.sp)
        if (text.isNotEmpty()) PillBtn("مسح", solid = false) { text = "" }
        PillBtn("حفظ", enabled = text.trim() != vm.systemPrompt) { vm.saveSystemPrompt(text); vm.toast = "حُفظ برومبت النظام" }
    }
}

// ---- agents

@Composable
fun AgentsScreen(vm: AppVm) {
    var edit by remember { mutableStateOf<Agent?>(null) }
    edit?.let { AgentEditor(vm, it) { edit = null }; return }
    BackHandler(!vm.drawer) { vm.screen = Screen.HOME }
    Column(Modifier.fillMaxSize().systemBarsPadding().padding(horizontal = 14.dp)) {
        TopBar("الوكلاء", { vm.screen = Screen.HOME }) {
            RoundBtn(Icons.Rounded.Add, "وكيل جديد", bg = Card, inner = 42.dp) { edit = Agent("custom_" + UUID.randomUUID().toString().take(8), "", "", "", ALL_TOOLS, "من صنعك", custom = true) }
        }
        LazyVerticalGrid(GridCells.Adaptive(156.dp), contentPadding = PaddingValues(top = 8.dp, bottom = 28.dp), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            items(vm.agents, key = { it.id }) { x ->
                val on = x.id == vm.agentId
                Box(
                    Modifier.fillMaxWidth().height(206.dp).clip(RoundedCornerShape(24.dp)).background(Card).then(if (on) Modifier.border(1.5.dp, Pearl, RoundedCornerShape(24.dp)) else Modifier)
                        .clickable(onClickLabel = "اختيار ${x.name}", role = Role.Button) { vm.pickAgent(x.id); vm.agentTab = true; vm.screen = Screen.HOME }.semantics { selected = on },
                ) {
                    Column(Modifier.fillMaxWidth().padding(14.dp, 16.dp), Arrangement.spacedBy(4.dp), Alignment.CenterHorizontally) {
                        Avatar(x, 76.dp)
                        Text(x.name, Modifier.padding(top = 4.dp), fontSize = 17.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
                        Text(x.role, color = Dim, fontSize = 13.sp, lineHeight = 19.sp, textAlign = TextAlign.Center, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        Text(x.source.substringBefore(" ·"), color = Faint, fontSize = 11.5.sp, lineHeight = 16.sp)
                    }
                    RoundBtn(Icons.Outlined.Tune, "تعديل ${x.name}", Modifier.align(Alignment.TopEnd), tint = Dim, iconSize = 18.dp) { edit = x }
                }
            }
        }
    }
}

@Composable
private fun AgentEditor(vm: AppVm, start: Agent, onClose: () -> Unit) {
    var x by remember { mutableStateOf(start) }
    var reset by remember { mutableStateOf(false) }
    val exists = vm.agents.any { it.id == start.id }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { u -> if (u != null) vm.importAvatar(u) { x = x.copy(avatar = it) } }
    BackHandler(onBack = onClose)
    Column(Modifier.fillMaxSize().systemBarsPadding().imePadding().padding(horizontal = 14.dp)) {
        TopBar(if (exists) start.name else "وكيل جديد", onClose)
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()), Arrangement.spacedBy(8.dp)) {
            Column(Modifier.fillMaxWidth(), Arrangement.spacedBy(10.dp), Alignment.CenterHorizontally) {
                Avatar(x, 116.dp)
                PillBtn("تغيير الشخصية", icon = Icons.Outlined.Image, solid = false) { pick.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }
            }
            Section("الاسم"); Field(x.name, { x = x.copy(name = it) }, "مثل: صقر")
            Section("الوصف"); Field(x.role, { x = x.copy(role = it) }, "ماذا يفعل؟")
            Section("تعليماته"); Field(x.prompt, { x = x.copy(prompt = it) }, "اكتب شخصيته وطريقة عمله بالتفصيل", single = false, minHeight = 180.dp, style = androidx.compose.material3.LocalTextStyle.current.copy(fontSize = 14.sp, lineHeight = 23.sp))
            Section("أدواته")
            Group { TOOLS.filter { it.name != SKILL_TOOL }.forEach { t -> RowItem(t.label, trailing = { Toggle(t.name in x.tools, t.label) { on -> x = x.copy(tools = if (on) x.tools + t.name else x.tools - t.name) } }) } }
            if (start.custom) { if (exists) PillBtn("حذف الوكيل", Modifier.fillMaxWidth().padding(top = 12.dp), Icons.Outlined.Delete, solid = false) { reset = true } }
            else if (BUILT_IN_AGENTS.none { it == start }) PillBtn("استرجاع الأصلي", Modifier.fillMaxWidth().padding(top = 12.dp), Icons.Rounded.Refresh, solid = false) { reset = true }
            Spacer(Modifier.height(12.dp))
        }
        PillBtn("حفظ", Modifier.fillMaxWidth().padding(vertical = 10.dp), enabled = x.name.isNotBlank() && x.prompt.isNotBlank()) { vm.saveAgent(x.copy(name = x.name.trim())); onClose() }
    }
    if (reset) Dialog(if (start.custom) "حذف ${start.name}؟" else "استرجاع الأصلي؟", { reset = false }, if (start.custom) "حذف" else "استرجاع", danger = true, onConfirm = { vm.resetAgent(start); onClose() }) {
        Text(if (start.custom) "ستبقى محادثاته محفوظة، ويكملها مورفي." else "ستُفقد تعديلاتك على ${start.name}.", color = Dim)
    }
}
