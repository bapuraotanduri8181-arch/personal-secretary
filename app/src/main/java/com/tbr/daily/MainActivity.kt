package com.tbr.daily

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlarmManager
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ShortcutInfo
import android.content.pm.ShortcutManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.graphics.drawable.Icon
import android.media.ExifInterface
import android.net.Uri
import android.provider.MediaStore
import androidx.core.content.FileProvider
import java.io.ByteArrayOutputStream
import java.io.File
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.speech.RecognizerIntent
import android.speech.tts.TextToSpeech
import android.util.Base64
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import org.json.JSONObject
import java.util.Locale

class MainActivity : Activity() {
    private lateinit var web: WebView
    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private var pendingFile: ByteArray? = null
    private var pendingMime: String = "application/octet-stream"

    companion object {
        const val REQ_VOICE = 11
        const val REQ_SAVE = 12
        const val REQ_PERM = 13
        const val REQ_CAM = 14
        const val REQ_GAL = 15
    }
    private var scanKey = ""
    private var camUri: Uri? = null

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Alarms.ensureChannel(this)
        web = WebView(this)
        web.settings.javaScriptEnabled = true
        web.settings.domStorageEnabled = true
        web.settings.allowFileAccess = true
        web.webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView?, url: String?) { handleOpenDay(intent) }
        }
        web.webChromeClient = WebChromeClient()
        web.addJavascriptInterface(Bridge(), "Android")
        setContentView(web)
        web.loadUrl("file:///android_asset/index.html")

        tts = TextToSpeech(this) { s -> ttsReady = s == TextToSpeech.SUCCESS }

        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), REQ_PERM)
        }
        Alarms.restore(this)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleOpenDay(intent)
    }

    private fun handleOpenDay(i: Intent?) {
        val d = i?.getStringExtra("openDay") ?: return
        i.removeExtra("openDay")
        web.evaluateJavascript("window.tbrOpenDay && window.tbrOpenDay(${JSONObject.quote(d)})", null)
    }

    private fun js(code: String) = runOnUiThread { web.evaluateJavascript(code, null) }

    inner class Bridge {
        @JavascriptInterface fun load(): String = Alarms.prefs(this@MainActivity).getString("tasks", "[]") ?: "[]"

        @JavascriptInterface fun save(json: String) {
            Alarms.prefs(this@MainActivity).edit().putString("tasks", json).apply()
        }

        @JavascriptInterface fun getPref(k: String): String = Alarms.prefs(this@MainActivity).getString("p_" + k, "") ?: ""

        @JavascriptInterface fun setPref(k: String, v: String) {
            val ed = Alarms.prefs(this@MainActivity).edit()
            ed.putString("p_" + k, v)
            if (k == "plan_title" || k == "plan_text") ed.putString(k, v)
            ed.apply()
        }

        @JavascriptInterface fun testAlarm(json: String) = Alarms.test(this@MainActivity, json)

        @JavascriptInterface fun canPin(): Boolean =
            getSystemService(ShortcutManager::class.java)?.isRequestPinShortcutSupported == true

        @JavascriptInterface fun pinShortcut(name: String) = runOnUiThread {
            try {
                val sm = getSystemService(ShortcutManager::class.java)
                val info = ShortcutInfo.Builder(this@MainActivity, "home_" + System.currentTimeMillis())
                    .setShortLabel(name.take(25).ifBlank { "TBR's Day" })
                    .setLongLabel(name.ifBlank { "TBR's Day" })
                    .setIcon(Icon.createWithResource(this@MainActivity, R.mipmap.ic_launcher))
                    .setIntent(Intent(this@MainActivity, MainActivity::class.java).setAction(Intent.ACTION_MAIN))
                    .build()
                sm.requestPinShortcut(info, null)
            } catch (e: Exception) {
                Toast.makeText(this@MainActivity, "This phone does not allow adding icons", Toast.LENGTH_LONG).show()
            }
        }

        @JavascriptInterface fun scanPhoto(source: String, key: String) = runOnUiThread {
            scanKey = key
            try {
                if (source == "camera") {
                    val dir = File(cacheDir, "scan").apply { mkdirs() }
                    val f = File(dir, "scan.jpg")
                    val uri = FileProvider.getUriForFile(this@MainActivity, "$packageName.files", f)
                    camUri = uri
                    val i = Intent(MediaStore.ACTION_IMAGE_CAPTURE).putExtra(MediaStore.EXTRA_OUTPUT, uri)
                        .addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION or Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    startActivityForResult(i, REQ_CAM)
                } else {
                    startActivityForResult(Intent(Intent.ACTION_GET_CONTENT).setType("image/*").addCategory(Intent.CATEGORY_OPENABLE), REQ_GAL)
                }
            } catch (e: Exception) {
                js("window.onScanError && window.onScanError(${JSONObject.quote("Camera or gallery could not be opened.")})")
            }
        }

        @JavascriptInterface fun syncAlarms(json: String) = Alarms.sync(this@MainActivity, json)

        @JavascriptInterface fun exactAllowed(): Boolean {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return true
            return getSystemService(AlarmManager::class.java).canScheduleExactAlarms()
        }

        @JavascriptInterface fun openAlarmSettings() {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) runOnUiThread {
                try { startActivity(Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, Uri.parse("package:$packageName"))) }
                catch (e: Exception) { }
            }
        }

        @JavascriptInterface fun speak(text: String) = runOnUiThread {
            val t = tts ?: return@runOnUiThread
            if (!ttsReady) return@runOnUiThread
            val telugu = text.any { it in 'ఀ'..'౿' }
            t.language = if (telugu) Locale("te", "IN") else Locale("en", "IN")
            t.speak(text, TextToSpeech.QUEUE_FLUSH, null, "tbr")
        }

        @JavascriptInterface fun listen(lang: String) = runOnUiThread {
            val i = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                .putExtra(RecognizerIntent.EXTRA_LANGUAGE, lang)
                .putExtra(RecognizerIntent.EXTRA_PROMPT, if (lang.startsWith("te")) "పని చెప్పండి" else "Say the work")
            try { startActivityForResult(i, REQ_VOICE) }
            catch (e: ActivityNotFoundException) {
                Toast.makeText(this@MainActivity, "Voice input is not available on this phone", Toast.LENGTH_LONG).show()
                js("window.onVoiceEnd && window.onVoiceEnd()")
            }
        }

        @JavascriptInterface fun saveFile(name: String, base64: String, mime: String) = runOnUiThread {
            pendingFile = Base64.decode(base64, Base64.DEFAULT)
            pendingMime = mime
            val i = Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                .setType(mime).putExtra(Intent.EXTRA_TITLE, name)
            try { startActivityForResult(i, REQ_SAVE) }
            catch (e: Exception) { js("window.onSaved && window.onSaved(false)") }
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        when (requestCode) {
            REQ_VOICE -> {
                val text = data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()
                if (resultCode == RESULT_OK && text != null) js("window.onVoice && window.onVoice(${JSONObject.quote(text)})")
                js("window.onVoiceEnd && window.onVoiceEnd()")
            }
            REQ_CAM, REQ_GAL -> {
                val uri = if (requestCode == REQ_CAM) camUri else data?.data
                if (resultCode != RESULT_OK || uri == null) { js("window.onScanCancel && window.onScanCancel()"); return }
                Thread {
                    try {
                        val jpeg = loadJpeg(uri)
                        val out = Gemini.readList(scanKey, jpeg)
                        js("window.onScan && window.onScan(${JSONObject.quote(out)})")
                    } catch (e: Exception) {
                        js("window.onScanError && window.onScanError(${JSONObject.quote(e.message ?: "Something went wrong")})")
                    }
                }.start()
            }
            REQ_SAVE -> {
                val uri = data?.data
                val bytes = pendingFile
                pendingFile = null
                if (resultCode != RESULT_OK || uri == null || bytes == null) { js("window.onSaved && window.onSaved(null)"); return }
                try {
                    contentResolver.openOutputStream(uri)?.use { it.write(bytes) }
                    js("window.onSaved && window.onSaved(true)")
                    val view = Intent(Intent.ACTION_VIEW).setDataAndType(uri, pendingMime)
                        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    try { startActivity(Intent.createChooser(view, "Open report")) } catch (e: Exception) { }
                } catch (e: Exception) {
                    js("window.onSaved && window.onSaved(false)")
                }
            }
        }
    }

    /** Reads the photo, turns it upright and shrinks it so it uploads quickly. */
    private fun loadJpeg(uri: Uri): ByteArray {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / sample > 2200) sample *= 2
        var bmp = contentResolver.openInputStream(uri)?.use {
            BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample })
        } ?: throw Exception("Could not open the photo.")
        val rot = try {
            contentResolver.openInputStream(uri)?.use {
                when (ExifInterface(it).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)) {
                    ExifInterface.ORIENTATION_ROTATE_90 -> 90f
                    ExifInterface.ORIENTATION_ROTATE_180 -> 180f
                    ExifInterface.ORIENTATION_ROTATE_270 -> 270f
                    else -> 0f
                }
            } ?: 0f
        } catch (e: Exception) { 0f }
        if (rot != 0f) bmp = Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, Matrix().apply { postRotate(rot) }, true)
        val maxSide = 1800f
        val scale = maxSide / maxOf(bmp.width, bmp.height)
        if (scale < 1f) bmp = Bitmap.createScaledBitmap(bmp, (bmp.width * scale).toInt(), (bmp.height * scale).toInt(), true)
        val bos = ByteArrayOutputStream()
        bmp.compress(Bitmap.CompressFormat.JPEG, 85, bos)
        return bos.toByteArray()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (web.canGoBack()) web.goBack() else super.onBackPressed()
    }

    override fun onDestroy() {
        tts?.shutdown()
        super.onDestroy()
    }
}
