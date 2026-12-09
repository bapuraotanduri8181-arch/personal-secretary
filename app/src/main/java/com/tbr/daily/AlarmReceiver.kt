package com.tbr.daily

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.graphics.Color

class AlarmReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        when (intent.action) {
            Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_MY_PACKAGE_REPLACED -> Alarms.restore(ctx)
            Alarms.ACTION_WORK -> {
                val title = intent.getStringExtra("title") ?: "Planned work"
                val id = intent.getStringExtra("id") ?: title
                notify(ctx, id.hashCode(), "It's time, sir", title, null)
            }
            Alarms.ACTION_PLAN -> {
                notify(ctx, 900_001, "Plan tomorrow", "Sir, tell me tomorrow's works and timings.", "tom")
                Alarms.schedulePlan(ctx)
            }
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
