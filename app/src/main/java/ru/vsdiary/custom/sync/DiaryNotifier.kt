package ru.vsdiary.custom.sync

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import ru.vsdiary.custom.MainActivity
import ru.vsdiary.custom.R
import ru.vsdiary.custom.data.HomeworkItem
import ru.vsdiary.custom.data.MarkRecord

object DiaryNotifier {
    const val CHANNEL_ALERTS = "vs_diary_alerts"
    const val CHANNEL_LIVE = "vs_diary_live"
    const val LIVE_NOTIF_ID = 1001

    fun ensureChannels(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

        val alerts = NotificationChannel(
            CHANNEL_ALERTS,
            "Новые оценки и ДЗ",
            NotificationManager.IMPORTANCE_HIGH
        ).apply {
            description = "Мгновенные уведомления о новых оценках и домашних заданиях"
        }

        val live = NotificationChannel(
            CHANNEL_LIVE,
            "Фоновый мониторинг ВШ",
            NotificationManager.IMPORTANCE_MIN
        ).apply {
            description = "Тихий сервис автообновления Виртуальной школы"
            setShowBadge(false)
        }

        nm.createNotificationChannel(alerts)
        nm.createNotificationChannel(live)
    }

    fun buildLiveNotification(context: Context, subtitle: String): Notification {
        ensureChannels(context)
        val openIntent = PendingIntent.getActivity(
            context,
            0,
            Intent(context, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(context, CHANNEL_LIVE)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle("VS Diary · Живой мониторинг")
            .setContentText(subtitle)
            .setOngoing(true)
            .setSilent(true)
            .setPriority(NotificationCompat.PRIORITY_MIN)
            .setContentIntent(openIntent)
            .build()
    }

    private fun canNotify(context: Context): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            return ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
        }
        return true
    }

    fun notifyNewMarks(context: Context, newMarks: List<MarkRecord>) {
        if (newMarks.isEmpty() || !canNotify(context)) return
        ensureChannels(context)
        val openIntent = PendingIntent.getActivity(
            context,
            2,
            Intent(context, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val title = if (newMarks.size == 1) {
            "Новая оценка: ${newMarks[0].value} по ${newMarks[0].subject}"
        } else {
            "Новые оценки (${newMarks.size})"
        }
        val body = newMarks.take(6).joinToString("\n") { m ->
            val d = if (m.date.isNotBlank()) " (${m.date})" else ""
            val r = if (m.reason.isNotBlank()) " · ${m.reason}" else ""
            "${m.subject}: ${m.value}$d$r"
        }
        val notif = NotificationCompat.Builder(context, CHANNEL_ALERTS)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle(title)
            .setContentText(body.lines().firstOrNull().orEmpty())
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setContentIntent(openIntent)
            .build()
        runCatching {
            NotificationManagerCompat.from(context).notify(2000 + (System.currentTimeMillis() % 500).toInt(), notif)
        }
    }

    fun notifyNewHomework(context: Context, newHw: List<HomeworkItem>) {
        if (newHw.isEmpty() || !canNotify(context)) return
        ensureChannels(context)
        val openIntent = PendingIntent.getActivity(
            context,
            3,
            Intent(context, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val title = if (newHw.size == 1) {
            "Новое ДЗ · ${newHw[0].subject}"
        } else {
            "Новые домашки (${newHw.size})"
        }
        val body = newHw.take(5).joinToString("\n") { h ->
            "${h.subject} (${h.dueLabel}): ${h.task.take(80)}"
        }
        val notif = NotificationCompat.Builder(context, CHANNEL_ALERTS)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle(title)
            .setContentText(body.lines().firstOrNull().orEmpty())
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setContentIntent(openIntent)
            .build()
        runCatching {
            NotificationManagerCompat.from(context).notify(3000 + (System.currentTimeMillis() % 500).toInt(), notif)
        }
    }
}
