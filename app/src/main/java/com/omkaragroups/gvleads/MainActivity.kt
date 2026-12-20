package com.omkaragroups.gvleads

import android.annotation.SuppressLint
import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.ContentValues
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import android.speech.RecognizerIntent
import android.speech.tts.TextToSpeech
import android.util.Base64
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import org.json.JSONObject
import java.io.File
import java.util.Locale

class MainActivity : Activity() {
    private lateinit var web: WebView
    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private val dataFile by lazy { File(filesDir, "leads.json") }
    private val prefs by lazy { getSharedPreferences("gv", MODE_PRIVATE) }

    companion object { const val REQ_VOICE = 11 }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        web = WebView(this)
        web.settings.javaScriptEnabled = true
        web.settings.domStorageEnabled = true
        web.settings.allowFileAccess = true
        web.settings.mediaPlaybackRequiresUserGesture = false
        web.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, req: WebResourceRequest): Boolean {
                val u = req.url.toString()
                if (u.startsWith("file:///android_asset/")) return false
                openOutside(req.url)
                return true
            }
        }
        web.webChromeClient = WebChromeClient()
        web.addJavascriptInterface(Bridge(), "GVAndroid")
        setContentView(web)
        web.loadUrl("file:///android_asset/index.html")
        tts = TextToSpeech(this) { s -> ttsReady = s == TextToSpeech.SUCCESS }
    }

    private fun openOutside(uri: Uri) = runOnUiThread {
        val i = if (uri.scheme == "tel") Intent(Intent.ACTION_DIAL, uri) else Intent(Intent.ACTION_VIEW, uri)
        try { startActivity(i) } catch (e: ActivityNotFoundException) {
            Toast.makeText(this, "ఈ లింక్ తెరవడానికి యాప్ లేదు", Toast.LENGTH_LONG).show()
        }
    }

    private fun js(code: String) = runOnUiThread { web.evaluateJavascript(code, null) }

    inner class Bridge {
        @JavascriptInterface fun load(): String = if (dataFile.exists()) dataFile.readText() else "{}"

        @JavascriptInterface fun save(json: String) {
            val tmp = File(filesDir, "leads.tmp")
            tmp.writeText(json)
            tmp.renameTo(dataFile)
        }

        @JavascriptInterface fun share(text: String) = runOnUiThread {
            val i = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text)
            startActivity(Intent.createChooser(i, "బ్యాకప్ పంపు"))
        }

        @JavascriptInterface fun shareWa(phone: String, text: String, imgs: String): String {
            openOutside(Uri.parse("https://wa.me/$phone?text=" + Uri.encode(text)))
            return "ok"
        }

        @JavascriptInterface fun saveFile(name: String, mime: String, b64: String): String {
            if (Build.VERSION.SDK_INT < 29) return "no"
            return try {
                val v = ContentValues().apply {
                    put(MediaStore.Downloads.DISPLAY_NAME, name)
                    put(MediaStore.Downloads.MIME_TYPE, mime)
                    put(MediaStore.Downloads.RELATIVE_PATH, "Download/GreenValley")
                }
                val uri = contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, v) ?: return "no"
                contentResolver.openOutputStream(uri)?.use { it.write(Base64.decode(b64, Base64.DEFAULT)) }
                "ok"
            } catch (e: Exception) { "no" }
        }

        @JavascriptInterface fun hasKey(): Boolean = !prefs.getString("gemini", "").isNullOrBlank()

        @JavascriptInterface fun setKey(k: String) { prefs.edit().putString("gemini", k.trim()).apply() }

        @JavascriptInterface fun aiAsk(id: String, prompt: String) {
            val key = prefs.getString("gemini", "") ?: ""
            Thread {
                try {
                    val out = Gemini.ask(key, prompt)
                    js("window.__gvAi&&window.__gvAi(${JSONObject.quote(id)},true,${JSONObject.quote(out)})")
                } catch (e: Exception) {
                    js("window.__gvAi&&window.__gvAi(${JSONObject.quote(id)},false,${JSONObject.quote(e.message ?: "AI error")})")
                }
            }.start()
        }

        @JavascriptInterface fun speak(text: String) = runOnUiThread {
            val t = tts ?: return@runOnUiThread
            if (!ttsReady) return@runOnUiThread
            val telugu = text.any { it in 'ఀ'..'౿' }
            t.language = if (telugu) Locale("te", "IN") else Locale("en", "IN")
            t.speak(text, TextToSpeech.QUEUE_FLUSH, null, "gv")
        }

        @JavascriptInterface fun stopSpeak() = runOnUiThread { tts?.stop() }

        @JavascriptInterface fun listen(lang: String) = runOnUiThread {
            val i = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                .putExtra(RecognizerIntent.EXTRA_LANGUAGE, lang)
                .putExtra(RecognizerIntent.EXTRA_PROMPT, "మాట్లాడండి")
            try { startActivityForResult(i, REQ_VOICE) }
            catch (e: ActivityNotFoundException) {
                Toast.makeText(this@MainActivity, "ఈ ఫోన్‌లో వాయిస్ ఇన్‌పుట్ లేదు", Toast.LENGTH_LONG).show()
                js("window.__gvVoiceEnd&&window.__gvVoiceEnd()")
            }
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQ_VOICE) {
            val text = data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()
            if (resultCode == RESULT_OK && text != null) js("window.__gvVoice&&window.__gvVoice(${JSONObject.quote(text)})")
            js("window.__gvVoiceEnd&&window.__gvVoiceEnd()")
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        web.evaluateJavascript("(function(){var d=document.querySelector('dialog[open]');if(d){d.close();return 1}return 0})()") { r ->
            if (r != "1") super.onBackPressed()
        }
    }

    override fun onDestroy() {
        tts?.shutdown()
        super.onDestroy()
    }
}
