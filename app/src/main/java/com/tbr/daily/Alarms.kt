package com.tbr.daily

import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.net.Uri
import android.os.Build
import org.json.JSONArray
import org.json.JSONObject
import java.util.Calendar

/** Schedules one exact alarm per timed work, plus a daily 9 pm "plan tomorrow" reminder. */
object Alarms {
    const val CHANNEL = "works_v2"
    const val ACTION_WORK = "com.tbr.daily.WORK"
    const val ACTION_PLAN = "com.tbr.daily.PLAN"
    private const val PREFS = "tbr_daily"
    private const val KEY_ALARMS = "alarms"
    private const val PLAN_CODE = 900_000

    fun prefs(ctx: Context) = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun ensureChannel(ctx: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val nm = ctx.getSystemService(NotificationManager::class.java)
        nm.deleteNotificationChannel("works_v1")
        if (nm.getNotificationChannel(CHANNEL) != null) return
        val ch = NotificationChannel(CHANNEL, "Work reminders", NotificationManager.IMPORTANCE_HIGH).apply {
            description = "Short alarm chime at the time of each planned work"
            enableVibration(true)
            vibrationPattern = longArrayOf(0, 400, 200, 400)
            setSound(
                Uri.parse("android.resource://" + ctx.packageName + "/" + R.raw.chime),
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ALARM)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build()
            )
        }
        nm.createNotificationChannel(ch)
    }

    private fun pending(ctx: Context, code: Int, action: String, id: String?, o: JSONObject?): PendingIntent {
        val i = Intent(ctx, AlarmReceiver::class.java).setAction(action)
        if (id != null) i.putExtra("id", id)
        if (o != null) {
            i.putExtra("title", o.optString("title"))
            i.putExtra("text", o.optString("text"))
            i.putExtra("speak", o.optString("speak"))
        }
        return PendingIntent.getBroadcast(ctx, code, i, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    }

    private fun setExact(ctx: Context, at: Long, pi: PendingIntent) {
        val am = ctx.getSystemService(AlarmManager::class.java)
        val canExact = Build.VERSION.SDK_INT < Build.VERSION_CODES.S || am.canScheduleExactAlarms()
        try {
            if (canExact) am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
            else am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
        } catch (e: SecurityException) {
            am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
        }
    }

    private fun codeFor(id: String) = (id.hashCode() and 0x7fffffff) % 800_000

    /** json: [{id, at, title}] for every future, not-done, timed work. Replaces all earlier alarms. */
    fun sync(ctx: Context, json: String) {
        val am = ctx.getSystemService(AlarmManager::class.java)
        val old = try { JSONArray(prefs(ctx).getString(KEY_ALARMS, "[]")) } catch (e: Exception) { JSONArray() }
        for (k in 0 until old.length()) {
            val o = old.getJSONObject(k)
            am.cancel(pending(ctx, codeFor(o.getString("id")), ACTION_WORK, null, null))
        }
        val now = System.currentTimeMillis()
        val keep = JSONArray()
        val arr = try { JSONArray(json) } catch (e: Exception) { JSONArray() }
        for (k in 0 until arr.length()) {
            val o = arr.getJSONObject(k)
            val at = o.getLong("at")
            if (at <= now) continue
            val id = o.getString("id")
            setExact(ctx, at, pending(ctx, codeFor(id), ACTION_WORK, id, o))
            keep.put(o)
        }
        prefs(ctx).edit().putString(KEY_ALARMS, keep.toString()).apply()
        schedulePlan(ctx)
    }

    /** After a reboot or app update, alarms are lost: set them again from what was saved. */
    fun restore(ctx: Context) {
        sync(ctx, prefs(ctx).getString(KEY_ALARMS, "[]") ?: "[]")
    }

    /** One-off alarm used by the Test reminder button in Settings. */
    fun test(ctx: Context, json: String) {
        val o = JSONObject(json)
        setExact(ctx, o.getLong("at"), pending(ctx, 899_999, ACTION_WORK, "test", o))
    }

    fun schedulePlan(ctx: Context) {
        val c = Calendar.getInstance()
        c.set(Calendar.HOUR_OF_DAY, 21); c.set(Calendar.MINUTE, 0); c.set(Calendar.SECOND, 0); c.set(Calendar.MILLISECOND, 0)
        if (c.timeInMillis <= System.currentTimeMillis() + 1000) c.add(Calendar.DAY_OF_MONTH, 1)
        setExact(ctx, c.timeInMillis, pending(ctx, PLAN_CODE, ACTION_PLAN, null, null))
    }
}
