package com.astry.code.ui

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.astry.code.AppVm
import java.util.Locale

/** Speech to text with the phone's own recognizer. Main thread only. */
class Dictation(private val ctx: Context, private val onText: (String, Boolean) -> Unit, private val onError: (String?) -> Unit) {
    var listening by mutableStateOf(false); private set
    private var rec: SpeechRecognizer? = null

    fun start() {
        if (listening) return
        if (!SpeechRecognizer.isRecognitionAvailable(ctx)) { onError("لا توجد خدمة تعرّف على الكلام في هذا الهاتف. ثبّت أو فعّل تطبيق Google."); return }
        listening = true
        rec = (rec ?: SpeechRecognizer.createSpeechRecognizer(ctx)).apply {
            setRecognitionListener(object : RecognitionListener {
                private fun best(b: Bundle?) = b?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull().orEmpty()
                override fun onPartialResults(b: Bundle?) { best(b).takeIf { it.isNotEmpty() }?.let { onText(it, false) } }
                override fun onResults(b: Bundle?) { listening = false; onText(best(b), true) }
                override fun onError(e: Int) {
                    if (!listening) return
                    listening = false
                    onError(
                        when (e) {
                            SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> null
                            SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> "التعرّف على الكلام يحتاج اتصالاً بالإنترنت."
                            SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "اسمح للتطبيق باستخدام الميكروفون."
                            else -> "تعذّر التعرّف على الكلام. حاول مرة أخرى. ($e)"
                        },
                    )
                }
                override fun onReadyForSpeech(p: Bundle?) = Unit
                override fun onBeginningOfSpeech() = Unit
                override fun onRmsChanged(v: Float) = Unit
                override fun onBufferReceived(b: ByteArray?) = Unit
                override fun onEndOfSpeech() = Unit
                override fun onEvent(t: Int, p: Bundle?) = Unit
            })
            startListening(
                Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                    .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                    .putExtra(RecognizerIntent.EXTRA_LANGUAGE, Locale.getDefault().let { if (it.language == "ar") it.toLanguageTag() else "ar-SA" }),
            )
        }
    }

    fun stop() { rec?.stopListening() }
    fun release() { listening = false; rec?.destroy(); rec = null }
}

@Composable
fun rememberDictation(onText: (String, Boolean) -> Unit, onError: (String?) -> Unit): Dictation {
    val ctx = LocalContext.current
    val d = remember { Dictation(ctx, onText, onError) }
    DisposableEffect(d) { onDispose { d.release() } }
    return d
}

/** Runs [action] once the microphone permission is granted. */
@Composable
fun rememberMic(onDenied: () -> Unit, action: () -> Unit): () -> Unit {
    val ctx = LocalContext.current
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { if (it) action() else onDenied() }
    return { if (ctx.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) action() else ask.launch(Manifest.permission.RECORD_AUDIO) }
}

fun speakable(md: String): String = parseMarkdown(md).joinToString("\n") {
    when (it) {
        is Block.Para -> inline(it.text).text
        is Block.Head -> inline(it.text).text
        is Block.Item -> inline(it.text).text
        is Block.Quote -> inline(it.text).text
        is Block.Table -> it.rows.joinToString("\n") { r -> r.joinToString("، ") }
        is Block.Code -> "الكود معروض في المحادثة."
        Block.Rule -> ""
    }
}

/** Hands-free conversation: listen, send, speak the reply, listen again. */
@Composable
fun VoiceMode(vm: AppVm, onClose: () -> Unit) {
    val ctx = LocalContext.current
    var heard by remember { mutableStateOf("") }
    var note by remember { mutableStateOf<String?>(null) }
    var waiting by remember { mutableStateOf(false) }
    var speaking by remember { mutableStateOf(false) }
    var tts by remember { mutableStateOf<TextToSpeech?>(null) }
    val rec = rememberDictation(
        onText = { t, done ->
            heard = t
            if (done) { if (t.isBlank()) note = "لم أسمع شيئاً. اضغط على الشعار وتكلم." else if (vm.send(t)) waiting = true else onClose() }
        },
        onError = { note = it ?: "لم أسمع شيئاً. اضغط على الشعار وتكلم." },
    )
    val listen = { note = null; heard = ""; tts?.stop(); speaking = false; rec.start() }
    val close = { tts?.stop(); onClose() }
    DisposableEffect(Unit) {
        var engine: TextToSpeech? = null
        engine = TextToSpeech(ctx) { if (it == TextToSpeech.SUCCESS) tts = engine else note = "لا يوجد محرك نطق في هذا الهاتف. ستظهر الردود مكتوبة." }
        engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            private fun end(id: String?) { if (id == "last") android.os.Handler(android.os.Looper.getMainLooper()).post { if (speaking) { speaking = false; listen() } } }
            override fun onStart(id: String?) = Unit
            override fun onDone(id: String?) = end(id)
            @Deprecated("Deprecated in Java") override fun onError(id: String?) = end(id)
        })
        listen()
        onDispose { engine.shutdown() }
    }
    LaunchedEffect(vm.running) {
        if (vm.running || !waiting) return@LaunchedEffect
        waiting = false
        val m = vm.messages.lastOrNull { it.role == "assistant" }
        if (m?.error != null) note = m.error
        val t = tts
        val text = m?.content?.let(::speakable).orEmpty()
        if (t == null || text.isBlank()) return@LaunchedEffect
        val lang = if (text.any { it in '\u0600'..'\u06FF' }) Locale("ar") else Locale.US
        if (t.setLanguage(lang) < TextToSpeech.LANG_AVAILABLE) { note = "صوت هذه اللغة غير مثبت. نزّله من إعدادات تحويل النص إلى كلام."; return@LaunchedEffect }
        speaking = true
        val parts = text.chunked(TextToSpeech.getMaxSpeechInputLength() - 100)
        parts.forEachIndexed { i, p -> t.speak(p, if (i == 0) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD, null, if (i == parts.size - 1) "last" else "p$i") }
    }
    BackHandler(onBack = close)
    Column(Modifier.fillMaxSize().background(Color.Black).systemBarsPadding().padding(24.dp), Arrangement.Center, Alignment.CenterHorizontally) {
        Spacer(Modifier.weight(1f))
        Logo(220.dp, Modifier.clickable(remember { MutableInteractionSource() }, null, onClickLabel = "تكلم") { if (rec.listening) rec.stop() else if (!vm.running) listen() }, breathing = rec.listening || vm.running || speaking)
        Text(if (rec.listening) "أسمعك…" else if (vm.running) "\u200F${vm.agent.name} يفكر…" else if (speaking) "\u200F${vm.agent.name} يتكلم" else "اضغط على الشعار وتكلم", Modifier.padding(top = 24.dp), fontSize = 20.sp, fontWeight = FontWeight.Medium)
        Text(note ?: heard, Modifier.padding(top = 10.dp).heightIn(min = 56.dp), color = Dim, textAlign = TextAlign.Center, maxLines = 4)
        Spacer(Modifier.weight(1f))
        RoundBtn(Icons.Rounded.Close, "إنهاء المحادثة الصوتية", bg = CardHigh, size = 64.dp, onClick = close)
        Spacer(Modifier.height(24.dp))
    }
}
