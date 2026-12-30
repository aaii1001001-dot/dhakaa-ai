package com.astry.code.ui

import android.content.ActivityNotFoundException
import android.content.Intent
import android.text.format.Formatter
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.DriveFileMove
import androidx.compose.material.icons.automirrored.outlined.InsertDriveFile
import androidx.compose.material.icons.automirrored.outlined.NoteAdd
import androidx.compose.material.icons.automirrored.outlined.OpenInNew
import androidx.compose.material.icons.outlined.*
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.astry.code.AppVm
import com.astry.code.Screen
import com.astry.code.files.Hit
import com.astry.code.files.Node
import com.astry.code.files.SafFs
import kotlinx.coroutines.Job

private class Clip(val node: Node, val move: Boolean)

@Composable
fun FilesScreen(vm: AppVm) {
    val ctx = LocalContext.current
    var dir by remember { mutableStateOf<Node?>(null) }
    var items by remember { mutableStateOf<List<Node>?>(null) }
    var clip by remember { mutableStateOf<Clip?>(null) }
    var busy by remember { mutableStateOf(false) }
    var menu by remember { mutableStateOf<Node?>(null) }
    var naming by remember { mutableStateOf<Naming?>(null) }
    var delete by remember { mutableStateOf<Node?>(null) }
    var search by remember { mutableStateOf(false) }
    var q by remember { mutableStateOf("") }
    var hits by remember { mutableStateOf<Pair<List<Node>, List<Hit>>?>(null) }
    var job by remember { mutableStateOf<Job?>(null) }
    var edit by remember { mutableStateOf<Pair<Node, String>?>(null) }

    fun load(d: Node?) { dir = d; hits = null; search = false; q = ""; items = null; vm.file({ if (d == null) roots() else list(d) }) { if (dir?.path == d?.path) items = it }.invokeOnCompletion { if (items == null) items = emptyList() } }
    fun up() { val p = dir?.parent.orEmpty(); if (p.isEmpty()) load(null) else vm.file({ find(p) }) { load(it) } }
    fun work(f: suspend SafFs.() -> Unit) { busy = true; vm.file(f) {}.invokeOnCompletion { busy = false; load(dir) } }
    fun open(n: Node) {
        if (n.isDir) load(n)
        else vm.file({ runCatching { text(n) } }) { r ->
            r.onSuccess { edit = n to it }.onFailure {
                try {
                    ctx.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(n.uri, n.mime).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
                } catch (_: ActivityNotFoundException) { vm.toast = it.message }
            }
        }
    }
    LaunchedEffect(Unit) { load(null) }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { u -> if (u != null) vm.file({ addRoot(u) }) { load(null) } }

    edit?.let { (n, t) -> Editor(vm, n, t) { edit = null; load(dir) }; return }

    BackHandler(!vm.drawer) { if (hits != null || search) { job?.cancel(); hits = null; search = false; q = "" } else if (dir != null) up() else vm.screen = Screen.HOME }
    Column(Modifier.fillMaxSize().systemBarsPadding().imePadding().padding(horizontal = 14.dp)) {
        TopBar(dir?.name ?: "ملفاتي", { if (dir != null) up() else vm.screen = Screen.HOME }) {
            if (dir != null) RoundBtn(Icons.Rounded.Search, "بحث داخل المجلد") { search = !search; hits = null; q = "" }
        }
        val d = dir
        if (search && d != null) {
            Field(q, { q = it }, "ابحث بالاسم أو داخل الملفات", leading = Icons.Rounded.Search)
            PillBtn(if (busy) "إيقاف البحث" else "بحث", Modifier.fillMaxWidth().padding(vertical = 10.dp), enabled = q.isNotBlank()) {
                if (busy) job?.cancel()
                else {
                    busy = true; val s = q.trim()
                    job = vm.file({ findNames(d, "*$s*", 50) to grep(d, Regex(Regex.escape(s), RegexOption.IGNORE_CASE), max = 100) }) { hits = it }.apply { invokeOnCompletion { busy = false } }
                }
            }
        } else if (d == null) {
            Text("يصل ASTRYcode فقط إلى المجلدات التي تختارها هنا.", Modifier.padding(8.dp, 4.dp, 8.dp, 12.dp), color = Dim, fontSize = 14.sp)
            PillBtn("إضافة مجلد", Modifier.fillMaxWidth(), Icons.Outlined.CreateNewFolder) {
                try { pick.launch(null) } catch (_: ActivityNotFoundException) { vm.toast = "لا يوجد مدير ملفات في هذا الهاتف." }
            }
        } else Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(vertical = 4.dp), Arrangement.spacedBy(8.dp)) {
            PillBtn("حلّل المشروع", icon = Icons.Outlined.AutoAwesome) {
                vm.choosePhoneFiles(true); vm.newChat("explore"); vm.send("حلّل المشروع في ${d.path}: ما الذي يفعله، وبأي لغات وأدوات، وكيف ترتبط أجزاؤه، وما أهم الملفات والملاحظات؟")
            }
            PillBtn("ملف", icon = Icons.AutoMirrored.Outlined.NoteAdd, solid = false) { naming = Naming("ملف جديد", "notes.txt", "") { create(d, it) } }
            PillBtn("مجلد", icon = Icons.Outlined.CreateNewFolder, solid = false) { naming = Naming("مجلد جديد", "الاسم", "") { create(d, it, android.provider.DocumentsContract.Document.MIME_TYPE_DIR) } }
        }
        clip?.let { c ->
            Row(Modifier.fillMaxWidth().padding(top = 10.dp).background(Card, RoundedCornerShape(20.dp)).padding(start = 16.dp, top = 6.dp, bottom = 6.dp, end = 6.dp), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
                Text((if (c.move) "نقل " else "نسخ ") + c.node.name, Modifier.weight(1f), maxLines = 1, fontSize = 14.sp)
                PillBtn("ضعه هنا", enabled = d != null && !busy) { clip = null; work { if (c.move) move(c.node, d!!) else copy(c.node, d!!) } }
                RoundBtn(Icons.Rounded.Close, "إلغاء") { clip = null }
            }
        }
        if (busy) Row(Modifier.padding(8.dp, 12.dp), Arrangement.spacedBy(10.dp), Alignment.CenterVertically) { Logo(36.dp, breathing = true); Text("جارٍ العمل…", color = Dim) }
        val h = hits
        LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            if (h != null) {
                if (h.first.isEmpty() && h.second.isEmpty()) item { Text("لا توجد نتائج.", Modifier.fillMaxWidth().padding(32.dp), color = Dim, textAlign = TextAlign.Center) }
                items(h.first) { n -> FileRow(n, n.parent, { open(n) }, null) }
                items(h.second) { x -> RowItem("${x.path.substringAfterLast('/')}:${x.line}", x.text, Icons.Outlined.Search) { vm.file({ get(x.path) }) { open(it) } } }
            } else {
                val l = items
                if (l != null && l.isEmpty()) item { Text(if (d == null) "أضف مجلداً لتتصفحه وتعدّل ملفاته، أو لتطلب من وكيلك العمل عليه." else "المجلد فارغ.", Modifier.fillMaxWidth().padding(32.dp), color = Dim, textAlign = TextAlign.Center) }
                items(l.orEmpty(), key = { it.path }) { n ->
                    Box {
                        FileRow(n, if (n.isDir) null else Formatter.formatShortFileSize(ctx, n.size), { open(n) }) { menu = n }
                        DropdownMenu(menu?.path == n.path, { menu = null }, shape = RoundedCornerShape(18.dp), containerColor = Card) {
                            MenuRow("اسأل الوكيل عنه", Icons.Outlined.AutoAwesome) { menu = null; vm.newChat(); vm.input = "بخصوص ${n.path}: " }
                            if (d == null) MenuRow("إزالة من التطبيق", Icons.Outlined.LinkOff) { menu = null; work { removeRoot(n) } }
                            else {
                                if (!n.isDir) MenuRow("فتح بتطبيق آخر", Icons.AutoMirrored.Outlined.OpenInNew) {
                                    menu = null
                                    try { ctx.startActivity(Intent.createChooser(Intent(Intent.ACTION_VIEW).setDataAndType(n.uri, n.mime).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), null)) } catch (_: ActivityNotFoundException) { vm.toast = "لا يوجد تطبيق يفتح هذا الملف." }
                                }
                                MenuRow("نسخ", Icons.Outlined.ContentCopy) { menu = null; clip = Clip(n, false) }
                                MenuRow("نقل", Icons.AutoMirrored.Outlined.DriveFileMove) { menu = null; clip = Clip(n, true) }
                                MenuRow("إعادة التسمية", Icons.Outlined.DriveFileRenameOutline) { menu = null; naming = Naming("إعادة التسمية", "الاسم", n.name) { rename(n, it) } }
                                MenuRow("حذف", Icons.Outlined.Delete, Red) { menu = null; delete = n }
                            }
                        }
                    }
                }
            }
        }
    }
    naming?.let { x ->
        var t by remember(x) { mutableStateOf(x.start) }
        Dialog(x.title, { naming = null }, "حفظ", onConfirm = { if (t.isNotBlank()) { naming = null; work { x.action(this, t.trim()) } } }) { Field(t, { t = it }, x.hint) }
    }
    delete?.let { n ->
        Dialog(if (n.isDir) "حذف المجلد؟" else "حذف الملف؟", { delete = null }, "حذف", danger = true, onConfirm = { delete = null; work { delete(n) } }) {
            Text(if (n.isDir) "سيُحذف «${n.name}» وكل ما بداخله نهائياً." else "سيُحذف «${n.name}» نهائياً.", color = Dim)
        }
    }
}

private class Naming(val title: String, val hint: String, val start: String, val action: suspend SafFs.(String) -> Any)

@Composable
private fun FileRow(n: Node, sub: String?, onClick: () -> Unit, onMenu: (() -> Unit)?) = RowItem(
    n.name, sub, if (n.isDir) Icons.Outlined.Folder else if (n.mime.startsWith("image/")) Icons.Outlined.Image else Icons.AutoMirrored.Outlined.InsertDriveFile,
    trailing = onMenu?.let { { RoundBtn(Icons.Rounded.MoreVert, "خيارات ${n.name}", tint = Dim, onClick = it) } }, onClick = onClick,
)

@Composable
private fun Editor(vm: AppVm, n: Node, start: String, onClose: () -> Unit) {
    var saved by remember { mutableStateOf(start) }
    var t by remember { mutableStateOf(start) }
    var leave by remember { mutableStateOf(false) }
    val back = { if (t != saved) leave = true else onClose() }
    BackHandler(onBack = back)
    Column(Modifier.fillMaxSize().systemBarsPadding().imePadding()) {
        TopBar(n.name, back) {
            RoundBtn(Icons.Outlined.AutoAwesome, "اسأل الوكيل") { if (t != saved) leave = true else { vm.newChat(); vm.input = "بخصوص ${n.path}: " } }
            RoundBtn(Icons.Rounded.Check, "حفظ", tint = if (t != saved) Ice else Faint, enabled = t != saved) { val now = t; vm.file({ write(n, now) }) { saved = now; vm.toast = "حُفظ الملف" } }
        }
        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
            BasicTextField(
                t, { t = it }, Modifier.weight(1f).fillMaxWidth().background(Color(0xFF0B0B0D)).verticalScroll(rememberScrollState()).padding(16.dp).semantics { contentDescription = "محتوى الملف" },
                textStyle = TextStyle(Ink, 14.sp, fontFamily = FontFamily.Monospace, lineHeight = 22.sp, textDirection = TextDirection.Content), cursorBrush = SolidColor(Ink),
            )
        }
    }
    if (leave) Dialog("لم تحفظ التعديلات", { leave = false }, "تجاهلها", danger = true, onConfirm = onClose) { Text("إذا خرجت الآن ستفقد تعديلاتك على «${n.name}».", color = Dim) }
}
