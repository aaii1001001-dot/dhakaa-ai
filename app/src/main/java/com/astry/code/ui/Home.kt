package com.astry.code.ui

import android.content.Intent
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Chat
import androidx.compose.material.icons.automirrored.rounded.InsertDriveFile
import androidx.compose.material.icons.outlined.*
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.astry.code.AppVm
import com.astry.code.Screen
import com.astry.code.agent.CLOUD_TOOLS
import com.astry.code.agent.REVIEW_OK
import com.astry.code.agent.Risk
import com.astry.code.agent.SKILL_TOOL
import com.astry.code.agent.TOOL
import com.astry.code.agent.cloudLinks
import com.astry.code.agent.describe
import com.astry.code.data.Attachment
import com.astry.code.data.Chat
import com.astry.code.data.Msg
import com.astry.code.data.Project
import com.astry.code.data.objects
import com.astry.code.data.str
import kotlinx.coroutines.delay
import org.json.JSONObject
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId

@Composable
fun AstryApp(vm: AppVm) {
    var voice by rememberSaveable { mutableStateOf(false) }
    var saving by remember { mutableStateOf<Chat?>(null) }
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/markdown")) { u -> val c = saving; saving = null; if (u != null && c != null) vm.export(c, u) }
    LaunchedEffect(vm.exporting) {
        val c = vm.exporting ?: return@LaunchedEffect
        saving = c; vm.exporting = null
        try { save.launch(c.title.replace(Regex("[\\\\/:*?\"<>|\\n]"), " ").trim().take(50) + ".md") } catch (_: android.content.ActivityNotFoundException) { vm.toast = "لا يوجد مدير ملفات في هذا الهاتف." }
    }
    val mic = rememberMic({ vm.toast = "المحادثة الصوتية تحتاج إذن الميكروفون." }) { voice = true }
    Box(Modifier.fillMaxSize().background(Color.Black)) {
        AnimatedContent(vm.screen, transitionSpec = { (fadeIn(tween(220)) + scaleIn(tween(220), .97f)) togetherWith fadeOut(tween(120)) }, label = "screen") { s ->
            when (s) {
                Screen.HOME -> HomeScreen(vm, mic)
                Screen.FILES -> FilesScreen(vm)
                Screen.AGENTS -> AgentsScreen(vm)
                Screen.SETTINGS -> SettingsScreen(vm)
            }
        }
        AnimatedVisibility(vm.drawer, enter = slideInHorizontally(tween(280)) { it / 3 } + fadeIn(tween(220)), exit = slideOutHorizontally(tween(220)) { it / 3 } + fadeOut(tween(180))) { Drawer(vm) }
        if (voice) VoiceMode(vm) { voice = false }
        vm.preview?.let { u -> androidx.compose.runtime.key(u) { Preview(vm, u) } }
        vm.toast?.let { t ->
            LaunchedEffect(t) { delay(4000); if (vm.toast == t) vm.toast = null }
            Text(t, Modifier.align(Alignment.TopCenter).statusBarsPadding().padding(16.dp).clip(RoundedCornerShape(18.dp)).background(Pearl).clickable { vm.toast = null }.padding(18.dp, 12.dp).semantics { liveRegion = LiveRegionMode.Polite }, color = Color.Black)
        }
    }
    if (vm.modelSheet) ModelSheet(vm)
    if (vm.providerSheet) ProviderSheet(vm)
    ApprovalDialog(vm)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun HomeScreen(vm: AppVm, onVoice: () -> Unit) {
    val empty = vm.messages.isEmpty() && vm.chatId == null
    if (!empty && !vm.drawer) BackHandler { vm.newChat() }
    if (empty && vm.agentTab && !vm.drawer) BackHandler { vm.agentTab = false }
    val focus = LocalFocusManager.current
    Column(Modifier.fillMaxSize().systemBarsPadding().imePadding()) {
        HomeBar(vm, empty)
        Box(Modifier.weight(1f).fillMaxWidth().clickable(remember { androidx.compose.foundation.interaction.MutableInteractionSource() }, null) { focus.clearFocus() }) {
            if (!empty) ChatList(vm)
            else AnimatedContent(vm.agentTab, transitionSpec = { fadeIn(tween(260)) togetherWith fadeOut(tween(140)) }, label = "tab") { tab ->
                if (tab) Greeting(vm) else Box(Modifier.fillMaxSize(), Alignment.Center) { Logo(190.dp) }
            }
        }
        Composer(vm, onVoice)
        if (empty && !WindowInsets.isImeVisible) BottomTabs(vm)
        Spacer(Modifier.height(8.dp))
    }
}

@Composable
private fun HomeBar(vm: AppVm, empty: Boolean) {
    var menu by remember { mutableStateOf(false) }
    var rename by remember { mutableStateOf(false) }
    var delete by remember { mutableStateOf(false) }
    val chat = vm.chats.firstOrNull { it.id == vm.chatId }
    Box(Modifier.fillMaxWidth().height(60.dp).padding(horizontal = 8.dp)) {
        RoundBtn(Icons.Rounded.Menu, "القائمة", Modifier.align(Alignment.CenterStart)) { vm.drawer = true }
        Row(
            Modifier.align(Alignment.Center).clip(CircleShape).clickable(onClickLabel = "تغيير الوكيل", role = Role.Button) { vm.screen = Screen.AGENTS }.heightIn(min = 48.dp).padding(horizontal = 12.dp),
            Arrangement.spacedBy(8.dp), Alignment.CenterVertically,
        ) {
            if (empty && !vm.agentTab) { Logo(34.dp); Text("ASTRY", fontWeight = FontWeight.SemiBold, letterSpacing = 3.sp) }
            else { Avatar(vm.agent, 32.dp); Text(vm.agent.name, fontWeight = FontWeight.Medium, maxLines = 1) }
        }
        Box(Modifier.align(Alignment.CenterEnd)) {
            RoundBtn(Icons.Rounded.MoreHoriz, "خيارات") { menu = true }
            DropdownMenu(menu, { menu = false }, shape = RoundedCornerShape(18.dp), containerColor = Card) {
                MenuRow("محادثة جديدة", Icons.Outlined.EditNote) { menu = false; vm.newChat() }
                MenuRow("تغيير الوكيل", Icons.Outlined.Groups) { menu = false; vm.screen = Screen.AGENTS }
                if (chat != null) {
                    MenuRow("تصدير المحادثة", Icons.Outlined.FileDownload) { menu = false; vm.exporting = chat }
                    MenuRow("إعادة التسمية", Icons.Outlined.DriveFileRenameOutline) { menu = false; rename = true }
                    MenuRow("حذف المحادثة", Icons.Outlined.Delete, Red) { menu = false; delete = true }
                }
            }
        }
    }
    if (chat != null && rename) RenameChat(vm, chat) { rename = false }
    if (chat != null && delete) DeleteChat(vm, chat) { delete = false }
}

@Composable
fun MenuRow(text: String, icon: ImageVector, color: Color = Ink, onClick: () -> Unit) =
    DropdownMenuItem({ Text(text, color = color) }, onClick, leadingIcon = { Icon(icon, null, Modifier.size(20.dp), tint = color) })

@Composable
private fun RenameChat(vm: AppVm, c: Chat, close: () -> Unit) {
    var t by remember { mutableStateOf(c.title) }
    Dialog("إعادة تسمية المحادثة", close, "حفظ", onConfirm = { vm.renameChat(c, t); close() }) { Field(t, { t = it }, "اسم المحادثة") }
}

@Composable
private fun DeleteChat(vm: AppVm, c: Chat, close: () -> Unit) =
    Dialog("حذف المحادثة؟", close, "حذف", danger = true, onConfirm = { vm.deleteChat(c); close() }) { Text("ستُحذف «${c.title}» نهائياً من هذا الهاتف.", color = Dim) }

@Composable
private fun BottomTabs(vm: AppVm) {
    Row(Modifier.fillMaxWidth().padding(top = 12.dp), Arrangement.Center) {
        Row(Modifier.glass().padding(5.dp)) {
            listOf(false, true).forEach { t ->
                val on = vm.agentTab == t
                Column(
                    Modifier.width(100.dp).clip(CircleShape).then(if (on) Modifier.background(Color(0xFF26262B)).border(1.dp, Line, CircleShape) else Modifier)
                        .clickable(role = Role.Tab) { vm.agentTab = t }.semantics { selected = on }.padding(vertical = 5.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    if (t) Avatar(vm.agent, 24.dp) else Icon(Icons.Outlined.Home, null, Modifier.size(24.dp))
                    Text(if (t) vm.agent.name else "الرئيسية", fontSize = 12.sp, lineHeight = 18.sp, color = if (on) Ink else Dim, maxLines = 1)
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Greeting(vm: AppVm) {
    val hello = if (LocalTime.now().hour in 4..11) "صباح الخير" else "مساء الخير"
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp), Arrangement.spacedBy(12.dp, Alignment.Bottom)) {
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Avatar(vm.agent, 56.dp)
            Text(if (vm.userName.isEmpty()) hello else "$hello يا ${vm.userName}", fontSize = 22.sp, lineHeight = 32.sp, fontWeight = FontWeight.SemiBold)
        }
        vm.projects.firstOrNull { it.id == vm.chatProject }?.let { p -> Text("\u200Fمشروع: ${p.name}", color = Ice, fontSize = 14.sp) }
        Text("أنا ${vm.agent.name}. ${vm.agent.role}.", color = Dim, fontSize = 16.sp, lineHeight = 26.sp)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Chip("وش تقدر تسوي؟", Icons.AutoMirrored.Outlined.Chat) { vm.send("وش تقدر تسوي لي؟ عطني أمثلة قصيرة.") }
            Chip("اعرض ملفاتي المشتركة", Icons.Outlined.Folder) { vm.send("اعرض المجلدات التي شاركتها معك ولخّص ما فيها.") }
            Chip("بدّل الوكيل", Icons.Outlined.Groups) { vm.screen = Screen.AGENTS }
        }
    }
}

@Composable
private fun Chip(text: String, icon: ImageVector, onClick: () -> Unit) = Row(
    Modifier.heightIn(min = 48.dp).clip(CircleShape).background(Card).border(1.dp, Line, CircleShape).clickable(role = Role.Button, onClick = onClick).padding(horizontal = 16.dp),
    Arrangement.spacedBy(8.dp), Alignment.CenterVertically,
) { Icon(icon, null, Modifier.size(18.dp)); Text(text, fontSize = 14.sp) }

@Composable
private fun Composer(vm: AppVm, onVoice: () -> Unit) {
    var menu by remember { mutableStateOf(false) }
    var before by remember { mutableStateOf("") }
    val rec = rememberDictation({ t, _ -> vm.input = (before + " " + t).trim() }) { it?.let { e -> vm.toast = e } }
    val mic = rememberMic({ vm.toast = "الإملاء يحتاج إذن الميكروفون." }) { before = vm.input; rec.start() }
    val images = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(5)) { l -> l.forEach(vm::attach) }
    val files = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { l -> l.forEach(vm::attach) }
    val focus = LocalFocusManager.current
    Column(Modifier.padding(horizontal = 14.dp).fillMaxWidth().clip(RoundedCornerShape(28.dp)).background(Color(0xFF202024)).border(1.dp, Line, RoundedCornerShape(28.dp)).animateContentSize(tween(160)).padding(6.dp)) {
        if (vm.attachments.isNotEmpty()) Row(Modifier.horizontalScroll(rememberScrollState()).padding(8.dp), Arrangement.spacedBy(8.dp)) {
            vm.attachments.toList().forEach { x -> AttachmentChip(x) { vm.attachments.remove(x) } }
        }
        if (vm.attaching > 0) Row(Modifier.padding(14.dp, 8.dp), Arrangement.spacedBy(10.dp), Alignment.CenterVertically) { Logo(28.dp, breathing = true); Text("جارٍ تجهيز المرفق…", color = Dim, fontSize = 13.sp) }
        BasicTextField(
            vm.input, { vm.input = it }, Modifier.fillMaxWidth().padding(14.dp, 12.dp).semantics { contentDescription = "اكتب رسالتك" },
            textStyle = LocalTextStyle.current.copy(fontSize = 16.sp, lineHeight = 25.sp, textDirection = TextDirection.ContentOrRtl), cursorBrush = SolidColor(Ink), maxLines = 7,
            decorationBox = { f -> if (vm.input.isEmpty()) Text(if (rec.listening) "أسمعك…" else "اسأل ${vm.agent.name}...", color = Faint, fontSize = 16.sp); f() },
        )
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box {
                RoundBtn(Icons.Rounded.Add, "إرفاق", bg = Color(0xFF2C2C31), inner = 42.dp) { menu = true }
                DropdownMenu(menu, { menu = false }, shape = RoundedCornerShape(18.dp), containerColor = Card) {
                    MenuRow("صور", Icons.Outlined.Image) { menu = false; images.launch(androidx.activity.result.PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }
                    MenuRow("فيديو", Icons.Outlined.Movie) { menu = false; images.launch(androidx.activity.result.PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.VideoOnly)) }
                    MenuRow("ملفات نصية وكود", Icons.Outlined.AttachFile) { menu = false; files.launch(arrayOf("*/*")) }
                    MenuRow("مجلد أو مشروع", Icons.Outlined.Folder) { menu = false; vm.screen = Screen.FILES }
                }
            }
            Box(Modifier.weight(1f)) { Row(
                Modifier.padding(horizontal = 4.dp).height(48.dp).clip(CircleShape).clickable(onClickLabel = "اختيار النموذج", role = Role.Button) { vm.modelSheet = true; if (vm.models.isEmpty()) vm.loadModels() }.padding(vertical = 3.dp)
                    .background(Color(0xFF2C2C31), CircleShape).padding(horizontal = 16.dp),
                Arrangement.spacedBy(6.dp), Alignment.CenterVertically,
            ) {
                Text(vm.model.substringAfterLast('/').ifEmpty { "اختر النموذج" }, Modifier.weight(1f, false), fontSize = 14.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (vm.effort > 0) Text(EFFORT[vm.effort], color = Dim, fontSize = 13.sp, maxLines = 1)
            } }
            RoundBtn(if (rec.listening) Icons.Rounded.Stop else Icons.Rounded.MicNone, if (rec.listening) "إيقاف الإملاء" else "إملاء", bg = Color(0xFF2C2C31), inner = 42.dp, tint = if (rec.listening) Red else Ink) { if (rec.listening) rec.stop() else mic() }
            val canSend = vm.input.isNotBlank() || vm.attachments.isNotEmpty()
            when {
                vm.running -> RoundBtn(Icons.Rounded.Stop, "إيقاف الرد", bg = Pearl, inner = 42.dp, tint = Color.Black) { vm.stop() }
                canSend -> RoundBtn(Icons.Rounded.ArrowUpward, "إرسال", bg = Pearl, inner = 42.dp, tint = Color.Black) { if (vm.send()) focus.clearFocus() }
                else -> RoundBtn(Icons.Rounded.GraphicEq, "محادثة صوتية", bg = Pearl, inner = 42.dp, tint = Color.Black, onClick = onVoice)
            }
        }
    }
}

@Composable
private fun AttachmentChip(x: Attachment, onRemove: (() -> Unit)?) {
    Box {
        if (x.path != null) FileImage(x.path, Modifier.size(84.dp).clip(RoundedCornerShape(16.dp)))
        if (x.frames.isNotEmpty()) Row(Modifier.align(Alignment.BottomStart).padding(6.dp).background(Color(0xCC000000), CircleShape).padding(horizontal = 6.dp, vertical = 2.dp), Arrangement.spacedBy(3.dp), Alignment.CenterVertically) {
            Icon(Icons.Outlined.Movie, "فيديو", Modifier.size(12.dp)); Text("%d:%02d".format(java.util.Locale.US, x.seconds / 60, x.seconds % 60), fontSize = 11.sp, lineHeight = 14.sp)
        }
        if (x.path == null) Row(Modifier.widthIn(max = 220.dp).height(52.dp).background(CardHigh, RoundedCornerShape(16.dp)).padding(start = 12.dp, end = if (onRemove != null) 44.dp else 12.dp), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
            Icon(Icons.AutoMirrored.Rounded.InsertDriveFile, null, Modifier.size(20.dp), tint = Dim)
            Text(x.name, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (onRemove != null) RoundBtn(Icons.Rounded.Close, "إزالة ${x.name}", Modifier.align(Alignment.TopEnd), bg = Color(0xCC000000), inner = 26.dp, iconSize = 15.dp, onClick = onRemove)
    }
}

// ---- conversation

@Composable
private fun ChatList(vm: AppVm) {
    val state = rememberLazyListState()
    // Follow the reply only while the reader is at the bottom.
    val atEnd by remember { derivedStateOf { !state.canScrollForward } }
    var follow by remember(vm.chatId) { mutableStateOf(true) }
    LaunchedEffect(state.isScrollInProgress) { if (!state.isScrollInProgress) follow = atEnd else if (state.lastScrolledBackward) follow = false }
    // Tool results are shown inside the card of the call they answer.
    val shown by remember { derivedStateOf { vm.messages.filter { it.role != "tool" } } }
    val count = shown.size + 1
    LaunchedEffect(vm.messages.size, vm.chatId) { if (follow || vm.messages.lastOrNull()?.role == "user") { follow = true; state.scrollToItem(count - 1, Int.MAX_VALUE / 2) } }
    LaunchedEffect(vm.streamText.length, vm.streamReasoning.length) { if (follow) state.scrollToItem(count - 1, Int.MAX_VALUE / 2) }
    val results = remember(vm.messages.size) { vm.messages.filter { it.role == "tool" }.associateBy { it.toolCallId } }
    val lastUser = shown.indexOfLast { it.role == "user" }
    LazyColumn(Modifier.fillMaxSize(), state, contentPadding = PaddingValues(18.dp, 10.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        itemsIndexed(shown, contentType = { _, m -> m.role }) { i, m ->
            when (m.role) {
                "user" -> UserMsg(vm, m)
                "assistant" -> AssistantMsg(vm, m, results, last = i == shown.lastIndex && i > lastUser)
            }
        }
        item(key = "stream") {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            vm.stoodIn?.let { Text("\u200Fنموذجك غير متاح الآن، ${if (vm.running) "يكمل" else "كمّل"} بدلاً منه: \u2068${it.substringAfterLast('/')}\u2069", color = Dim, fontSize = 13.sp, lineHeight = 21.sp) }
            if (vm.running && vm.pending == null) Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if (vm.streamReasoning.isNotEmpty() && vm.streamText.isEmpty()) Text(vm.streamReasoning.takeLast(280), color = Faint, fontSize = 13.sp, lineHeight = 21.sp, maxLines = 4)
                if (vm.streamText.isNotEmpty()) Markdown(vm.streamText)
                else Row(Modifier.semantics { contentDescription = "${vm.agent.name} يفكر" }, Arrangement.spacedBy(12.dp), Alignment.CenterVertically) { Logo(52.dp, breathing = true); Text("\u200F${vm.agent.name} يفكر…", color = Dim) }
            }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun UserMsg(vm: AppVm, m: Msg) {
    val ctx = LocalContext.current
    var menu by remember { mutableStateOf(false) }
    var edit by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.Start) {
        if (m.attachments.isNotEmpty()) Row(Modifier.horizontalScroll(rememberScrollState()).padding(bottom = 6.dp), Arrangement.spacedBy(8.dp)) { m.attachments.forEach { AttachmentChip(it, null) } }
        if (m.content.isNotEmpty()) Box {
            Text(m.content, Modifier.padding(end = 40.dp).clip(RoundedCornerShape(22.dp)).background(CardHigh).combinedClickable(onLongClickLabel = "خيارات الرسالة", onLongClick = { menu = true }) {}.padding(16.dp, 11.dp), fontSize = 16.sp, lineHeight = 26.sp)
            DropdownMenu(menu, { menu = false }, shape = RoundedCornerShape(18.dp), containerColor = Card) {
                MenuRow("نسخ", Icons.Rounded.ContentCopy) { menu = false; ctx.copy(m.content); vm.toast = "نُسخت الرسالة" }
                if (!vm.running) MenuRow("تعديل وإعادة الإرسال", Icons.Outlined.Edit) { menu = false; edit = true }
            }
        }
    }
    if (edit) {
        var t by remember { mutableStateOf(m.content) }
        Dialog("تعديل الرسالة", { edit = false }, "إرسال", onConfirm = { if (t.isNotBlank()) { edit = false; vm.again(m, t) } }) {
            Field(t, { t = it }, "رسالتك", Modifier.heightIn(max = 260.dp), single = false, minHeight = 110.dp)
            Text("الردود التي بعدها يحل محلها رد جديد.", Modifier.padding(top = 10.dp), color = Dim, fontSize = 13.sp)
        }
    }
}

@Composable
private fun AssistantMsg(vm: AppVm, m: Msg, results: Map<String?, Msg>, last: Boolean) {
    val ctx = LocalContext.current
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        if (m.reasoning.isNotBlank()) Expandable("التفكير", null, Icons.Outlined.Psychology, m.reasoning)
        if (m.content.isNotBlank()) SelectionContainer { Markdown(m.content) }
        m.toolCalls.objects().forEach { c -> ToolCard(vm, c, results[c.getString("id")]) }
        if (m.error != null) Row(Modifier.fillMaxWidth().background(Card, RoundedCornerShape(16.dp)).padding(14.dp), Arrangement.spacedBy(10.dp)) {
            Icon(Icons.Outlined.Info, null, Modifier.size(20.dp), tint = Dim); Text(m.error, color = Dim, fontSize = 14.sp, lineHeight = 22.sp)
        }
        if (m.toolCalls == null && !(vm.running && last)) Row(Modifier.offset(x = (-12).dp)) {
            if (m.content.isNotBlank()) {
                RoundBtn(Icons.Rounded.ContentCopy, "نسخ الرد", iconSize = 18.dp, tint = Dim) { ctx.copy(m.content); vm.toast = "نُسخ الرد" }
                RoundBtn(Icons.Rounded.Share, "مشاركة", iconSize = 18.dp, tint = Dim) { ctx.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, m.content), null)) }
            }
            if (last && !vm.running) RoundBtn(Icons.Rounded.Refresh, "إعادة المحاولة", iconSize = 20.dp, tint = Dim) { vm.retry() }
        }
    }
}

@Composable
private fun ToolCard(vm: AppVm, call: JSONObject, result: Msg?) {
    val f = call.getJSONObject("function")
    val name = f.getString("name")
    val args = remember(call) { runCatching { JSONObject(f.getString("arguments").ifBlank { "{}" }) }.getOrDefault(JSONObject()) }
    val failed = result?.content?.let { it.startsWith("Error:") || it.startsWith("The user declined") } == true
    val icon = when {
        failed -> Icons.Outlined.ErrorOutline
        name == "ask_agent" -> Icons.Outlined.Groups
        name == "web_fetch" -> Icons.Outlined.Public
        name == "save_memory" -> Icons.Outlined.Psychology
        name == "make_video" -> Icons.Outlined.Movie
        name == SKILL_TOOL -> Icons.Outlined.School
        name == "review_file" -> Icons.Outlined.Visibility
        name in CLOUD_TOOLS -> Icons.Outlined.Cloud
        name !in TOOL -> Icons.Outlined.Extension
        TOOL[name]?.risk == Risk.READ -> Icons.Outlined.Search
        else -> Icons.Outlined.Edit
    }
    Expandable(TOOL[name]?.label ?: vm.appTool(name) ?: name, describe(name, args, vm.agents) + if (result == null && vm.running) " …" else "", icon, result?.content ?: "لم تُنفذ بعد", if (failed) Red else Ink)
    // A file edited several times gets one card, under its latest change.
    if (!failed && result != null && (name in CLOUD_TOOLS || name == "ask_agent")) cloudLinks(result.content).filter { u -> vm.messages.none { it.id > result.id && it.role == "tool" && u.substringBeforeLast('/') in it.content } }.forEach { u -> CloudCard(u, REVIEW_OK in result.content) { vm.preview = u } }
}

/** A finished file. It opens inside the app; downloading goes through the browser, so the app needs no storage permission. */
@Composable
private fun CloudCard(url: String, checked: Boolean, onOpen: () -> Unit) {
    val ctx = LocalContext.current
    val name = remember(url) { android.net.Uri.decode(url.substringAfterLast('/')) }
    val film = name.endsWith(".mp4")
    fun view(u: String) { runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse(u))) } }
    Column(Modifier.fillMaxWidth().border(1.dp, Line, RoundedCornerShape(20.dp)).background(Card, RoundedCornerShape(20.dp)).padding(14.dp), Arrangement.spacedBy(12.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(44.dp).background(CardHigh, RoundedCornerShape(14.dp)), Alignment.Center) { Icon(if (film) Icons.Outlined.Movie else Icons.Outlined.Public, null, Modifier.size(22.dp), tint = Ice) }
            Column(Modifier.weight(1f)) {
                Text(name, fontSize = 15.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(if (checked) "راجعته ASTRY بعينها ✓ يبقى 30 يوماً" else "يبقى الرابط 30 يوماً من آخر تعديل", color = Dim, fontSize = 12.5.sp)
            }
        }
        Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
            PillBtn(if (film) "شغّل" else "افتح", Modifier.weight(1f), onClick = onOpen)
            PillBtn("تنزيل", Modifier.weight(1f), solid = false) { view("$url?download=1") }
            RoundBtn(Icons.Rounded.Share, "مشاركة الرابط", iconSize = 20.dp) { ctx.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, url), null)) }
        }
    }
}

@Composable
private fun Expandable(title: String, sub: String?, icon: ImageVector, body: String, tint: Color = Ink) {
    var open by rememberSaveable { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(Card).animateContentSize(tween(180))) {
        Row(Modifier.fillMaxWidth().clickable(onClickLabel = if (open) "طي" else "عرض التفاصيل", role = Role.Button) { open = !open }.heightIn(min = 48.dp).padding(14.dp, 8.dp), Arrangement.spacedBy(10.dp), Alignment.CenterVertically) {
            Icon(icon, null, Modifier.size(19.dp), tint = tint)
            Text(title, fontSize = 14.sp, maxLines = 1)
            Text(sub.orEmpty(), Modifier.weight(1f), color = Dim, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, style = LocalTextStyle.current.copy(textDirection = TextDirection.Content))
            Icon(if (open) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore, null, Modifier.size(20.dp), tint = Dim)
        }
        if (open) Text(body.take(6000), Modifier.padding(14.dp, 4.dp, 14.dp, 14.dp), color = Dim, fontSize = 12.5.sp, lineHeight = 20.sp, fontFamily = if (sub == null) null else FontFamily.Monospace)
    }
}

@Composable
private fun ApprovalDialog(vm: AppVm) {
    val p = vm.pending ?: return
    val (agent, tool, args) = p.approval
    androidx.compose.ui.window.Dialog({ vm.answer(false) }) {
        Column(Modifier.clip(RoundedCornerShape(26.dp)).background(Card).border(1.dp, Line, RoundedCornerShape(26.dp)).padding(20.dp), Arrangement.spacedBy(14.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                Avatar(agent, 40.dp)
                Column { Text("${agent.name} يطلب موافقتك", fontWeight = FontWeight.SemiBold); Text(tool.label, color = if (tool.risk == Risk.DELETE) Red else Dim, fontSize = 14.sp) }
            }
            val detail = when (tool.name) {
                "write_file" -> args.str("content")
                "edit_file" -> "−\n${args.str("old_text")}\n\n+\n${args.str("new_text")}"
                else -> null
            }
            Column(Modifier.fillMaxWidth().heightIn(max = 280.dp).background(Color.Black, RoundedCornerShape(16.dp)).verticalScroll(rememberScrollState()).padding(14.dp), Arrangement.spacedBy(8.dp)) {
                Text(describe(tool.name, args, vm.agents), fontSize = 14.sp)
                if (detail != null) Text(detail.take(4000), color = Dim, fontSize = 12.5.sp, lineHeight = 19.sp, fontFamily = FontFamily.Monospace)
            }
            if (tool.risk == Risk.DELETE) Text("الحذف نهائي ولا يمكن التراجع عنه.", color = Red, fontSize = 14.sp)
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                PillBtn(if (tool.risk == Risk.DELETE) "احذف" else "وافق", Modifier.weight(1f), color = if (tool.risk == Risk.DELETE) Red else Pearl) { vm.answer(true) }
                PillBtn("ارفض", Modifier.weight(1f), solid = false) { vm.answer(false) }
            }
            if (tool.risk != Risk.DELETE) PillBtn("وافق على كل التعديلات في هذا الرد", Modifier.fillMaxWidth(), solid = false) { vm.answer(true, all = true) }
        }
    }
}

// ---- drawer

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun Drawer(vm: AppVm) {
    BackHandler { if (vm.query.isNotEmpty()) vm.search("") else vm.drawer = false }
    var searching by remember { mutableStateOf(false) }
    var menu by remember { mutableStateOf<Long?>(null) }
    var rename by remember { mutableStateOf<Chat?>(null) }
    var delete by remember { mutableStateOf<Chat?>(null) }
    var move by remember { mutableStateOf<Chat?>(null) }
    var project by remember { mutableStateOf<Project?>(null) }
    val shown = remember(vm.chats, vm.projectFilter) { vm.chats.filter { vm.projectFilter == null || it.projectId == vm.projectFilter } }
    val groups = remember(shown) {
        val z = ZoneId.systemDefault(); val now = LocalDate.now()
        shown.groupBy { if (it.pinned) return@groupBy "مثبّتة"; val d = Instant.ofEpochMilli(it.updated).atZone(z).toLocalDate(); if (d >= now) "اليوم" else if (d == now.minusDays(1)) "أمس" else if (d > now.minusDays(7)) "آخر 7 أيام" else "أقدم" }
    }
    Column(Modifier.fillMaxSize().background(Color.Black).clickable(remember { androidx.compose.foundation.interaction.MutableInteractionSource() }, null) {}.systemBarsPadding().imePadding().padding(horizontal = 12.dp)) {
        LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(top = 8.dp, bottom = 16.dp)) {
            item {
                Row(Modifier.fillMaxWidth(), Arrangement.End) { RoundBtn(Icons.Rounded.Close, "إغلاق القائمة") { vm.drawer = false } }
                if (searching) Field(vm.query, vm::search, "ابحث في محادثاتك", Modifier.padding(bottom = 8.dp), leading = Icons.Rounded.Search)
                else {
                    BigRow("الرئيسية", { Icon(Icons.Outlined.Home, null, Modifier.size(28.dp)) }) { vm.agentTab = false; if (vm.chatId != null || vm.running) vm.newChat(); vm.screen = Screen.HOME; vm.drawer = false }
                    BigRow("مورفي", { Avatar(vm.agents.first { it.id == "morphy" }, 36.dp) }) { vm.newChat("morphy"); vm.agentTab = true }
                    BigRow("ملفاتي", { Icon(Icons.Outlined.Folder, null, Modifier.size(28.dp)) }) { vm.screen = Screen.FILES; vm.drawer = false }
                }
            }
            item(key = "projects") {
                Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(top = 10.dp), Arrangement.spacedBy(8.dp)) {
                    ProjectChip("كل المحادثات", vm.projectFilter == null) { vm.projectFilter = null }
                    vm.projects.forEach { p -> ProjectChip(p.name, vm.projectFilter == p.id, Icons.Outlined.Folder) { if (vm.projectFilter == p.id) project = p else vm.projectFilter = p.id } }
                    ProjectChip("مشروع جديد", false, Icons.Rounded.Add) { project = Project(0, "", "") }
                }
            }
            if (shown.isEmpty()) item { Text(if (vm.projectFilter != null && vm.query.isEmpty()) "لا توجد محادثات في هذا المشروع. اضغط اسمه مرة ثانية لتعديل تعليماته." else if (vm.query.isEmpty()) "محادثاتك ستظهر هنا." else "لا توجد نتائج لـ «${vm.query}»", Modifier.padding(12.dp, 24.dp), color = Dim) }
            groups.forEach { (label, list) ->
                item(key = label) { Text(label, Modifier.padding(12.dp, 18.dp, 12.dp, 6.dp), color = Faint, fontSize = 13.sp) }
                items(list, key = { it.id }) { c ->
                    Box(Modifier.animateItem()) {
                        Row(
                            Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(if (c.id == vm.chatId) CardHigh else Color.Transparent)
                                .combinedClickable(onLongClickLabel = "خيارات المحادثة", onLongClick = { menu = c.id }) { vm.openChat(c) }.heightIn(min = 52.dp).padding(start = 12.dp),
                            Arrangement.spacedBy(12.dp), Alignment.CenterVertically,
                        ) {
                            val ag = vm.agents.firstOrNull { it.id == c.agentId }
                            if (ag != null) Avatar(ag, 26.dp) else Icon(Icons.AutoMirrored.Outlined.Chat, null, Modifier.size(22.dp), tint = Dim)
                            Text(c.title, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis, fontSize = 16.sp, textAlign = androidx.compose.ui.text.style.TextAlign.Right)
                            RoundBtn(Icons.Rounded.MoreVert, "خيارات ${c.title}", tint = Faint, iconSize = 18.dp) { menu = c.id }
                        }
                        DropdownMenu(menu == c.id, { menu = null }, shape = RoundedCornerShape(18.dp), containerColor = Card) {
                            MenuRow(if (c.pinned) "إلغاء التثبيت" else "تثبيت", Icons.Outlined.PushPin) { menu = null; vm.pin(c) }
                            if (vm.projects.isNotEmpty()) MenuRow("نقل إلى مشروع", Icons.Outlined.Folder) { menu = null; move = c }
                            MenuRow("تصدير", Icons.Outlined.FileDownload) { menu = null; vm.exporting = c }
                            MenuRow("إعادة التسمية", Icons.Outlined.DriveFileRenameOutline) { menu = null; rename = c }
                            MenuRow("حذف", Icons.Outlined.Delete, Red) { menu = null; delete = c }
                        }
                    }
                }
            }
        }
        Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), Arrangement.SpaceBetween, Alignment.CenterVertically) {
            PillBtn("محادثة جديدة", icon = Icons.Rounded.EditNote) { vm.newChat() }
            Row(Modifier.glass().padding(horizontal = 6.dp)) {
                RoundBtn(Icons.Rounded.Search, "بحث في المحادثات", tint = if (searching) Ice else Ink) { searching = !searching; if (!searching) vm.search("") }
                RoundBtn(Icons.Outlined.Groups, "الوكلاء") { vm.screen = Screen.AGENTS; vm.drawer = false }
                RoundBtn(Icons.Outlined.Settings, "الإعدادات") { vm.screen = Screen.SETTINGS; vm.drawer = false }
            }
        }
    }
    rename?.let { RenameChat(vm, it) { rename = null } }
    delete?.let { DeleteChat(vm, it) { delete = null } }
    project?.let { ProjectDialog(vm, it) { project = null } }
    move?.let { c ->
        var to by remember(c.id) { mutableStateOf(c.projectId) }
        Dialog("نقل إلى مشروع", { move = null }, "نقل", onConfirm = { vm.moveChat(c, to); move = null }) {
            Column(Modifier.heightIn(max = 320.dp).verticalScroll(rememberScrollState())) {
                (listOf(null to "بدون مشروع") + vm.projects.map { it.id to it.name }).forEach { (id, n) -> RowItem(n, trailing = { if (to == id) Icon(Icons.Rounded.Check, "مختار", tint = Ice) }) { to = id } }
            }
        }
    }
}

@Composable
private fun ProjectChip(text: String, on: Boolean, icon: ImageVector? = null, onClick: () -> Unit) = Row(
    Modifier.heightIn(min = 48.dp).padding(vertical = 4.dp).clip(CircleShape).background(if (on) Pearl else Card).clickable(role = Role.Tab, onClick = onClick).semantics { selected = on }.padding(horizontal = 14.dp),
    Arrangement.spacedBy(7.dp), Alignment.CenterVertically,
) { val c = if (on) Color.Black else Ink; if (icon != null) Icon(icon, null, Modifier.size(17.dp), tint = c); Text(text, Modifier.widthIn(max = 180.dp), color = c, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis) }

@Composable
private fun ProjectDialog(vm: AppVm, p: Project, close: () -> Unit) {
    var name by remember { mutableStateOf(p.name) }
    var rules by remember { mutableStateOf(p.instructions) }
    var delete by remember { mutableStateOf(false) }
    if (delete) return Dialog("حذف المشروع؟", { delete = false }, "حذف", danger = true, onConfirm = { vm.deleteProject(p); close() }) { Text("يُحذف «${p.name}» وتعليماته. محادثاته تبقى.", color = Dim) }
    Dialog(if (p.id == 0L) "مشروع جديد" else "المشروع", close, "حفظ", onConfirm = { if (name.isNotBlank()) { vm.saveProject(p.copy(name = name.trim(), instructions = rules.trim())); close() } }) {
        Field(name, { name = it }, "اسم المشروع")
        Spacer(Modifier.height(8.dp))
        Field(rules, { rules = it }, "تعليمات تخص هذا المشروع، مثل: قناة ألعاب، والأسلوب سريع ومضحك", Modifier.heightIn(max = 240.dp), single = false, minHeight = 110.dp)
        if (p.id != 0L) PillBtn("حذف المشروع", Modifier.fillMaxWidth().padding(top = 10.dp), Icons.Outlined.Delete, solid = false) { delete = true }
    }
}

@Composable
private fun BigRow(text: String, icon: @Composable () -> Unit, onClick: () -> Unit) = Row(
    Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).clickable(role = Role.Button, onClick = onClick).padding(12.dp, 14.dp),
    Arrangement.spacedBy(20.dp), Alignment.CenterVertically,
) { Box(Modifier.size(40.dp), Alignment.Center) { icon() }; Text(text, fontSize = 22.sp, lineHeight = 32.sp) }
