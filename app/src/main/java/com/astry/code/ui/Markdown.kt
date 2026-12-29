package com.astry.code.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.withLink
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

sealed interface Block {
    data class Para(val text: String) : Block
    data class Head(val level: Int, val text: String) : Block
    data class Item(val depth: Int, val mark: String, val text: String) : Block
    data class Quote(val text: String) : Block
    data class Code(val lang: String, val code: String) : Block
    data class Table(val rows: List<List<String>>) : Block
    data object Rule : Block
}

private val HEAD = Regex("^(#{1,6})\\s+(.*?)\\s*#*$")
private val ITEM = Regex("^(\\s*)([-*+]|\\d{1,4}[.)])\\s+(.*)$")
private val FENCE = Regex("^\\s*(`{3,}|~{3,})\\s*([^`]*)$")
private val RULE = Regex("^\\s*([-*_])(\\s*\\1){2,}\\s*$")
private val TABLE_SEP = Regex("^\\s*\\|?\\s*:?-+:?\\s*(\\|\\s*:?-+:?\\s*)*\\|?\\s*$")

/** An unfinished code fence stays a code block, so a streamed reply doesn't flicker between layouts. */
fun parseMarkdown(src: String): List<Block> {
    val out = ArrayList<Block>()
    val para = StringBuilder()
    fun flush() { if (para.isNotEmpty()) { out += Block.Para(para.toString()); para.clear() } }
    val l = src.replace("\r\n", "\n").split('\n')
    var i = 0
    while (i < l.size) {
        val s = l[i]
        val fence = FENCE.matchEntire(s)
        when {
            fence != null -> {
                flush()
                val mark = fence.groupValues[1]
                val code = ArrayList<String>()
                i++
                while (i < l.size && !(l[i].trim().startsWith(mark) && l[i].trim().all { it == mark[0] })) code += l[i++]
                out += Block.Code(fence.groupValues[2].trim().substringBefore(' '), code.joinToString("\n"))
            }
            s.isBlank() -> flush()
            HEAD.matches(s) -> { flush(); HEAD.matchEntire(s)!!.let { out += Block.Head(it.groupValues[1].length, it.groupValues[2]) } }
            RULE.matches(s) -> { flush(); out += Block.Rule }
            ITEM.matches(s) -> {
                flush()
                val m = ITEM.matchEntire(s)!!
                val text = m.groupValues[3].replace(Regex("^\\[ ]\\s"), "☐ ").replace(Regex("^\\[[xX]]\\s"), "☑ ")
                out += Block.Item((m.groupValues[1].length / 2).coerceAtMost(5), if (m.groupValues[2][0].isDigit()) m.groupValues[2] else "•", text)
            }
            s.trimStart().startsWith(">") -> {
                flush()
                val q = ArrayList<String>()
                while (i < l.size && l[i].trimStart().startsWith(">")) q += l[i++].trimStart().removePrefix(">").trim()
                i--
                out += Block.Quote(q.joinToString("\n"))
            }
            '|' in s && i + 1 < l.size && '-' in l[i + 1] && TABLE_SEP.matches(l[i + 1]) -> {
                flush()
                val rows = arrayListOf(cells(s))
                i += 2
                while (i < l.size && '|' in l[i]) rows += cells(l[i++])
                i--
                val w = rows[0].size
                out += Block.Table(rows.map { r -> List(w) { r.getOrElse(it) { "" } } })
            }
            // An indented line right after a list item continues that item.
            para.isEmpty() && s.startsWith("  ") && out.lastOrNull() is Block.Item && i > 0 && l[i - 1].isNotBlank() -> (out.removeAt(out.size - 1) as Block.Item).let { out += it.copy(text = it.text + "\n" + s.trim()) }
            else -> { if (para.isNotEmpty()) para.append('\n'); para.append(s) }
        }
        i++
    }
    flush()
    return out
}

private fun cells(s: String) = s.trim().removePrefix("|").removeSuffix("|").split(Regex("(?<!\\\\)\\|")).map { it.trim().replace("\\|", "|") }

private val INLINE = Regex("`([^`\\n]+)`|\\*\\*(.+?)\\*\\*|__(.+?)__|~~(.+?)~~|(?<![\\w*])\\*([^*\\s](?:[^*\\n]*[^*\\s])?)\\*|(?<!\\w)_([^_\\s](?:[^_\\n]*[^_\\s])?)_(?!\\w)|\\[([^]\\n]+)]\\((https?://[^)\\s]+)[^)]*\\)|(https?://[^\\s<>()\\[\\]،؛]*[^\\s<>()\\[\\]،؛.,;:!?'\"*])")
private val LINK = TextLinkStyles(SpanStyle(color = Ice, textDecoration = TextDecoration.Underline))

fun inline(s: String): AnnotatedString = buildAnnotatedString { inline(this, s) }

private fun inline(b: AnnotatedString.Builder, s: String) {
    var p = 0
    for (m in INLINE.findAll(s)) {
        b.append(s.substring(p, m.range.first))
        val g = m.groupValues
        when {
            g[1].isNotEmpty() -> b.withStyle(SpanStyle(fontFamily = FontFamily.Monospace, fontSize = 13.5.sp, background = CardHigh)) { append(g[1]) }
            g[2].isNotEmpty() || g[3].isNotEmpty() -> b.withStyle(SpanStyle(fontWeight = FontWeight.SemiBold)) { inline(this, g[2] + g[3]) }
            g[4].isNotEmpty() -> b.withStyle(SpanStyle(textDecoration = TextDecoration.LineThrough)) { inline(this, g[4]) }
            g[5].isNotEmpty() || g[6].isNotEmpty() -> b.withStyle(SpanStyle(fontStyle = FontStyle.Italic)) { inline(this, g[5] + g[6]) }
            g[7].isNotEmpty() -> b.withLink(LinkAnnotation.Url(g[8], LINK)) { append(g[7]) }
            else -> b.withLink(LinkAnnotation.Url(g[9], LINK)) { append(g[9]) }
        }
        p = m.range.last + 1
    }
    b.append(s.substring(p))
}

private val TOKENS = Regex("(\"\"\"[\\s\\S]*?\"\"\"|\"(?:\\\\.|[^\"\\\\\\n])*\"|'(?:\\\\.|[^'\\\\\\n])*'|`(?:\\\\.|[^`\\\\])*`)|(//[^\\n]*|/\\*[\\s\\S]*?\\*/|(?m:^\\s*#[^\\n]*)|<!--[\\s\\S]*?-->)|\\b(\\d+(?:\\.\\d+)?)\\b|\\b(abstract|as|async|await|break|case|catch|class|const|continue|def|default|do|elif|else|enum|export|extends|false|final|finally|fn|for|from|fun|func|function|if|implements|import|in|interface|is|let|match|mut|new|nil|None|null|object|override|package|private|protected|pub|public|return|self|static|struct|super|suspend|switch|this|throw|throws|true|True|False|try|type|use|val|var|void|when|while|with|yield)\\b")

fun highlight(code: String): AnnotatedString = buildAnnotatedString {
    append(code)
    if (code.length > 20_000) return@buildAnnotatedString
    TOKENS.findAll(code).forEach { m ->
        val c = when {
            m.groups[1] != null -> Color(0xFFB7E3C0)
            m.groups[2] != null -> Color(0xFF8E909C)
            m.groups[3] != null -> Color(0xFFF2CFA0)
            else -> Color(0xFFB9C4FF)
        }
        addStyle(SpanStyle(color = c), m.range.first, m.range.last + 1)
    }
}

/**
 * An Arabic line often opens with an English name or a `symbol`, and the usual first-letter rule would flip it.
 * The share of Arabic letters outside inline code decides instead.
 */
fun direction(s: String): TextDirection {
    val letters = s.replace(Regex("`[^`]*`"), "").filter { it.isLetter() }
    val arabic = letters.count { it in '\u0600'..'\u06FF' }
    return if (arabic > 0 && arabic * 10 >= letters.length * 3) TextDirection.Rtl else TextDirection.Content
}

@Composable
private fun dir(s: String) = LocalTextStyle.current.copy(textDirection = remember(s) { direction(s) })

@Composable
fun Markdown(src: String) {
    val blocks = remember(src) { parseMarkdown(src) }
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) { blocks.forEach { BlockView(it) } }
}

@Composable
private fun BlockView(b: Block) {
    when (b) {
        is Block.Para -> Text(remember(b) { inline(b.text) }, Modifier.fillMaxWidth(), fontSize = 16.sp, lineHeight = 27.sp, style = dir(b.text))
        is Block.Head -> Text(remember(b) { inline(b.text) }, Modifier.fillMaxWidth().padding(top = 6.dp), fontSize = (23 - b.level * 2).coerceAtLeast(16).sp, lineHeight = 30.sp, fontWeight = FontWeight.SemiBold, style = dir(b.text))
        is Block.Item -> Row(Modifier.padding(start = (b.depth * 16).dp), Arrangement.spacedBy(10.dp)) {
            Text(b.mark, color = Dim, fontSize = 16.sp, lineHeight = 27.sp)
            Text(remember(b) { inline(b.text) }, Modifier.weight(1f), fontSize = 16.sp, lineHeight = 27.sp, style = dir(b.text))
        }
        is Block.Quote -> Row(Modifier.height(IntrinsicSize.Min), Arrangement.spacedBy(12.dp)) {
            Box(Modifier.width(3.dp).fillMaxHeight().background(Line, RoundedCornerShape(2.dp)))
            Text(remember(b) { inline(b.text) }, color = Dim, fontSize = 15.sp, lineHeight = 26.sp, style = dir(b.text))
        }
        is Block.Code -> CodeView(b)
        is Block.Table -> Column(Modifier.clip(RoundedCornerShape(14.dp)).background(Card).horizontalScroll(rememberScrollState())) {
            b.rows.forEachIndexed { i, r ->
                Row(Modifier.background(if (i == 0) CardHigh else Color.Transparent)) {
                    r.forEach { Text(remember(it) { inline(it) }, Modifier.width(140.dp).padding(12.dp, 8.dp), fontSize = 14.sp, lineHeight = 21.sp, fontWeight = if (i == 0) FontWeight.SemiBold else FontWeight.Normal) }
                }
            }
        }
        Block.Rule -> Box(Modifier.fillMaxWidth().padding(vertical = 6.dp).height(1.dp).background(Line))
    }
}

@Composable
private fun CodeView(b: Block.Code) {
    val ctx = LocalContext.current
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(Color(0xFF141417))) {
        Row(Modifier.fillMaxWidth().background(Card).padding(start = 16.dp), Arrangement.SpaceBetween, Alignment.CenterVertically) {
            Text(b.lang.ifEmpty { "كود" }, color = Dim, fontSize = 13.sp)
            RoundBtn(Icons.Rounded.ContentCopy, "نسخ الكود", iconSize = 17.dp) { ctx.copy(b.code) }
        }
        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
            Text(remember(b.code) { highlight(b.code) }, Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(16.dp, 12.dp), fontFamily = FontFamily.Monospace, fontSize = 13.sp, lineHeight = 21.sp, softWrap = false, style = androidx.compose.ui.text.TextStyle(textDirection = TextDirection.Ltr, color = Ink))
        }
    }
}

fun Context.copy(s: String) = getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("ASTRYcode", s))
