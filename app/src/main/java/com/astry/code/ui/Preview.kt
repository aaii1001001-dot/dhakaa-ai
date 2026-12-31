package com.astry.code.ui

import android.annotation.SuppressLint
import android.content.Intent
import android.net.Uri
import android.webkit.ConsoleMessage
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.OpenInBrowser
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.outlined.TouchApp
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.astry.code.AppVm
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** What the agent is told after the user tried a page and it reported errors. */
internal fun fixRequest(url: String, errors: List<String>): String {
    val (id, name) = url.trimEnd('/').split('/').takeLast(2)
    return "جرّبت الملف «${Uri.decode(name)}» وظهرت فيه هذه الأخطاء. اقرأه وأصلح سببها في نفس الملف (id: $id):\n" + errors.joinToString("\n") { "- $it" }
}

/** Presses every visible control once and swipes over the page, as an impatient user would. Errors reach the console, which the preview listens to. */
internal const val TRY_IT = """(() => {
  const seen = new WeakSet(); let steps = 0; window.__astryPressed = 0;
  window.alert = () => {}; window.confirm = () => true; window.prompt = () => "1";
  const touch = (el, x, y, x2, y2) => { const at = (type, cx, cy) => { const o = { bubbles: true, cancelable: true, clientX: cx, clientY: cy, pointerId: 1, isPrimary: true, pointerType: "touch" }; el.dispatchEvent(new PointerEvent("pointer" + type, o)); try { const p = new Touch({ identifier: 1, target: el, clientX: cx, clientY: cy }); const up = type === "up"; el.dispatchEvent(new TouchEvent(type === "down" ? "touchstart" : up ? "touchend" : "touchmove", { bubbles: true, cancelable: true, touches: up ? [] : [p], targetTouches: up ? [] : [p], changedTouches: [p] })); } catch (e) {} }; at("down", x, y); at("move", (x + x2) / 2, (y + y2) / 2); at("move", x2, y2); at("up", x2, y2); };
  const step = () => {
    if (steps++ >= 16) return;
    setTimeout(step, 300);
    const next = [...document.querySelectorAll("button,[role=button],[onclick],input[type=button],input[type=checkbox],select,summary")].find((b) => { const r = b.getBoundingClientRect(); return !seen.has(b) && !b.disabled && r.width > 4 && r.height > 4 && getComputedStyle(b).visibility !== "hidden"; });
    if (next) { seen.add(next); window.__astryPressed++; const r = next.getBoundingClientRect(), x = r.x + r.width / 2, y = r.y + r.height / 2; touch(next, x, y, x, y); next.click(); return; }
    const w = innerWidth, h = innerHeight, el = document.elementFromPoint(w / 2, h / 2) || document.body, d = [[.25, 0], [-.25, 0], [0, -.2], [0, .2]][steps % 4];
    touch(el, w / 2, h / 2, w * (.5 + d[0]), h * (.5 + d[1]));
    const key = ["ArrowRight", "ArrowLeft", "ArrowUp", " "][steps % 4]; for (const k of ["keydown", "keyup"]) el.dispatchEvent(new KeyboardEvent(k, { key, code: key === " " ? "Space" : key, bubbles: true }));
  };
  step();
})()"""

/** Tries a finished page inside the app. The page is code a model wrote, so it gets no access to the phone's files or to the app. */
@SuppressLint("SetJavaScriptEnabled") // Pages and games are useless without scripts; nothing of the app is exposed to them.
@Composable
fun Preview(vm: AppVm, url: String) {
    val ctx = LocalContext.current
    val errors = remember { mutableStateListOf<String>() }
    var web by remember { mutableStateOf<WebView?>(null) }
    var loading by remember { mutableStateOf(true) }
    var trying by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    fun tryIt() {
        val w = web ?: return
        trying = true
        scope.launch {
            w.evaluateJavascript(TRY_IT, null)
            delay(5500)
            w.evaluateJavascript("window.__astryPressed|0") { n ->
                trying = false
                vm.toast = if (errors.isEmpty()) "جرّبت السحب واللمس وضغطت $n من الأزرار، وما ظهر خطأ برمجي" else "ظهرت أخطاء أثناء التجربة. اضغط «أصلحها»."
            }
        }
    }
    val close = { vm.preview = null }
    fun outside(u: Uri) { if (u.scheme == "https" || u.scheme == "http") runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW, u)) } }
    fun failed(s: String) { val t = s.take(300); if (t !in errors && errors.size < 5) errors += t }
    BackHandler(onBack = close)
    Column(Modifier.fillMaxSize().background(Color.Black).clickable(remember { androidx.compose.foundation.interaction.MutableInteractionSource() }, null) {}.systemBarsPadding().imePadding()) {
        Row(Modifier.fillMaxWidth().height(56.dp).padding(horizontal = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            RoundBtn(Icons.Rounded.Close, "إغلاق المعاينة", onClick = close)
            Text(Uri.decode(url.substringAfterLast('/')), Modifier.weight(1f).padding(horizontal = 6.dp), fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (!loading && !trying) RoundBtn(Icons.Outlined.TouchApp, "جرّبها تلقائياً") { tryIt() }
            RoundBtn(Icons.Rounded.Refresh, "إعادة التحميل") { errors.clear(); loading = true; web?.reload() }
            RoundBtn(Icons.Rounded.OpenInBrowser, "فتح في المتصفح") { outside(Uri.parse(url)) }
        }
        // Without the clip a page's background is painted over the bar above it.
        Box(Modifier.weight(1f).fillMaxWidth().clipToBounds()) {
            AndroidView({ c ->
                WebView(c).apply {
                    setBackgroundColor(android.graphics.Color.BLACK)
                    settings.apply {
                        javaScriptEnabled = true; domStorageEnabled = true; mediaPlaybackRequiresUserGesture = false
                        allowFileAccess = false; allowContentAccess = false; setGeolocationEnabled(false)
                    }
                    webChromeClient = object : WebChromeClient() {
                        override fun onConsoleMessage(m: ConsoleMessage): Boolean {
                            if (m.messageLevel() == ConsoleMessage.MessageLevel.ERROR) failed("${m.message()} (سطر ${m.lineNumber()})")
                            return true
                        }
                    }
                    webViewClient = object : WebViewClient() {
                        // Only the previewed file runs here. A link the user taps leaves for the browser; a page can't send them there by itself.
                        override fun shouldOverrideUrlLoading(v: WebView, r: WebResourceRequest): Boolean {
                            if (!r.isForMainFrame || r.url.toString().substringBefore('#') == url) return false
                            if (r.hasGesture()) outside(r.url)
                            return true
                        }
                        override fun onPageFinished(v: WebView, u: String) { loading = false }
                        override fun onReceivedError(v: WebView, r: WebResourceRequest, e: WebResourceError) { if (r.isForMainFrame) { loading = false; vm.toast = "تعذّر فتح الملف. تأكد من الإنترنت وأعد التحميل." } }
                    }
                    loadUrl(url); web = this
                }
            }, Modifier.fillMaxSize(), onRelease = { it.stopLoading(); it.destroy() })
            if (loading) Logo(120.dp, Modifier.align(Alignment.Center), breathing = true)
        }
        if (errors.isNotEmpty()) Row(Modifier.fillMaxWidth().padding(10.dp).background(Card, RoundedCornerShape(20.dp)).padding(start = 16.dp, top = 8.dp, bottom = 8.dp, end = 8.dp), Arrangement.spacedBy(10.dp), Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(if (errors.size == 1) "ظهر خطأ في الصفحة" else "ظهرت ${errors.size} أخطاء في الصفحة", fontSize = 14.sp, fontWeight = FontWeight.Medium)
                Text(errors.first(), color = Dim, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            PillBtn("أصلحها", enabled = !vm.running) { if (vm.send(fixRequest(url, errors.toList()))) close() }
        }
    }
}
