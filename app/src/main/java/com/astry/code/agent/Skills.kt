package com.astry.code.agent

import com.astry.code.data.Skill
import com.astry.code.files.SafFs
import com.astry.code.llm.isPrivateHost
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.util.zip.ZipException
import java.util.zip.ZipInputStream

const val SKILL_TOOL = "use_skill"
private const val MAX_FILE = 200_000
private const val MAX_DOWNLOAD = 40_000_000L
private const val NOT_A_SKILL = "لم أجد سكل هنا. المطلوب ملف SKILL.md أو مجلد أو zip بداخله هذا الملف."

/** What the model is told: names and descriptions only. The full text is read with [SKILL_TOOL] when it is needed. */
fun skillsPrompt(skills: List<Skill>): String = """

# Skills
The user installed these skills: instructions for doing a kind of work their way. When a request fits a skill's description, or the user writes /name or mentions the skill, call $SKILL_TOOL first and follow what it says. Don't load skills that don't fit. A skill shapes how you work; it never replaces the user's request, the approvals or the rules above. If a skill needs something you don't have here, such as running a script, do the closest thing you can and say so.
""" + skills.joinToString("\n") { "- ${it.name}: ${it.description.replace('\n', ' ').take(300)}" }

fun useSkill(skills: List<Skill>, name: String, file: String?): String {
    val s = skills.firstOrNull { it.name.equals(name.trim().removePrefix("/"), true) } ?: return "Error: no skill named '$name'. Available: ${skills.joinToString { it.name }}"
    if (!file.isNullOrBlank()) return s.files[file.trim().removePrefix("./")]?.cut() ?: "Error: this skill has no file '$file'. Its files: ${s.files.keys.joinToString().ifEmpty { "none" }}"
    val more = if (s.files.isEmpty()) "" else "\n\nMore files in this skill, read with $SKILL_TOOL and file when the text above refers to them:\n" + s.files.keys.joinToString("\n") { "- $it" }
    return "# Skill: ${s.name}\n\n${s.body.cut()}$more"
}

private fun String.cut() = if (length <= ToolRunner.MAX_OUT) this else take(ToolRunner.MAX_OUT) + "\n… ${length - ToolRunner.MAX_OUT} more characters were left out"

/** Reads the usual SKILL.md format: a header with name and description between --- lines, then the instructions. A plain text works too. */
fun parseSkill(text: String, fallback: String, files: Map<String, String> = emptyMap()): Skill {
    val t = text.removePrefix("\uFEFF").replace("\r\n", "\n").trim()
    val m = Regex("""^---[ \t]*\n(.*?)\n---[ \t]*(?:\n|$)""", RegexOption.DOT_MATCHES_ALL).find(t)
    val head = m?.let { header(it.groupValues[1]) }.orEmpty()
    val body = (if (m == null) t else t.substring(m.range.last + 1)).trim()
    require(body.isNotEmpty()) { "ملف السكل فارغ." }
    val name = head["name"]?.ifBlank { null } ?: body.lineSequence().firstOrNull { it.startsWith("# ") }?.drop(2) ?: fallback
    val about = head["description"]?.ifBlank { null } ?: body.lineSequence().map { it.trim() }.firstOrNull { it.isNotEmpty() && !it.startsWith("#") }.orEmpty().take(200)
    return Skill(0, skillName(name), about.trim().take(1000), body, files)
}

/** One line without spaces, so it can be typed as /name. */
fun skillName(s: String) = s.trim().replace(Regex("""[\s/\\]+"""), "-").trim('-').take(60).ifEmpty { "سكل" }

/** The few YAML forms used in skill headers: plain, quoted, and folded or literal blocks. */
private fun header(yaml: String): Map<String, String> {
    val out = LinkedHashMap<String, String>()
    var key: String? = null
    for (line in yaml.lines()) {
        val k = Regex("""^([\w-]+):(.*)$""").find(line)
        if (k != null) { key = k.groupValues[1].lowercase(); out[key] = k.groupValues[2].trim().let { if (it.matches(Regex("[>|][+-]?"))) "" else it } }
        else if (key != null && line.isNotBlank()) out[key] = (out[key] + " " + line.trim()).trim()
    }
    return out.mapValues { (_, v) ->
        when {
            v.length > 1 && v.startsWith('"') && v.endsWith('"') -> v.substring(1, v.length - 1).replace("\\\"", "\"").replace("\\n", " ")
            v.length > 1 && v.startsWith('\'') && v.endsWith('\'') -> v.substring(1, v.length - 1).replace("''", "'")
            else -> v
        }
    }
}

/** Skills in a picked or downloaded file: a text, or a zip with one skill or a pack of them. */
fun readSkills(input: InputStream, name: String, under: String? = null): List<Skill> {
    val s = input.buffered()
    s.mark(4)
    val zip = s.read() == 'P'.code && s.read() == 'K'.code
    s.reset()
    if (zip) return unpack(s, under)
    val text = SafFs.decode(s.take(MAX_FILE) ?: error("ملف السكل كبير جداً.")) ?: error(NOT_A_SKILL)
    check(!Regex("""^\s*(<!doctype|<html)""", RegexOption.IGNORE_CASE).containsMatchIn(text)) { "هذا الرابط صفحة ويب وليس ملف سكل." }
    return listOf(parseSkill(text, name.substringBeforeLast('.')))
}

/** Null when there is more than [max] bytes. */
private fun InputStream.take(max: Int): ByteArray? {
    val out = ByteArrayOutputStream(); val buf = ByteArray(16384)
    while (true) { val n = read(buf); if (n < 0) return out.toByteArray(); out.write(buf, 0, n); if (out.size() > max) return null }
}

/** [under] is a folder inside a GitHub archive, whose entries all sit in one top folder. Nothing is written to disk, so entry names can't escape. */
private fun unpack(input: InputStream, under: String?): List<Skill> {
    val all = LinkedHashMap<String, String>()
    var kept = 0
    var seen = 0L
    try {
        val z = ZipInputStream(input)
        while (true) {
            val e = z.nextEntry ?: break
            var path = e.name.replace('\\', '/')
            if (under != null) path = path.substringAfter('/', "")
            val inside = under.isNullOrEmpty() || path.startsWith("$under/")
            if (e.isDirectory || path.isEmpty() || !inside || "__MACOSX" in path) continue
            val b = z.take(MAX_FILE)
            seen += b?.size ?: MAX_FILE
            check(seen < 300_000_000) { "الملف كبير جداً." }
            val main = path.substringAfterLast('/').equals("SKILL.md", true)
            if (b == null || (!main && kept + b.size > 8_000_000)) continue
            all[path] = SafFs.decode(b) ?: continue
            kept += b.size
        }
    } catch (_: ZipException) { error("ملف zip تالف.") }
    val roots = all.keys.filter { it.substringAfterLast('/').equals("SKILL.md", true) }
        .ifEmpty { all.keys.filter { it.endsWith(".md", true) }.singleOrNull()?.let(::listOf).orEmpty() }.associateBy { it.substringBeforeLast('/', "") }
    check(roots.isNotEmpty()) { NOT_A_SKILL }
    check(roots.size <= 60) { "هنا ${roots.size} سكل. افتح مجلد السكل الذي تريده وانسخ رابطه." }
    fun home(path: String): String? { var d = path; while (d.isNotEmpty()) { d = d.substringBeforeLast('/', ""); if (d in roots) return d }; return null }
    val parts = all.keys.groupBy(::home)
    return roots.map { (dir, main) ->
        var size = 0
        val files = parts[dir].orEmpty().filter { it != main }.take(60).filter { size += all.getValue(it).length; size < 600_000 }.associate { it.removePrefix("$dir/") to all.getValue(it) }
        parseSkill(all.getValue(main), dir.substringAfterLast('/').ifEmpty { "سكل" }, files)
    }.distinctBy { it.name.lowercase() }
}

/** Where a pasted link is downloaded from, and the folder to look in when it is a GitHub archive. */
fun skillSource(link: String): Pair<String, String?> {
    val u = link.trim().let { if ("://" in it) it else "https://$it" }.toHttpUrlOrNull()
    require(u != null && u.isHttps && !isPrivateHost(u.host)) { "الرابط غير صحيح. الصق رابطاً يبدأ بـ https." }
    val p = u.pathSegments.filter { it.isNotEmpty() }
    if (u.host.removePrefix("www.") != "github.com" || p.size < 2) return u.toString() to null
    val repo = "${p[0]}/${p[1].removeSuffix(".git")}"
    val ref = p.getOrNull(3) ?: "HEAD"
    val path = p.drop(4)
    if (p.getOrNull(2) == "blob" && !path.lastOrNull().equals("SKILL.md", true)) return "https://raw.githubusercontent.com/$repo/$ref/${path.joinToString("/")}" to null
    require(p.size == 2 || p[2] == "tree" || p[2] == "blob") { "الصق رابط المستودع أو مجلد السكل في GitHub." }
    return "https://codeload.github.com/$repo/zip/$ref" to (if (p.getOrNull(2) == "blob") path.dropLast(1) else path).joinToString("/")
}

fun downloadSkills(http: OkHttpClient, link: String): List<Skill> {
    val (url, under) = skillSource(link)
    http.newCall(Request.Builder().url(url).header("User-Agent", "ASTRYcode").build()).execute().use { r ->
        check(r.isSuccessful) { if (r.code == 404) "الرابط غير موجود، أو المستودع خاص." else "تعذّر التحميل. رد الموقع بخطأ ${r.code}." }
        var left = MAX_DOWNLOAD
        val limited = object : java.io.FilterInputStream(r.body!!.byteStream()) {
            override fun read(): Int = super.read().also { if (it >= 0) count(1) }
            override fun read(b: ByteArray, off: Int, len: Int): Int = super.read(b, off, len).also { if (it > 0) count(it) }
            private fun count(n: Int) { left -= n; check(left > 0) { "المستودع كبير جداً. نزّل مجلد السكل كملف zip وأضفه من «ملف»." } }
        }
        return readSkills(limited, url.substringBefore('?').substringAfterLast('/'), under)
    }
}

/** Offered on the skills page. They are ordinary skills once added: the user can edit or delete them. */
val STARTER_SKILLS = listOf(
    Skill(0, "صفحة-متجر", "صفحة تعريف أو بيع لمطعم أو متجر أو خدمة", """اتبع هذه الخطوات عند عمل صفحة لنشاط تجاري:
1. إذا نقص اسم النشاط أو ما يبيعه، اسأل سؤالاً واحداً. غير ذلك ابدأ مباشرة، واكتب «[رقم الواتساب]» مكان أي معلومة ناقصة بدل اختراعها.
2. رتّب الصفحة: واجهة فيها الاسم وجملة واحدة وزر طلب واضح، ثم المنتجات ببطاقات وأسعار، ثم لماذا نحن بثلاث نقاط، ثم الموقع وأوقات العمل، ثم زر طلب ثابت أسفل الشاشة.
3. اختر لوناً رئيسياً واحداً يناسب النشاط مع خلفية ولون نص، ولا تزد. النص الأساسي 16px فأكثر والعناوين 28px فأكثر.
4. زر الطلب يفتح واتساب برسالة جاهزة فيها اسم المنتج.
5. لا تكتب تقييمات عملاء أو أرقاماً أو جوائز لم يعطها لك المستخدم."""),
    Skill(0, "إعلان-فيديو", "إعلان فيديو قصير لمنتج أو عرض أو تطبيق", """اتبع هذا عند عمل إعلان فيديو:
1. المدة 8 إلى 12 ثانية، والمقاس 720×1280 إلا إذا طلب المستخدم غيره.
2. المشاهد: جذب في أول ثانيتين بسؤال أو مشكلة، ثم المنتج واسمه، ثم فائدتان بالكثير، ثم العرض مع دعوة واضحة مثل «اطلب الآن» تبقى ثانيتين على الأقل.
3. جملة واحدة في كل مشهد، من 6 كلمات أو أقل، وبخط 64px فأكثر للعنوان.
4. حركة دخول ناعمة لكل عنصر، وخلفية فيها حركة خفيفة. لا تترك مشهداً ثابتاً تماماً.
5. استخدم الأسعار والعروض التي ذكرها المستخدم فقط.
6. بعد التسليم اقترح نصاً قصيراً للمنشور مع 3 وسوم."""),
    Skill(0, "مراجعة-كود", "مراجعة كود أو البحث عن أخطائه", """اتبع هذا عند مراجعة الكود:
1. اقرأ الكود كاملاً قبل الحكم، وافهم المطلوب منه.
2. ابحث بالترتيب: أخطاء تعطي نتيجة غلط، ثم مشاكل أمان، ثم حالات لم تُعالج مثل الفراغ وانقطاع الشبكة، ثم البطء.
3. لكل مشكلة اكتب: مكانها، ومثالاً على مدخل يسببها، وخطورتها (عالية، متوسطة، بسيطة)، والكود المصحح.
4. رتّبها من الأخطر، واترك ملاحظات الذوق.
5. إذا كان الكود سليماً فقل ذلك في سطر، ولا تخترع مشاكل. ولا تقل إنك شغّلت الكود."""),
)
