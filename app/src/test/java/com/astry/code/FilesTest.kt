package com.astry.code

import android.content.pm.ProviderInfo
import android.database.MatrixCursor
import android.net.Uri
import android.os.Bundle
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.provider.DocumentsProvider
import android.webkit.MimeTypeMap
import com.astry.code.agent.ToolRunner
import com.astry.code.data.Db
import com.astry.code.files.FsException
import com.astry.code.files.SafFs
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File

/** A documents provider over a real folder, so SafFs runs against the framework's own SAF code path. */
class DiskProvider : DocumentsProvider() {
    companion object { lateinit var base: File }
    private fun f(id: String) = if (id == "root") base else File(base, id.removePrefix("root/"))
    private fun id(f: File) = if (f == base) "root" else "root/" + f.relativeTo(base).path
    private val cols = arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE, Document.COLUMN_SIZE, Document.COLUMN_LAST_MODIFIED, Document.COLUMN_FLAGS)
    private fun MatrixCursor.put(x: File) = addRow(arrayOf(id(x), if (x == base) "Projects" else x.name, if (x.isDirectory) Document.MIME_TYPE_DIR else MimeTypeMap.getSingleton().getMimeTypeFromExtension(x.extension) ?: "application/octet-stream", x.length(), x.lastModified(), 0))
    override fun onCreate() = true
    override fun queryRoots(p: Array<out String>?) = MatrixCursor(arrayOf("root_id"))
    override fun queryDocument(d: String, p: Array<out String>?) = MatrixCursor(cols).apply { if (!f(d).exists()) throw java.io.FileNotFoundException(d); put(f(d)) }
    override fun queryChildDocuments(d: String, p: Array<out String>?, s: String?) = MatrixCursor(cols).apply { f(d).listFiles()!!.forEach { put(it) } }
    override fun openDocument(d: String, mode: String, c: CancellationSignal?): ParcelFileDescriptor = ParcelFileDescriptor.open(f(d), ParcelFileDescriptor.parseMode(mode))
    override fun createDocument(p: String, mime: String, name: String): String = File(f(p), name).also { if (mime == Document.MIME_TYPE_DIR) it.mkdir() else it.createNewFile() }.let(::id)
    override fun deleteDocument(d: String) { f(d).deleteRecursively() }
    override fun renameDocument(d: String, n: String): String = File(f(d).parentFile, n).also { f(d).renameTo(it) }.let(::id)
    override fun isChildDocument(p: String, d: String) = d.startsWith(p)
}

/** Robolectric still calls the pre-Android 8 query method, which DocumentsProvider refuses: this forwards to the current one. */
class Front : android.content.ContentProvider() {
    companion object { lateinit var inner: DocumentsProvider }
    override fun onCreate() = true
    override fun query(u: Uri, p: Array<out String>?, s: String?, a: Array<out String>?, o: String?) = inner.query(u, p, Bundle(), null)
    override fun getType(u: Uri) = inner.getType(u)
    override fun call(m: String, a: String?, b: Bundle?) = inner.call(m, a, b)
    override fun openFile(u: Uri, mode: String) = inner.openFile(u, mode)
    override fun insert(u: Uri, v: android.content.ContentValues?): Uri? = null
    override fun delete(u: Uri, s: String?, a: Array<out String>?) = 0
    override fun update(u: Uri, v: android.content.ContentValues?, s: String?, a: Array<out String>?) = 0
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = android.app.Application::class)
class FilesTest {
    private val app = RuntimeEnvironment.getApplication()
    private var saved = listOf<String>()
    private val fs = SafFs(app.contentResolver, { saved }, { saved = it })
    private val base = File(app.cacheDir, "disk").apply { deleteRecursively(); mkdirs() }

    @Before fun setUp() {
        DiskProvider.base = base
        Front.inner = Robolectric.buildContentProvider(DiskProvider::class.java).create(ProviderInfo().apply { authority = "disk"; exported = true; grantUriPermissions = true; readPermission = android.Manifest.permission.MANAGE_DOCUMENTS; writePermission = readPermission }).get()
        Robolectric.buildContentProvider(Front::class.java).create("disk")
        File(base, "src/deep").mkdirs(); File(base, "node_modules/x").mkdirs()
        File(base, "src/Main.kt").writeText("fun main() {\n    println(\"سلام\")\n}\n"); File(base, "src/deep/Util.kt").writeText("val needle = 1\n")
        File(base, "node_modules/x/skip.kt").writeText("needle"); File(base, "pic.bin").writeBytes(byteArrayOf(0, 1, 2))
        fs.addRoot(DocumentsContract.buildTreeDocumentUri("disk", "root"))
    }

    @Test fun browseReadWriteRenameDelete() = runBlocking {
        assertEquals("/Projects", fs.roots().single().path)
        assertEquals(listOf("node_modules", "src", "pic.bin"), fs.list(fs.get("/Projects")).map { it.name })
        assertTrue(fs.text(fs.get("/Projects/src/Main.kt")).contains("سلام"))
        assertThrows(FsException::class.java) { fs.text(fs.get("/Projects/pic.bin")) }
        fs.writePath("/Projects/new/a/b.txt", "long content"); fs.writePath("/Projects/new/a/b.txt", "hi")
        assertEquals("hi", File(base, "new/a/b.txt").readText())
        fs.rename(fs.get("/Projects/new/a/b.txt"), "c.txt"); assertTrue(File(base, "new/a/c.txt").exists())
        fs.delete(fs.get("/Projects/new/a/c.txt")); assertFalse(File(base, "new/a/c.txt").exists())
        assertThrows(FsException::class.java) { fs.get("/Projects/../etc") }
        assertThrows(FsException::class.java) { fs.delete(fs.get("/Projects")) }
        assertThrows(FsException::class.java) { fs.writePath("/Other/x.txt", "") }
        fs.removeRoot(fs.get("/Projects")); assertTrue(fs.roots().isEmpty())
    }

    @Test fun copyMoveAndCollisions() = runBlocking {
        val root = fs.get("/Projects")
        fs.copy(fs.get("/Projects/src"), root, "copy")
        assertEquals("val needle = 1\n", File(base, "copy/deep/Util.kt").readText())
        fs.move(fs.get("/Projects/copy/Main.kt"), root)
        assertTrue(File(base, "Main.kt").exists() && !File(base, "copy/Main.kt").exists())
        File(base, "copy/Main.kt").writeText("other")
        assertTrue(runCatching { fs.move(fs.get("/Projects/copy/Main.kt"), root) }.isFailure)
        assertEquals("other", File(base, "copy/Main.kt").readText())
        assertTrue(runCatching { fs.move(fs.get("/Projects/src"), fs.get("/Projects/src/deep")) }.isFailure)
        assertTrue(File(base, "src/deep/Util.kt").exists())
    }

    @Test fun assistantToolsWorkOnRealFiles() = runBlocking {
        val db = Db(app); val t = ToolRunner(fs, db, OkHttpClient())
        suspend fun run(n: String, vararg a: Pair<String, Any>) = t.run(n, JSONObject(a.toMap()))
        assertEquals("/Projects/", run("list_files", "path" to "/"))
        assertEquals("/Projects/src/deep/Util.kt:1: val needle = 1", run("search_files", "path" to "/Projects", "pattern" to "needle"))
        assertTrue(run("find_files", "path" to "/Projects", "glob" to "**/*.kt").lines().size == 2)
        assertTrue(run("read_file", "path" to "/Projects/src/Main.kt", "offset" to 2, "limit" to 1).startsWith("2\t    println"))
        assertEquals("Edited /Projects/src/Main.kt", run("edit_file", "path" to "/Projects/src/Main.kt", "old_text" to "println", "new_text" to "print"))
        assertTrue(File(base, "src/Main.kt").readText().contains("    print(\"سلام\")"))
        assertEquals("Moved to /Projects/lib/U.kt", run("move_file", "from" to "/Projects/src/deep/Util.kt", "to" to "/Projects/lib/U.kt"))
        assertTrue(File(base, "lib/U.kt").exists())
        assertTrue(run("copy_file", "from" to "/Projects/lib/U.kt", "to" to "/Projects/src").contains("/Projects/src/U.kt"))
        assertEquals("Deleted /Projects/lib/U.kt", run("delete_file", "path" to "/Projects/lib/U.kt"))
        assertTrue(run("read_file", "path" to "/Projects/none").startsWith("Error:"))
        assertTrue(run("web_fetch", "url" to "https://192.168.1.1/").startsWith("Error:"))
        db.close()
    }
}
