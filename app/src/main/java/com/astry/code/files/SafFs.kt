package com.astry.code.files

import android.content.ContentResolver
import android.content.Intent
import android.database.Cursor
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction

/** [path] is "/<shared folder name>/sub/file": what the user and the assistant both see. */
data class Node(val path: String, val uri: Uri, val name: String, val mime: String, val size: Long, val modified: Long, val flags: Int) {
    val isDir get() = mime == Document.MIME_TYPE_DIR
    val parent get() = path.substringBeforeLast('/')
}

data class Hit(val path: String, val line: Int, val text: String)

class FsException(message: String) : IOException(message)

/**
 * File access limited to the folders the user picked in the system picker (Storage Access Framework).
 * All methods block on I/O: call from a background dispatcher.
 */
class SafFs(private val cr: ContentResolver, private val load: () -> List<String>, private val save: (List<String>) -> Unit) {

    fun addRoot(tree: Uri) {
        cr.takePersistableUriPermission(tree, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        save((load() + tree.toString()).distinct())
    }

    fun removeRoot(root: Node) {
        val tree = load().first { Uri.parse(it).authority == root.uri.authority && DocumentsContract.getTreeDocumentId(Uri.parse(it)) == DocumentsContract.getTreeDocumentId(root.uri) }
        runCatching { cr.releasePersistableUriPermission(Uri.parse(tree), Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION) }
        save(load() - tree)
    }

    /** Folders whose permission was revoked, or whose storage is gone, are left out. */
    fun roots(): List<Node> {
        val used = HashSet<String>()
        return load().mapNotNull { s ->
            val tree = Uri.parse(s)
            val doc = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
            val n = runCatching { query(doc, tree, "").firstOrNull() }.getOrNull() ?: return@mapNotNull null
            var name = n.name.replace('/', '-').ifEmpty { "folder" }
            var i = 2
            while (!used.add(name)) name = "${n.name} (${i++})"
            n.copy(path = "/$name", name = name)
        }
    }

    fun list(dir: Node): List<Node> {
        if (!dir.isDir) throw FsException("ليس مجلداً: ${dir.path}")
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(dir.uri, DocumentsContract.getDocumentId(dir.uri))
        return query(children, dir.uri, dir.path).sortedWith(compareBy({ !it.isDir }, { it.name.lowercase() }))
    }

    private fun query(uri: Uri, tree: Uri, parent: String): List<Node> {
        val cols = arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE, Document.COLUMN_SIZE, Document.COLUMN_LAST_MODIFIED, Document.COLUMN_FLAGS)
        val c: Cursor = cr.query(uri, cols, null, null, null) ?: throw FsException("تعذّر فتح المجلد")
        return c.use {
            buildList {
                while (c.moveToNext()) {
                    val name = c.getString(1).orEmpty()
                    add(Node("$parent/$name", DocumentsContract.buildDocumentUriUsingTree(tree, c.getString(0)), name, c.getString(2).orEmpty(), c.getLong(3), c.getLong(4), c.getInt(5)))
                }
            }
        }
    }

    fun find(path: String): Node? {
        val parts = parts(path)
        if (parts.isEmpty()) return null
        var n = roots().firstOrNull { it.name == parts[0] } ?: return null
        for (p in parts.drop(1)) {
            if (!n.isDir) return null
            n = list(n).firstOrNull { it.name == p } ?: return null
        }
        return n
    }

    fun get(path: String): Node = find(path) ?: throw FsException("غير موجود: $path")

    private fun parts(path: String): List<String> {
        val l = path.trim().split('/').filter { it.isNotEmpty() && it != "." }
        if (".." in l) throw FsException("المسار لا يقبل '..'")
        return l
    }

    fun bytes(n: Node, max: Int): ByteArray {
        val out = ByteArrayOutputStream()
        (cr.openInputStream(n.uri) ?: throw FsException("تعذّرت قراءة ${n.path}")).use { s ->
            val b = ByteArray(32 * 1024)
            while (true) {
                val r = s.read(b)
                if (r < 0) break
                out.write(b, 0, r)
                if (out.size() > max) throw FsException("الملف كبير: ${n.path} (الحد ${max / 1024} ك.ب)")
            }
        }
        return out.toByteArray()
    }

    /** Strict UTF-8, so a binary file is reported instead of being shown (and later saved) damaged. */
    fun text(n: Node, max: Int = MAX_TEXT): String {
        if (n.isDir) throw FsException("هذا مجلد وليس ملفاً: ${n.path}")
        return decode(bytes(n, max)) ?: throw FsException("ليس ملفاً نصياً: ${n.path}")
    }

    fun write(n: Node, text: String) {
        (cr.openOutputStream(n.uri, "wt") ?: throw FsException("تعذّرت الكتابة في ${n.path}")).use { it.write(text.toByteArray()) }
    }

    /** Creates parents as needed and returns the new or existing file after writing [text]. */
    fun writePath(path: String, text: String): Node {
        find(path)?.let { if (it.isDir) throw FsException("يوجد مجلد بهذا الاسم: $path"); write(it, text); return it }
        val p = parts(path)
        if (p.size < 2) throw FsException("ابدأ المسار باسم مجلد مشترك، مثل /${roots().firstOrNull()?.name ?: "المجلد"}/file.txt")
        return create(mkdirs(p.dropLast(1)), p.last()).also { write(it, text) }
    }

    fun mkdirs(path: String): Node = mkdirs(parts(path))

    private fun mkdirs(p: List<String>): Node {
        var n = roots().firstOrNull { it.name == p.firstOrNull() } ?: throw FsException("لا يوجد مجلد مشترك باسم ${p.firstOrNull()}")
        for (s in p.drop(1)) {
            val c = list(n).firstOrNull { it.name == s }
            n = if (c == null) create(n, s, Document.MIME_TYPE_DIR) else if (c.isDir) c else throw FsException("${c.path} ملف وليس مجلداً")
        }
        return n
    }

    // The generic type keeps the provider from appending an extension of its own to the name.
    fun create(dir: Node, name: String, mime: String = "application/octet-stream"): Node {
        checkName(name)
        if (list(dir).any { it.name == name }) throw FsException("الاسم مستخدم: $name")
        val u = DocumentsContract.createDocument(cr, dir.uri, mime, name) ?: throw FsException("تعذّر إنشاء $name")
        return query(u, dir.uri, dir.path).first()
    }

    fun rename(n: Node, name: String): Node {
        checkName(name)
        if (n.parent.isEmpty()) throw FsException("لا يمكن تعديل المجلد المشترك نفسه")
        if (list(get(n.parent)).any { it.name == name }) throw FsException("الاسم مستخدم: $name")
        val u = DocumentsContract.renameDocument(cr, n.uri, name) ?: n.uri
        return query(u, n.uri, n.parent).first()
    }

    fun delete(n: Node) {
        if (n.parent.isEmpty()) throw FsException("لا يمكن حذف المجلد المشترك نفسه")
        if (!DocumentsContract.deleteDocument(cr, n.uri)) throw FsException("تعذّر حذف ${n.path}")
    }

    suspend fun copy(n: Node, dir: Node, name: String = n.name): Node {
        if (!dir.isDir) throw FsException("الوجهة ليست مجلداً: ${dir.path}")
        if (n.isDir && (dir.path + "/").startsWith(n.path + "/")) throw FsException("لا يمكن وضع المجلد داخل نفسه")
        val out = create(dir, name, if (n.isDir) Document.MIME_TYPE_DIR else "application/octet-stream")
        try {
            if (n.isDir) list(n).forEach { currentCoroutineContext().ensureActive(); copy(it, out) }
            else {
                val i = cr.openInputStream(n.uri) ?: throw FsException("تعذّرت قراءة ${n.path}")
                i.use { s -> (cr.openOutputStream(out.uri, "wt") ?: throw FsException("تعذّرت الكتابة في ${out.path}")).use { s.copyTo(it, 64 * 1024) } }
            }
        } catch (e: Exception) {
            runCatching { delete(out) }
            throw e
        }
        return out
    }

    /** The source is deleted only after the whole copy succeeded. */
    suspend fun move(n: Node, dir: Node, name: String = n.name): Node {
        if (n.parent.isEmpty()) throw FsException("لا يمكن نقل المجلد المشترك نفسه")
        if (n.parent == dir.path) return if (name == n.name) n else rename(n, name)
        val out = copy(n, dir, name)
        delete(n)
        return out
    }

    /** Depth-first walk, skipping dependency and build folders unless the walk starts inside one. */
    suspend fun walk(dir: Node, limit: Int = 20_000, visit: suspend (Node) -> Boolean) {
        val stack = ArrayDeque(listOf(dir))
        var seen = 0
        while (stack.isNotEmpty()) {
            currentCoroutineContext().ensureActive()
            for (n in list(stack.removeLast())) {
                if (++seen > limit || !visit(n)) return
                if (n.isDir && n.name !in SKIP) stack.addLast(n)
            }
        }
    }

    suspend fun findNames(dir: Node, glob: String, max: Int = 200): List<Node> {
        val rx = globRegex(glob)
        return buildList { walk(dir) { n -> if (rx.matches(n.name) || rx.matches(n.path.removePrefix(dir.path + "/"))) add(n); size < max } }
    }

    suspend fun grep(dir: Node, rx: Regex, glob: String? = null, max: Int = 200): List<Hit> {
        val g = glob?.let(::globRegex)
        return buildList {
            val scan: suspend (Node) -> Boolean = { n ->
                if (!n.isDir && n.size <= MAX_TEXT && (g == null || g.matches(n.name))) {
                    runCatching { decode(bytes(n, MAX_TEXT)) }.getOrNull()?.lineSequence()?.forEachIndexed { i, l ->
                        if (size < max && rx.containsMatchIn(l)) add(Hit(n.path, i + 1, l.trim().take(240)))
                    }
                }
                size < max
            }
            if (dir.isDir) walk(dir, visit = scan) else scan(dir)
        }
    }

    companion object {
        const val MAX_TEXT = 1024 * 1024
        private val SKIP = setOf("node_modules", ".git", "build", ".gradle", "dist", "__pycache__", ".venv", "target", ".dart_tool")

        fun checkName(n: String) {
            if (n.isBlank() || n == "." || n == ".." || n.any { it in "/\\:*?\"<>|" || it.code < 32 }) throw FsException("اسم غير صالح: $n")
        }

        fun decode(b: ByteArray): String? {
            if (b.any { it == 0.toByte() }) return null
            return runCatching {
                Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(b)).toString()
            }.getOrNull()
        }

        fun globRegex(g: String): Regex = Regex(
            buildString {
                var i = 0
                while (i < g.length) {
                    when {
                        g.startsWith("**/", i) -> { append("(?:.*/)?"); i += 3; continue }
                        g.startsWith("**", i) -> { append(".*"); i += 2; continue }
                        g[i] == '*' -> append("[^/]*")
                        g[i] == '?' -> append("[^/]")
                        else -> append(Regex.escape(g[i].toString()))
                    }
                    i++
                }
            },
            RegexOption.IGNORE_CASE,
        )
    }
}
