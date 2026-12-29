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
        rule.waitForIdle()
        rule.onNodeWithText("حفظ واتصال").assertExists()
        assert(vm.messages.isEmpty() && vm.input == "مرحبا")
        shot("8_provider")
    }
}
