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

    /** The application object, and so its stored provider, outlives a single test. */
    @org.junit.After fun forget() {
        org.robolectric.RuntimeEnvironment.getApplication().getSharedPreferences("astry", 0).edit().clear().commit()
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

    @Test fun sendingWithoutAKeyAsksForOne() {
        rule.onNodeWithContentDescription("اكتب رسالتك").performTextInput("مرحبا")
        rule.onNodeWithContentDescription("إرسال").performClick()
        await { vm.providerSheet }
        await { rule.onAllNodesWithText("حفظ واتصال").fetchSemanticsNodes().isNotEmpty() }
        assert(vm.messages.isEmpty() && vm.input == "مرحبا")
        shot("8_provider")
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
        shot("9_approval")
        org.junit.Assert.assertTrue(app.db.memories().isEmpty())
        rule.onNodeWithText("وافق").performClick()
        await { !vm.running && vm.chats.firstOrNull()?.title == "عنوان ذكي" }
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
