package com.tbr.daily

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.media.AudioAttributes
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

class AlarmReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        when (intent.action) {
            Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_MY_PACKAGE_REPLACED -> Alarms.restore(ctx)
            Alarms.ACTION_WORK -> {
                val title = intent.getStringExtra("title")?.ifBlank { null } ?: "Planned work"
                val text = intent.getStringExtra("text") ?: ""
                val id = intent.getStringExtra("id") ?: title
                notify(ctx, id.hashCode(), title, text, null)
                val speak = intent.getStringExtra("speak") ?: ""
                if (speak.isNotBlank()) say(ctx, speak)
            }
            Alarms.ACTION_PLAN -> {
                val p = Alarms.prefs(ctx)
                notify(ctx, 900_001, p.getString("plan_title", null) ?: "Plan tomorrow",
                    p.getString("plan_text", null) ?: "Sir, tell me tomorrow's works and timings.", "tom")
                Alarms.schedulePlan(ctx)
            }
        }
    }

    /** Speaks the reminder after the chime, then lets the receiver finish. */
    private fun say(ctx: Context, text: String) {
        val pr = goAsync()
        val done = AtomicBoolean(false)
        val main = Handler(Looper.getMainLooper())
        var tts: TextToSpeech? = null
        val finish = {
            if (done.compareAndSet(false, true)) {
                try { tts?.shutdown() } catch (e: Exception) { }
                pr.finish()
            }
        }
        main.postDelayed({ finish() }, 25_000)
        tts = TextToSpeech(ctx.applicationContext) { st ->
            val t = tts
            if (st != TextToSpeech.SUCCESS || t == null) { finish(); return@TextToSpeech }
            val telugu = text.any { it in '\u0C00'..'\u0C7F' }
            t.language = if (telugu) Locale("te", "IN") else Locale("en", "IN")
            t.setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
            t.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(id: String?) {}
                override fun onDone(id: String?) { main.post { finish() } }
                @Deprecated("Deprecated in Java")
                override fun onError(id: String?) { main.post { finish() } }
            })
            main.postDelayed({ t.speak(text, TextToSpeech.QUEUE_FLUSH, null, "reminder") }, 2_800)
        }
    }

    private fun notify(ctx: Context, nid: Int, title: String, text: String, openDay: String?) {
        Alarms.ensureChannel(ctx)
        val open = Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        if (openDay != null) open.putExtra("openDay", openDay)
        val pi = PendingIntent.getActivity(ctx, nid, open, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val n = Notification.Builder(ctx, Alarms.CHANNEL)
            .setSmallIcon(R.drawable.ic_notify)
            .setColor(Color.parseColor("#0B4F8A"))
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(text))
            .setCategory(Notification.CATEGORY_REMINDER)
            .setContentIntent(pi)
            .setAutoCancel(true)
            .build()
        try {
            ctx.getSystemService(NotificationManager::class.java).notify(nid, n)
        } catch (e: SecurityException) { /* notifications not allowed */ }
    }
}
