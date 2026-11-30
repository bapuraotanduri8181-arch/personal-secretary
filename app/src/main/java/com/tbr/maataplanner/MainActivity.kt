package com.tbr.maataplanner

import android.Manifest
import android.app.*
import android.content.*
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.graphics.drawable.Icon
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.net.Uri
import android.os.*
import android.provider.Settings
import android.speech.*
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.text.InputType
import android.view.View
import android.widget.*
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.*

const val MINUTES_BEFORE = 5          // ఎన్ని నిమిషాల ముందు చెప్పాలి
const val AUTO_OFF_MINUTES = 10       // ఎంతసేపు మాట్లాడకపోతే మైక్ ఆఫ్
const val DEFAULT_GEMINI = "gemini-flash-latest"
const val DEFAULT_CLAUDE = "claude-sonnet-5-5"

// ---------- ఫోన్‌లో సేవ్: పనులు + keys ----------
object Store {
    private fun p(c: Context) = c.getSharedPreferences("mp", 0)
    fun load(c: Context): JSONArray = try {
        JSONArray(p(c).getString("tasks", "[]"))
    } catch (e: Exception) { JSONArray() }
    fun save(c: Context, a: JSONArray) = p(c).edit().putString("tasks", a.toString()).apply()
    fun audioFile(c: Context, t: JSONObject): File =
        File(c.filesDir, "a_" + (t.optString("id") + t.optString("speak") + voice(c)).hashCode() + ".mp3")

    fun get(c: Context, k: String, def: String = "") = p(c).getString(k, def)?.trim() ?: def
    fun put(c: Context, k: String, v: String) = p(c).edit().putString(k, v.trim()).apply()
    fun aiKey(c: Context) = get(c, "ai_key")
    fun isClaude(c: Context) = aiKey(c).startsWith("sk-ant")
    fun model(c: Context) = get(c, "ai_model").ifBlank { if (isClaude(c)) DEFAULT_CLAUDE else DEFAULT_GEMINI }
    fun elevenKey(c: Context) = get(c, "eleven_key")
    fun voice(c: Context) = get(c, "eleven_voice")
}

// ---------- Claude మరియు ElevenLabs ----------
object Api {
    fun askAi(c: Context, now: String, tasks: JSONArray, speech: String): JSONObject {
        if (Store.aiKey(c).isBlank()) throw Exception("Settings లో Gemini key పెట్టండి")
        val system = """
You are the personal secretary of TBR (Mr. Bapurao), a businessman in Telangana. Current date-time in India: $now.
You get TBR's current task list and the new words he just spoke or typed (Telugu, Hindi or English, often mixed).
If the words give schedule details (time, place, work, people), add tasks. If he corrects something ("not X, Y"), change that task.
If he says a task is cancelled or done, remove it.
If the words are NOT about his schedule, keep the list unchanged and give an empty reply.
"Repu" / tomorrow = the day after the current date. "Ivala" / today = current date. A time with no day = the next time it comes.
If he gives a time range like "9:30 to 10", use the start time.
Answer ONLY with JSON, nothing else:
{"tasks":[{"id":"t1","time":"YYYY-MM-DDTHH:MM","title":"short title in Telugu script","speak":"what the secretary says 5 minutes before"}],"reply":"short English confirmation, or empty"}
The "speak" line: polite, warm English from a professional female secretary, 1-2 short sentences, addressing him as "sir".
Example: "Good morning sir, your bank meeting is at 11. It's time to leave."
Use "Good morning/afternoon/evening" to match the time. Mention the people and place in the task.
The "reply": e.g. "Okay sir, I've set 3 reminders for tomorrow."
Always return the FULL updated task list. Keep old ids for old tasks. Drop tasks whose time has already passed.
""".trimIndent()
        val user = "Current tasks: $tasks\n\nTBR said: $speech"
        val out = if (Store.isClaude(c)) claude(c, system, user) else geminiWithFallback(c, system, user)
        return JSONObject(out.substring(out.indexOf('{'), out.lastIndexOf('}') + 1))
    }


    private fun post(url: String, headers: Map<String, String>, body: JSONObject): Pair<Int, String> {
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.connectTimeout = 20000
        conn.readTimeout = 90000
        conn.requestMethod = "POST"
        conn.doOutput = true
        conn.setRequestProperty("content-type", "application/json")
        for ((k, v) in headers) conn.setRequestProperty(k, v)
        conn.outputStream.use { it.write(body.toString().toByteArray()) }
        val code = conn.responseCode
        val text = ((if (code < 300) conn.inputStream else conn.errorStream)?.bufferedReader()?.readText()) ?: ""
        return Pair(code, text)
    }

    private fun claude(c: Context, system: String, user: String): String {
        val body = JSONObject()
            .put("model", Store.model(c))
            .put("max_tokens", 4000)
            .put("system", system)
            .put("messages", JSONArray().put(JSONObject().put("role", "user").put("content", user)))
        val (code, text) = post("https://api.anthropic.com/v1/messages",
            mapOf("x-api-key" to Store.aiKey(c), "anthropic-version" to "2023-06-01"), body)
        if (code >= 300) throw Exception("Claude $code: " + text.take(200))
        val content = JSONObject(text).getJSONArray("content")
        var out = ""
        for (k in 0 until content.length()) {
            val part = content.getJSONObject(k)
            if (part.optString("type") == "text") out += part.optString("text")
        }
        return out
    }

    class GeminiError(val code: Int, msg: String) : Exception(msg)

    /** రద్దీ (503/429/500) వస్తే మళ్ళీ ప్రయత్నిస్తుంది, తర్వాత వేరే మోడల్‌కి మారుతుంది */
    private fun geminiWithFallback(c: Context, system: String, user: String): String {
        val models = linkedSetOf(Store.model(c), "gemini-flash-latest", "gemini-flash-lite-latest", "gemini-2.5-flash", "gemini-2.5-flash-lite")
        var last: Exception? = null
        for (m in models) {
            for (attempt in 0 until 2) {
                try {
                    return gemini(c, system, user, m, m == Store.model(c))
                } catch (e: GeminiError) {
                    last = e
                    if (e.code == 404 || e.code == 400 && attempt == 0 && e.message?.contains("model") == true) break
                    if (e.code == 401 || e.code == 403) throw Exception("Gemini key తప్పు (${e.code}). Settings లో సరిచూడండి")
                    if (e.code == 503 || e.code == 429 || e.code >= 500) { Thread.sleep(2500L * (attempt + 1)); continue }
                    throw e
                }
            }
        }
        throw Exception("Google సర్వర్ బిజీగా ఉంది, 1-2 నిమిషాల తర్వాత మళ్ళీ పంపండి. (" + (last?.message ?: "").take(80) + ")")
    }

    private fun gemini(c: Context, system: String, user: String, model: String, retry: Boolean): String {
        val body = JSONObject()
            .put("systemInstruction", JSONObject().put("parts", JSONArray().put(JSONObject().put("text", system))))
            .put("contents", JSONArray().put(JSONObject().put("role", "user")
                .put("parts", JSONArray().put(JSONObject().put("text", user)))))
            .put("generationConfig", JSONObject().put("responseMimeType", "application/json"))
        val (code, text) = post("https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent",
            mapOf("x-goog-api-key" to Store.aiKey(c)), body)
        if (code == 404 && retry) {
            // మోడల్ పేరు మారితే, అందుబాటులో ఉన్న Flash మోడల్ ఆటోమేటిక్‌గా వెతుకుతుంది
            val m = findFlashModel(c) ?: throw GeminiError(404, "Gemini 404: model దొరకలేదు")
            Store.put(c, "ai_model", m)
            return gemini(c, system, user, m, false)
        }
        if (code >= 300) throw GeminiError(code, "Gemini $code: " + text.take(200))
        val parts = JSONObject(text).getJSONArray("candidates").getJSONObject(0)
            .getJSONObject("content").getJSONArray("parts")
        var out = ""
        for (k in 0 until parts.length()) {
            val p = parts.getJSONObject(k)
            if (!p.optBoolean("thought")) out += p.optString("text")
        }
        return out
    }

    private fun findFlashModel(c: Context): String? = try {
        val conn = URL("https://generativelanguage.googleapis.com/v1beta/models?pageSize=200")
            .openConnection() as HttpURLConnection
        conn.setRequestProperty("x-goog-api-key", Store.aiKey(c))
        val arr = JSONObject(conn.inputStream.bufferedReader().readText()).getJSONArray("models")
        val names = (0 until arr.length()).map { arr.getJSONObject(it) }
            .filter { m -> val a = m.optJSONArray("supportedGenerationMethods")
                a != null && (0 until a.length()).any { a.getString(it) == "generateContent" } }
            .map { it.getString("name").removePrefix("models/") }
            .filter { it.contains("flash") && !it.contains("lite") && !it.contains("tts") &&
                      !it.contains("image") && !it.contains("live") && !it.contains("audio") && !it.contains("preview") }
        names.sortedDescending().firstOrNull()
    } catch (e: Exception) { null }

    /** ElevenLabs తో mp3 తయారు. పనిచేయకపోతే null, లేకపోతే "" (సక్సెస్) లేదా error message. */
    fun eleven(c: Context, text: String, file: File): String? = try {
        if (Store.elevenKey(c).isBlank() || Store.voice(c).isBlank()) "ElevenLabs key / Voice ID లేదు"
        else {
            val body = JSONObject().put("text", text).put("model_id", "eleven_multilingual_v2")
            val conn = URL("https://api.elevenlabs.io/v1/text-to-speech/" + Store.voice(c))
                .openConnection() as HttpURLConnection
            conn.connectTimeout = 20000
            conn.readTimeout = 60000
            conn.requestMethod = "POST"
            conn.doOutput = true
            conn.setRequestProperty("xi-api-key", Store.elevenKey(c))
            conn.setRequestProperty("Content-Type", "application/json")
            conn.setRequestProperty("Accept", "audio/mpeg")
            conn.outputStream.use { it.write(body.toString().toByteArray()) }
            val code = conn.responseCode
            if (code >= 300) "ElevenLabs $code: " + (conn.errorStream?.bufferedReader()?.readText() ?: "").take(150)
            else { conn.inputStream.use { i -> file.outputStream().use { i.copyTo(it) } }; "" }
        }
    } catch (e: Exception) { "ElevenLabs: " + e.message }
}

// ---------- అలారాలు (5 నిమిషాల ముందు) ----------
object Scheduler {
    private val fmt = SimpleDateFormat("yyyy-MM-dd'T'HH:mm", Locale.US)

    private fun pi(c: Context, id: String): PendingIntent =
        PendingIntent.getBroadcast(c, id.hashCode(),
            Intent(c, ReminderReceiver::class.java).putExtra("id", id),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)

    fun rescheduleAll(c: Context, old: JSONArray, tasks: JSONArray) {
        val am = c.getSystemService(AlarmManager::class.java)
        for (i in 0 until old.length()) am.cancel(pi(c, old.getJSONObject(i).optString("id")))
        val now = System.currentTimeMillis()
        for (i in 0 until tasks.length()) {
            val t = tasks.getJSONObject(i)
            val at = try { fmt.parse(t.getString("time"))!!.time - MINUTES_BEFORE * 60_000L } catch (e: Exception) { continue }
            if (at <= now) continue
            val p = pi(c, t.getString("id"))
            if (Build.VERSION.SDK_INT >= 31 && !am.canScheduleExactAlarms())
                am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, p)
            else
                am.setAlarmClock(AlarmManager.AlarmClockInfo(at, p), p)
        }
    }
}

class ReminderReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        if (i.action == Intent.ACTION_BOOT_COMPLETED) {
            Scheduler.rescheduleAll(c, JSONArray(), Store.load(c)); return
        }
        c.startForegroundService(Intent(c, SpeakService::class.java).putExtra("id", i.getStringExtra("id")))
    }
}

// ---------- టైమ్ రాగానే పైకి చెప్పడం ----------
class SpeakService : Service(), TextToSpeech.OnInitListener {
    private var tts: TextToSpeech? = null
    private var text = ""
    override fun onBind(i: Intent?): IBinder? = null

    override fun onStartCommand(i: Intent?, flags: Int, startId: Int): Int {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel("remind", "Reminders", NotificationManager.IMPORTANCE_HIGH))
        val id = i?.getStringExtra("id")
        val all = Store.load(this)
        val task = (0 until all.length()).map { all.getJSONObject(it) }.firstOrNull { it.optString("id") == id }
        val n = Notification.Builder(this, "remind")
            .setContentTitle("Personal Secretary")
            .setContentText(task?.optString("speak") ?: "Reminder")
            .setSmallIcon(android.R.drawable.ic_lock_idle_alarm).build()
        if (Build.VERSION.SDK_INT >= 29) startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
        else startForeground(1, n)
        if (task == null) { stopSelf(); return START_NOT_STICKY }
        text = task.optString("speak").ifBlank { task.optString("title") }
        // పోస్ట్ చేసిన నోటిఫికేషన్ (సర్వీస్ ఆగినా కనిపించేలా)
        nm.notify(id.hashCode(), Notification.Builder(this, "remind")
            .setContentTitle(task.optString("title"))
            .setContentText(text)
            .setSmallIcon(android.R.drawable.ic_lock_idle_alarm).build())
        val f = Store.audioFile(this, task)
        if (f.exists() && f.length() > 1000) {
            try {
                val mp = MediaPlayer()
                mp.setAudioAttributes(AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ALARM)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
                mp.setDataSource(f.path)
                mp.prepare()
                mp.setOnCompletionListener { it.release(); stopSelf() }
                mp.setOnErrorListener { mp2, _, _ -> mp2.release(); fallbackTts(); true }
                mp.start()
            } catch (e: Exception) { fallbackTts() }
        } else fallbackTts()
        return START_NOT_STICKY
    }

    private fun fallbackTts() { tts = TextToSpeech(this, this) }

    override fun onInit(status: Int) {
        if (status != TextToSpeech.SUCCESS) { stopSelf(); return }
        tts?.setLanguage(Locale("en", "IN"))
        tts?.setAudioAttributes(AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_ALARM)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
        tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(u: String?) {}
            override fun onDone(u: String?) { stopSelf() }
            @Deprecated("Deprecated in Java") override fun onError(u: String?) { stopSelf() }
        })
        tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "r")
    }

    override fun onDestroy() { tts?.shutdown(); super.onDestroy() }
}

// ---------- మాట / టైప్ చేసిన దాన్ని Claude కి పంపడం (స్క్రీన్, సర్వీస్ రెండూ వాడతాయి) ----------
object Brain {
    @Volatile var lastText = ""

    /** ఫలితం: Claude reply (ఖాళీ కావచ్చు). Background thread లో పిలవాలి. */
    fun process(c: Context, said: String): String {
        val old = Store.load(c)
        val now = SimpleDateFormat("yyyy-MM-dd HH:mm EEEE", Locale.US).format(Date())
        val res = Api.askAi(c, now, old, said)
        val tasks = res.optJSONArray("tasks") ?: old
        Store.save(c, tasks)
        Scheduler.rescheduleAll(c, old, tasks)
        // ప్రతి పనికి వాయిస్ ముందే తయారు చేసి పెట్టుకోవడం
        Thread {
            for (k in 0 until tasks.length()) {
                val t = tasks.getJSONObject(k)
                val f = Store.audioFile(c, t)
                if (!f.exists()) Api.eleven(c, t.optString("speak"), f)
            }
        }.start()
        return res.optString("reply")
    }

    /** reply ని ElevenLabs తో చెప్పడం; లేకపోతే ఫోన్ వాయిస్. main thread లో onDone. */
    fun say(c: Context, reply: String, onDone: () -> Unit) {
        val main = Handler(Looper.getMainLooper())
        Thread {
            val f = File(c.cacheDir, "reply_" + System.currentTimeMillis() + ".mp3")
            val err = Api.eleven(c, reply, f)
            main.post {
                if (err == "") {
                    try {
                        MediaPlayer().apply {
                            setDataSource(f.path); prepare()
                            setOnCompletionListener { it.release(); f.delete(); onDone() }
                            start()
                        }
                    } catch (e: Exception) { onDone() }
                } else {
                    var t: TextToSpeech? = null
                    t = TextToSpeech(c) { st ->
                        if (st == TextToSpeech.SUCCESS) {
                            t?.setLanguage(Locale("en", "IN"))
                            t?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                                override fun onStart(u: String?) {}
                                override fun onDone(u: String?) { main.post { t?.shutdown(); onDone() } }
                                @Deprecated("Deprecated in Java") override fun onError(u: String?) { main.post { t?.shutdown(); onDone() } }
                            })
                            t?.speak(reply, TextToSpeech.QUEUE_FLUSH, null, "reply")
                        } else onDone()
                    }
                }
            }
        }.start()
    }
}

// ---------- బ్యాక్‌గ్రౌండ్‌లో వినే సర్వీస్ (స్క్రీన్ ఆఫ్ అయినా) ----------
class ListenService : Service() {
    companion object {
        @Volatile var running = false
    }
    private var recognizer: SpeechRecognizer? = null
    private var busy = false
    private var preferOffline = true
    private var lastHeard = 0L
    private val main = Handler(Looper.getMainLooper())

    override fun onBind(i: Intent?): IBinder? = null

    override fun onStartCommand(i: Intent?, flags: Int, startId: Int): Int {
        if (i?.action == "STOP") { stopSelf(); return START_NOT_STICKY }
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel("listen", "Listening", NotificationManager.IMPORTANCE_LOW))
        val stopPi = PendingIntent.getService(this, 2,
            Intent(this, ListenService::class.java).setAction("STOP"), PendingIntent.FLAG_IMMUTABLE)
        val openPi = PendingIntent.getActivity(this, 3,
            Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val n = Notification.Builder(this, "listen")
            .setContentTitle("Personal Secretary వింటోంది")
            .setContentText("$AUTO_OFF_MINUTES నిమిషాలు మాట్లాడకపోతే ఆటోమేటిక్‌గా ఆఫ్")
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentIntent(openPi)
            .setOngoing(true)
            .addAction(Notification.Action.Builder(
                Icon.createWithResource(this, android.R.drawable.ic_media_pause), "మైక్ OFF", stopPi).build())
            .build()
        if (Build.VERSION.SDK_INT >= 30) startForeground(2, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
        else startForeground(2, n)
        if (!running) {
            running = true
            Brain.lastText = ""
            lastHeard = System.currentTimeMillis()
            listen()
            main.postDelayed(autoOff, 60_000)
        }
        return START_NOT_STICKY
    }

    private val autoOff = object : Runnable {
        override fun run() {
            if (!running) return
            if (!busy && System.currentTimeMillis() - lastHeard > AUTO_OFF_MINUTES * 60_000L) { stopSelf(); return }
            main.postDelayed(this, 60_000)
        }
    }

    private fun listen() {
        if (!running || busy) return
        recognizer?.destroy()
        recognizer = SpeechRecognizer.createSpeechRecognizer(this)
        recognizer!!.setRecognitionListener(object : RecognitionListener {
            override fun onResults(r: Bundle?) {
                val t = r?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()
                if (!t.isNullOrBlank()) { lastHeard = System.currentTimeMillis(); handleSpeech(t) } else listen()
            }
            override fun onError(e: Int) {
                // తెలుగు ఆఫ్‌లైన్ ప్యాక్ లేకపోతే ఆన్‌లైన్‌కి మారుతుంది
                if (e == 12 || e == 13) preferOffline = false
                main.postDelayed({ listen() }, 400)
            }
            override fun onReadyForSpeech(p: Bundle?) {}
            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(v: Float) {}
            override fun onBufferReceived(b: ByteArray?) {}
            override fun onEndOfSpeech() {}
            override fun onPartialResults(p: Bundle?) {}
            override fun onEvent(t: Int, p: Bundle?) {}
        })
        recognizer!!.startListening(Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE, "te-IN")
            .putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, preferOffline)
            .putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 3000L))
    }

    private fun handleSpeech(said: String) {
        busy = true
        recognizer?.destroy(); recognizer = null
        Brain.lastText = "విన్నది: $said\nఆలోచిస్తున్నాను..."
        Thread {
            try {
                val reply = Brain.process(this, said)
                main.post {
                    if (reply.isNotBlank() && running) {
                        Brain.lastText = "విన్నది: $said\n→ $reply"
                        Brain.say(this, reply) { done() }
                    } else done()
                }
            } catch (e: Exception) {
                main.post { Brain.lastText = "లోపం: " + e.message; done() }
            }
        }.start()
    }

    private fun done() {
        busy = false
        lastHeard = System.currentTimeMillis()
        listen()
    }

    override fun onDestroy() {
        running = false
        main.removeCallbacksAndMessages(null)
        recognizer?.destroy(); recognizer = null
        super.onDestroy()
    }
}

// ---------- హోమ్ స్క్రీన్ "మైక్ ON" షార్ట్‌కట్ ----------
class QuickMicActivity : Activity() {
    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
            startForegroundService(Intent(this, ListenService::class.java))
            Toast.makeText(this, "మైక్ ON – వింటున్నాను", Toast.LENGTH_SHORT).show()
        } else {
            startActivity(Intent(this, MainActivity::class.java))
        }
        finish()
    }
}

// ---------- యాప్ స్క్రీన్ ----------
class MainActivity : Activity() {
    private val main = Handler(Looper.getMainLooper())
    private lateinit var status: TextView
    private lateinit var list: TextView
    private lateinit var settingsBox: LinearLayout
    private var typedBusy = false
    private val tick = object : Runnable {
        override fun run() { refresh(); main.postDelayed(this, 2000) }
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(24), dp(16), dp(16)) }

        // మైక్ ON / OFF
        val row = LinearLayout(this)
        val on = Button(this).apply { text = "మైక్ ON"; textSize = 20f; setOnClickListener { startMic() } }
        val off = Button(this).apply { text = "మైక్ OFF"; textSize = 20f; setOnClickListener { stopMic() } }
        row.addView(on, LinearLayout.LayoutParams(0, -2, 1f))
        row.addView(off, LinearLayout.LayoutParams(0, -2, 1f))

        // టైప్ చేసి కూడా చెప్పొచ్చు
        val typeRow = LinearLayout(this)
        val input = EditText(this).apply { hint = "లేదా ఇక్కడ టైప్ చేయండి (ఉదా: repu 9ki bank meeting)"; textSize = 15f }
        val send = Button(this).apply { text = "పంపు" }
        send.setOnClickListener {
            val s = input.text.toString().trim()
            if (s.isNotEmpty() && !typedBusy) { input.setText(""); sendTyped(s) }
        }
        typeRow.addView(input, LinearLayout.LayoutParams(0, -2, 1f))
        typeRow.addView(send)

        status = TextView(this).apply { textSize = 15f; setPadding(0, dp(12), 0, dp(12)) }
        list = TextView(this).apply { textSize = 16f }

        // Settings
        val settingsBtn = Button(this).apply { text = "⚙ Settings (Keys)" }
        settingsBox = buildSettings()
        settingsBox.visibility = if (Store.aiKey(this).isBlank()) View.VISIBLE else View.GONE
        settingsBtn.setOnClickListener {
            settingsBox.visibility = if (settingsBox.visibility == View.VISIBLE) View.GONE else View.VISIBLE
        }
        val clearBtn = Button(this).apply { text = "అన్ని పనులు తీసేయి" }
        clearBtn.setOnClickListener {
            AlertDialog.Builder(this).setMessage("లిస్ట్ లోని అన్ని పనులు తీసేయాలా?")
                .setPositiveButton("అవును") { _, _ ->
                    val old = Store.load(this); Store.save(this, JSONArray())
                    Scheduler.rescheduleAll(this, old, JSONArray()); refresh()
                }.setNegativeButton("వద్దు", null).show()
        }
        val bottom = LinearLayout(this)
        bottom.addView(settingsBtn, LinearLayout.LayoutParams(0, -2, 1f))
        bottom.addView(clearBtn, LinearLayout.LayoutParams(0, -2, 1f))

        val content = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        content.addView(settingsBox)
        content.addView(status)
        content.addView(list)
        content.addView(bottom)

        root.addView(row)
        root.addView(typeRow)
        root.addView(ScrollView(this).apply { addView(content) }, LinearLayout.LayoutParams(-1, 0, 1f))
        setContentView(root)

        val perms = mutableListOf(Manifest.permission.RECORD_AUDIO)
        if (Build.VERSION.SDK_INT >= 33) perms.add(Manifest.permission.POST_NOTIFICATIONS)
        requestPermissions(perms.toTypedArray(), 1)
    }

    private fun buildSettings(): LinearLayout {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(0, dp(8), 0, dp(8)) }
        fun field(label: String, key: String, def: String, secret: Boolean): EditText {
            box.addView(TextView(this).apply { text = label; textSize = 14f; setPadding(0, dp(8), 0, 0) })
            val e = EditText(this).apply {
                setText(Store.get(this@MainActivity, key, def)); textSize = 14f; isSingleLine = true
                inputType = if (secret) InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
                            else InputType.TYPE_CLASS_TEXT
            }
            box.addView(e); return e
        }
        box.addView(TextView(this).apply { text = "Settings – ఒక్కసారి పెడితే చాలు"; textSize = 18f })
        val ck = field("Gemini API key (aistudio.google.com – ఫ్రీ)", "ai_key", "", true)
        val cm = field("Model (ఖాళీగా వదిలేయండి)", "ai_model", "", false)
        val ek = field("ElevenLabs API key", "eleven_key", "", true)
        val ev = field("ElevenLabs Voice ID (secretary voice)", "eleven_voice", "", false)
        val save = Button(this).apply { text = "Save" }
        save.setOnClickListener {
            Store.put(this, "ai_key", ck.text.toString())
            Store.put(this, "ai_model", cm.text.toString())
            Store.put(this, "eleven_key", ek.text.toString())
            Store.put(this, "eleven_voice", ev.text.toString())
            Toast.makeText(this, "Save అయ్యింది", Toast.LENGTH_SHORT).show()
            box.visibility = View.GONE
        }
        val test = Button(this).apply { text = "వాయిస్ టెస్ట్" }
        test.setOnClickListener {
            Store.put(this, "eleven_key", ek.text.toString())
            Store.put(this, "eleven_voice", ev.text.toString())
            Thread {
                val f = File(cacheDir, "test.mp3")
                val err = Api.eleven(this, "Good evening sir, this is your Personal Secretary. Your reminders are ready.", f)
                main.post {
                    if (err == "") MediaPlayer().apply { setDataSource(f.path); prepare(); setOnCompletionListener { it.release() }; start() }
                    else Toast.makeText(this, err, Toast.LENGTH_LONG).show()
                }
            }.start()
        }
        val alarmPerm = Button(this).apply { text = "Alarms & reminders అనుమతి" }
        alarmPerm.setOnClickListener {
            val i = if (Build.VERSION.SDK_INT >= 31)
                Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, Uri.parse("package:$packageName"))
            else Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName"))
            try { startActivity(i) } catch (e: Exception) {
                startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
            }
        }
        val battery = Button(this).apply { text = "Battery – Unrestricted" }
        battery.setOnClickListener {
            startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
        }
        val r1 = LinearLayout(this)
        r1.addView(save, LinearLayout.LayoutParams(0, -2, 1f))
        r1.addView(test, LinearLayout.LayoutParams(0, -2, 1f))
        val r2 = LinearLayout(this)
        r2.addView(alarmPerm, LinearLayout.LayoutParams(0, -2, 1f))
        r2.addView(battery, LinearLayout.LayoutParams(0, -2, 1f))
        box.addView(r1); box.addView(r2)
        return box
    }

    override fun onResume() { super.onResume(); main.post(tick) }
    override fun onPause() { main.removeCallbacks(tick); super.onPause() }

    private fun sendTyped(s: String) {
        typedBusy = true
        Brain.lastText = "మీరు: $s\nఆలోచిస్తున్నాను..."
        refresh()
        Thread {
            try {
                val reply = Brain.process(this, s)
                main.post {
                    Brain.lastText = "మీరు: $s\n→ " + reply.ifBlank { "(షెడ్యూల్ విషయం లేదు)" }
                    refresh()
                    if (reply.isNotBlank()) Brain.say(this, reply) { typedBusy = false } else typedBusy = false
                }
            } catch (e: Exception) {
                main.post { Brain.lastText = "లోపం: " + e.message; typedBusy = false; refresh() }
            }
        }.start()
    }

    private fun startMic() {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 1); return
        }
        if (Store.aiKey(this).isBlank()) {
            settingsBox.visibility = View.VISIBLE
            Toast.makeText(this, "ముందు Settings లో Gemini key పెట్టండి", Toast.LENGTH_LONG).show(); return
        }
        startForegroundService(Intent(this, ListenService::class.java))
        main.postDelayed({ refresh() }, 500)
    }

    private fun stopMic() {
        stopService(Intent(this, ListenService::class.java))
        main.postDelayed({ refresh() }, 500)
    }

    private fun refresh() {
        val mic = if (ListenService.running) "🎤 వింటున్నాను..." else "మైక్ ఆఫ్‌లో ఉంది"
        status.text = if (Brain.lastText.isBlank()) mic else mic + "\n" + Brain.lastText
        val a = Store.load(this)
        val items = (0 until a.length()).map { a.getJSONObject(it) }.sortedBy { it.optString("time") }
        val sb = StringBuilder("రాబోయే పనులు (${items.size}):\n\n")
        for (t in items) sb.append(t.optString("time").replace("T", "  ")).append("  ").append(t.optString("title")).append("\n\n")
        if (items.isEmpty()) sb.append("ఇంకా ఏమీ లేవు. మైక్ ON చేసి మీ షెడ్యూల్ చెప్పండి.")
        list.text = sb
    }
}
