package com.astry.code

import android.graphics.Bitmap
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import com.astry.code.data.Msg
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** Renders the real screens to build/screens so layout can be reviewed without a device. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "ar-rSA-w411dp-h914dp-xhdpi")
class ScreensTest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()
    private val vm get() = androidx.lifecycle.ViewModelProvider(rule.activity)[AppVm::class.java]

    /** AndroidX keeps the first test's application for every later view model, so that one's settings are cleared. */
    @org.junit.Before @org.junit.After fun forget() {
        vm.getApplication<App>().settings.run { providerId = "astry"; astryUrl = ""; customUrl = ""; systemPrompt = ""; phoneFiles = false }
    }

    // Robolectric's main looper only runs when asked, and replies arrive from background threads.
    private fun await(ok: () -> Boolean) {
        val end = System.nanoTime() + 15_000_000_000
        while (true) {
            org.robolectric.shadows.ShadowLooper.idleMainLooper()
            if (ok()) break
            check(System.nanoTime() < end) { "timed out; toast=${vm.toast} messages=${vm.messages.toList()}" }
            Thread.sleep(20)
        }
    }

    private fun shot(name: String) {
        rule.waitForIdle()
        val f = File("build/screens/$name.png").apply { parentFile!!.mkdirs() }
        rule.runOnUiThread {
            val v = (org.robolectric.shadows.ShadowDialog.getLatestDialog()?.takeIf { it.isShowing }?.window ?: rule.activity.window).decorView
            val b = Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888)
            v.draw(android.graphics.Canvas(b))
            f.outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
    }

    @Test fun main() {
        shot("1_home")
        rule.onNodeWithContentDescription("القائمة").performClick(); shot("2_drawer")
        rule.onAllNodesWithText("مورفي").onLast().performClick(); shot("3_morphy")
        rule.runOnUiThread { vm.screen = Screen.AGENTS }; shot("4_agents")
        rule.runOnUiThread { vm.screen = Screen.SETTINGS }; shot("5_settings")
        rule.runOnUiThread { vm.screen = Screen.FILES }; shot("6_files")
    }

    @Test fun conversation() {
        val call = JSONArray().put(JSONObject().put("id", "1").put("function", JSONObject().put("name", "read_file").put("arguments", "{\"path\":\"/Projects/app/src/Main.kt\"}")))
        rule.runOnUiThread {
            vm.messages += listOf(
                Msg(1, "user", "اقرأ ملف Main.kt واشرحه لي"), Msg(2, "assistant", toolCalls = call), Msg(3, "tool", "1\tfun main() {}", toolCallId = "1"),
                Msg(4, "assistant", "## نتيجة القراءة\nالملف يحتوي على دالة **واحدة** اسمها `main`:\n\n- تطبع رسالة ترحيب\n- لا تستقبل معاملات\n\n```kotlin\nfun main() {\n    // greet\n    println(\"Hello\")\n}\n```\n\n| الدالة | الأسطر |\n|---|---|\n| main | 4 |"),
            )
        }
        shot("7_chat")
    }

    @Test fun skillsPage() {
        rule.runOnUiThread { vm.screen = Screen.SETTINGS }
        rule.onNodeWithText("السكلات").performScrollTo().performClick()
        rule.onNodeWithContentDescription("أضف إعلان-فيديو").performScrollTo().performClick()
        await { vm.skills.size == 1 }
        rule.onNodeWithText("اكتب سكل").performScrollTo().performClick()
        rule.onNodeWithText("مثل: تقرير-أسبوعي").performTextInput("ردود العملاء")
        rule.onNodeWithText("مثل: عند كتابة تقرير أسبوعي للمدير").performTextInput("عند الرد على عميل")
        rule.onNodeWithText("اكتب الخطوات", substring = true).performTextInput("رد بلطف وباختصار")
        shot("14_skill_editor")
        rule.onNodeWithText("حفظ").performScrollTo().performClick()
        await { vm.skills.size == 2 }
        org.junit.Assert.assertEquals("ردود-العملاء", vm.skills[1].name)
        shot("15_skills")
        rule.onNodeWithText("اكتب سكل").performScrollTo().performClick()
        rule.onNodeWithText("اكتب الخطوات", substring = true).performTextInput("---\nname: pasted\ndescription: من مكان آخر\n---\nخطوة")
        rule.onNodeWithText("pasted").assertExists(); rule.onNodeWithText("خطوة").assertExists()
        rule.onNodeWithContentDescription("رجوع").performClick()
        rule.onNodeWithText("تجاهلها").performClick()
        rule.onNodeWithText("ردود-العملاء").performScrollTo().performClick()
        rule.onNodeWithText("حذف السكل").performScrollTo().performClick()
        org.junit.Assert.assertEquals(2, vm.skills.size)
        rule.onNodeWithText("حذف").performClick()
        await { vm.skills.size == 1 }
        rule.runOnUiThread { vm.deleteSkill(vm.skills[0]) }
        await { vm.skills.isEmpty() }
    }

    @Test fun appsPage() {
        rule.runOnUiThread { vm.screen = Screen.SETTINGS }
        rule.onNodeWithText("التطبيقات").performScrollTo().performClick()
        shot("12_apps")
        rule.onNodeWithText("تطبيق آخر").performClick()
        rule.onNodeWithText("اربط").assertExists()
        shot("13_apps_other")
    }

    @Test fun cloudFileCards() {
        val id = "B".repeat(20)
        fun call(n: Int, name: String, args: String) = JSONArray().put(JSONObject().put("id", "$n").put("function", JSONObject().put("name", name).put("arguments", args)))
        val page = "Saved لعبة.html (9120 bytes)\nid: $id\nurl: https://s.dev/f/$id/%D9%84%D8%B9%D8%A8%D8%A9.html"
        rule.runOnUiThread {
            vm.messages += listOf(
                Msg(1, "user", "سو لي لعبة وفيديو لها"),
                Msg(2, "assistant", toolCalls = call(1, "save_cloud_file", "{\"name\":\"لعبة.html\"}")), Msg(3, "tool", page, toolCallId = "1"),
                Msg(4, "assistant", toolCalls = call(2, "edit_cloud_file", "{\"id\":\"$id\"}")), Msg(5, "tool", page, toolCallId = "2"),
                Msg(6, "assistant", toolCalls = call(3, "make_video", "{\"name\":\"promo\"}")), Msg(7, "tool", "Saved promo.mp4 (900 bytes)\nid: x\nurl: https://s.dev/f/${"C".repeat(20)}/promo.mp4\n\n${com.astry.code.agent.REVIEW_OK}", toolCallId = "3"),
                Msg(8, "assistant", "جاهزة. اللعبة تشتغل باللمس، والفيديو 8 ثوانٍ بدون صوت."),
            )
        }
        shot("11_cloud")
        rule.onNodeWithText("راجعته ASTRY", substring = true).assertExists()
        rule.onAllNodesWithText("افتح").assertCountEquals(1) // one card for the page, although it was saved twice
        rule.onAllNodesWithText("تنزيل").assertCountEquals(2)
    }

    @Test fun previewReportsErrorsToTheAgent() {
        val u = "https://s.dev/f/${"D".repeat(20)}/%D9%84%D8%B9%D8%A8%D8%A9.html"
        rule.runOnUiThread { vm.preview = u }
        rule.onNodeWithText("لعبة.html").assertExists()
        fun find(v: android.view.View): android.webkit.WebView? = v as? android.webkit.WebView ?: (v as? android.view.ViewGroup)?.let { g -> (0 until g.childCount).firstNotNullOfOrNull { find(g.getChildAt(it)) } }
        val web = find(rule.activity.window.decorView)!!
        org.junit.Assert.assertEquals(u, org.robolectric.Shadows.shadowOf(web).lastLoadedUrl)
        org.junit.Assert.assertFalse(web.settings.allowFileAccess || web.settings.allowContentAccess)
        rule.onNodeWithText("أصلحها").assertDoesNotExist()
        rule.runOnUiThread {
            val c = org.robolectric.Shadows.shadowOf(web).webChromeClient!!
            repeat(2) { c.onConsoleMessage(android.webkit.ConsoleMessage("x is not defined", u, 7, android.webkit.ConsoleMessage.MessageLevel.ERROR)) }
            c.onConsoleMessage(android.webkit.ConsoleMessage("hi", u, 1, android.webkit.ConsoleMessage.MessageLevel.LOG))
        }
        rule.onNodeWithText("ظهر خطأ في الصفحة").assertExists(); shot("16_preview")
        val ask = com.astry.code.ui.fixRequest(u, listOf("x is not defined (سطر 7)"))
        org.junit.Assert.assertTrue(ask, "لعبة.html" in ask && "D".repeat(20) in ask && "x is not defined" in ask)
        rule.onNodeWithContentDescription("إغلاق المعاينة").performClick()
        org.junit.Assert.assertNull(vm.preview)
    }

    @Test fun projectsInTheDrawer() {
        rule.onNodeWithContentDescription("القائمة").performClick()
        rule.onNodeWithText("مشروع جديد").assertExists()
        // A text field inside a dialog never settles under Robolectric, so the dialog itself is checked on an emulator.
        rule.runOnUiThread { vm.saveProject(com.astry.code.data.Project(0, "قناة يوتيوب", "أسلوب سريع")) }
        await { vm.projects.size == 1 && vm.projectFilter == vm.projects[0].id }
        org.junit.Assert.assertEquals(vm.projects[0].id, vm.chatProject)
        shot("18_drawer_project")
        rule.runOnUiThread { vm.deleteProject(vm.projects[0]) }
        await { vm.projects.isEmpty() && vm.projectFilter == null && vm.chatProject == null }
    }

    @Test fun textSizeChangesTheScreen() {
        rule.runOnUiThread { vm.screen = Screen.SETTINGS }
        rule.onNodeWithContentDescription("حجم الخط 1.3").performScrollTo().performClick()
        org.junit.Assert.assertEquals(1.3f, vm.textScale); shot("19_big_text")
        rule.onNodeWithContentDescription("حجم الخط 1.0").performScrollTo().performClick()
    }

    /** The built-in model needs no setup, so this starts from a provider whose key is missing. */
    @Test fun sendingBeforeSetupKeepsTheTextAndAsks() {
        val app = vm.getApplication<App>()
        app.settings.providerId = "openai"
        rule.runOnUiThread {
            val fresh = AppVm(app).apply { input = "مرحبا" }
            org.junit.Assert.assertFalse(fresh.send())
            org.junit.Assert.assertTrue(fresh.providerSheet && fresh.messages.isEmpty() && fresh.input == "مرحبا")
            vm.providerSheet = true
        }
        await { rule.onAllNodesWithText("حفظ واتصال").fetchSemanticsNodes().isNotEmpty() }
        shot("8_provider")
    }

    @Test fun caesarSheets() {
        val names = com.astry.code.llm.CAESARS.map { it.name }.take(4)
        rule.runOnUiThread { vm.showForTest(com.astry.code.llm.PROVIDERS.first { it.id == "caesar" }, names + "claude-opus-5.6") ; vm.modelSheet = true }
        shot("19_caesar")
        names.forEach { rule.onAllNodesWithText(it).onLast().assertExists() }
        rule.onNodeWithText("الأقوى · مدفوع من رصيدك", substring = true).assertExists()
        rule.runOnUiThread { vm.showForTest(vm.provider, com.astry.code.llm.CAESARS.map { it.name }) }
        rule.onAllNodes(hasSetTextAction()).onLast().performTextInput("DeepSeek") // found by what it is built on
        rule.onNodeWithText("نيرو", substring = true).assertExists(); shot("21_family")
        rule.runOnUiThread { vm.modelSheet = false; vm.providerSheet = true }
        rule.onNodeWithText("وسيط مستقل", substring = true).assertExists(); shot("20_caesar_key")
        rule.runOnUiThread { vm.providerSheet = false }
    }

    /** The user's own server is out of quota, so the built-in model answers and the chat says so. */
    @Test fun builtInModelStandsIn() {
        val server = okhttp3.mockwebserver.MockWebServer()
        server.dispatcher = object : okhttp3.mockwebserver.Dispatcher() {
            override fun dispatch(r: okhttp3.mockwebserver.RecordedRequest) = when {
                r.path!!.endsWith("/models") -> okhttp3.mockwebserver.MockResponse().setBody("""{"data":[{"id":"z-ai/glm-5.3:free"},{"id":"nvidia/nemotron-3-nano-omni:free"},{"id":"paid/one"}]}""")
                r.path!!.startsWith("/mine") -> okhttp3.mockwebserver.MockResponse().setResponseCode(429).setBody("{}")
                else -> okhttp3.mockwebserver.MockResponse().setBody("data: {\"choices\":[{\"delta\":{\"content\":\"أنا البديل\"},\"finish_reason\":\"stop\"}]}\n\ndata: [DONE]\n\n")
            }
        }
        rule.runOnUiThread {
            vm.getApplication<App>().settings.astryUrl = server.url("/v1").toString()
            org.junit.Assert.assertNull(vm.chooseProvider(com.astry.code.llm.PROVIDERS.last(), null, server.url("/mine/v1").toString()))
        }
        await { !vm.modelsLoading && vm.models.size == 3 }
        rule.runOnUiThread { vm.modelSheet = true }; shot("17_models")
        rule.onNodeWithText("المجاني فقط").performClick()
        rule.onNodeWithText("paid/one").assertDoesNotExist()
        rule.runOnUiThread { vm.chooseModel("paid/one"); vm.modelSheet = false; vm.send("هلا") }
        await { !vm.running && vm.messages.size == 2 }
        rule.onNodeWithText("أنا البديل").assertExists()
        rule.onNodeWithText("كمّل بدلاً منه", substring = true).assertExists(); shot("18_stood_in")
        rule.runOnUiThread { vm.chooseBackup(false); vm.send("ثانية") }
        await { !vm.running && vm.messages.size == 4 }
        org.junit.Assert.assertTrue(vm.messages.last().error!!, "429" in vm.messages.last().error!! && vm.stoodIn == null)
        rule.runOnUiThread { vm.chooseBackup(true); vm.deleteChat(vm.chats.first()) }
        await { vm.chats.isEmpty() }
        server.shutdown()
    }

    /** Point the built-in model at another server, send, and the written system prompt goes along. No key anywhere. */
    @Test fun builtInModelAndSystemPrompt() {
        val server = okhttp3.mockwebserver.MockWebServer()
        val seen = java.util.Collections.synchronizedList(ArrayList<Pair<okhttp3.mockwebserver.RecordedRequest, String>>())
        var full = false
        server.dispatcher = object : okhttp3.mockwebserver.Dispatcher() {
            override fun dispatch(r: okhttp3.mockwebserver.RecordedRequest): okhttp3.mockwebserver.MockResponse {
                val b = r.body.readUtf8(); seen += r to b
                return when {
                    r.path == "/v1/models" -> okhttp3.mockwebserver.MockResponse().setBody("""{"data":[{"id":"ASTRY Nova 1.0"}]}""")
                    full -> okhttp3.mockwebserver.MockResponse().setResponseCode(429).setHeader("Content-Type", "application/json").setBody("""{"error":{"message":"وصلت حدك اليومي"}}""")
                    else -> okhttp3.mockwebserver.MockResponse().setBody("data: {\"choices\":[{\"delta\":{\"content\":\"هلا والله\"},\"finish_reason\":\"stop\"}]}\n\ndata: [DONE]\n\n")
                }
            }
        }
        org.junit.Assert.assertEquals("astry", vm.provider.id)
        rule.onNodeWithText("ASTRY Nova 1.0").assertExists()
        rule.runOnUiThread { vm.screen = Screen.SETTINGS }
        rule.onNodeWithText("برومبت النظام").performScrollTo().performClick()
        rule.onNode(hasSetTextAction()).performTextInput("اسمك صقر")
        shot("10_system_prompt")
        rule.onNodeWithContentDescription("رجوع").performClick() // saved on leaving, without pressing "حفظ"
        rule.waitForIdle()
        org.junit.Assert.assertEquals("اسمك صقر", vm.systemPrompt)
        rule.runOnUiThread { vm.screen = Screen.HOME; org.junit.Assert.assertNull(vm.chooseProvider(vm.provider, null, server.url("/").toString())) }
        await { !vm.modelsLoading && vm.models == listOf("ASTRY Nova 1.0") }
        rule.runOnUiThread { vm.send("مرحبا") }
        await { !vm.running && vm.messages.size == 2 }
        rule.onNodeWithText("هلا والله").assertExists()
        val (req, body) = seen.last()
        org.junit.Assert.assertNull(req.getHeader("Authorization"))
        org.junit.Assert.assertTrue(req.getHeader("X-Astry-Device")!!.length > 20)
        val sys = JSONObject(body).getJSONArray("messages").getJSONObject(0).getString("content")
        org.junit.Assert.assertTrue(sys, "اسمك صقر" in sys)
        // Agents work in the cloud unless phone files are turned on.
        org.junit.Assert.assertTrue("make_video" in body && "save_cloud_file" in body)
        org.junit.Assert.assertFalse("\"delete_file\"" in body)
        full = true
        rule.runOnUiThread { vm.send("ثانية") }
        await { !vm.running && vm.messages.size == 4 }
        org.junit.Assert.assertEquals("وصلت حدك اليومي", vm.messages.last().error)
        rule.runOnUiThread { vm.deleteChat(vm.chats.first()) }
        await { vm.chats.isEmpty() }
        server.shutdown()
    }

    /** Types in the real composer and follows a whole turn: stream, tool approval, saved chat, reopening it. */
    @Test fun fullTurnThroughTheInterface() {
        val server = okhttp3.mockwebserver.MockWebServer()
        val bodies = java.util.Collections.synchronizedList(ArrayList<String>())
        server.dispatcher = object : okhttp3.mockwebserver.Dispatcher() {
            private fun sse(vararg d: String) = okhttp3.mockwebserver.MockResponse().setBody(d.joinToString("") { "data: $it\n\n" } + "data: [DONE]\n\n")
            override fun dispatch(r: okhttp3.mockwebserver.RecordedRequest): okhttp3.mockwebserver.MockResponse {
                if (r.path!!.endsWith("/models")) return okhttp3.mockwebserver.MockResponse().setBody("""{"data":[{"id":"m1"}]}""")
                val b = r.body.readUtf8(); bodies += b
                return when {
                    "You name conversations" in b -> sse("""{"choices":[{"delta":{"content":"عنوان ذكي"},"finish_reason":"stop"}]}""")
                    "\"role\":\"tool\"" in b -> sse("""{"choices":[{"delta":{"content":"حفظتها لك"},"finish_reason":"stop"}]}""")
                    else -> sse("""{"choices":[{"delta":{"tool_calls":[{"index":0,"id":"c1","function":{"name":"save_memory","arguments":"{\"fact\":\"يحب القهوة\"}"}}]},"finish_reason":"tool_calls"}]}""")
                }
            }
        }
        val app = org.robolectric.RuntimeEnvironment.getApplication() as App
        rule.runOnUiThread {
            org.junit.Assert.assertNull(vm.chooseProvider(com.astry.code.llm.PROVIDERS.last(), null, server.url("/v1").toString()))
            vm.chooseModel("m1")
        }
        rule.onNodeWithContentDescription("اكتب رسالتك").performTextInput("تذكر أني أحب القهوة")
        rule.onNodeWithContentDescription("إرسال").performClick()
        await { vm.pending != null }
        val shadow = org.robolectric.Shadows.shadowOf(app)
        org.junit.Assert.assertEquals(WorkService::class.java.name, shadow.nextStartedService.component!!.className)
        shot("9_approval")
        org.junit.Assert.assertTrue(app.db.memories().isEmpty())
        rule.onNodeWithText("وافق").performClick()
        await { !vm.running && vm.chats.firstOrNull()?.title == "عنوان ذكي" }
        await { shadow.nextStoppedService != null }
        rule.onNodeWithText("حفظتها لك").assertExists()
        org.junit.Assert.assertEquals("يحب القهوة", app.db.memories().single().text)
        rule.runOnUiThread { vm.newChat() }
        rule.onNodeWithContentDescription("القائمة").performClick()
        rule.onNodeWithText("عنوان ذكي").performClick()
        await { vm.messages.size == 4 }
        rule.onNodeWithText("حفظتها لك").assertExists()
        rule.runOnUiThread { vm.deleteChat(vm.chats.single()) }
        await { vm.chats.isEmpty() }
        server.shutdown()
    }
}
