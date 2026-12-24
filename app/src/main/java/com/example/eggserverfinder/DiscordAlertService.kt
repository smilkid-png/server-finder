package com.example.eggserverfinder

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import org.json.JSONArray
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class DiscordAlertService : NotificationListenerService() {

    private val uuidRegex = Regex("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}")
    private val placeRegex = Regex("(?:placeId=|/games/)(\\d{5,20})", RegexOption.IGNORE_CASE)
    private var lastAlertSig: String = ""
    private var lastAlertAtMs: Long = 0L

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        if (sbn.packageName != "com.discord") return

        val prefs = getSharedPreferences("egghopper_prefs", MODE_PRIVATE)
        if (!prefs.getBoolean("discord_enabled", true)) return

        val extras = sbn.notification.extras ?: return
        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim().orEmpty()
        val text = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()?.trim().orEmpty()
        val bigText = extras.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString()?.trim().orEmpty()
        val subText = extras.getCharSequence(Notification.EXTRA_SUB_TEXT)?.toString()?.trim().orEmpty()
        val lines = extras.getCharSequenceArray(Notification.EXTRA_TEXT_LINES)
            ?.joinToString(" ") { it.toString().trim() }
            .orEmpty()

        val body = when {
            bigText.length >= text.length && bigText.isNotBlank() -> bigText
            lines.length > text.length && lines.isNotBlank() -> lines
            else -> text
        }

        val combined = listOf(title, subText, body).filter { it.isNotBlank() }.joinToString(" | ")
        if (combined.isBlank()) return

        // Save latest 5 Discord notifications for inspection in MainActivity
        saveRecentLog(combined)

        // Keyword matching (empty keyword box = match all Discord notifications)
        val rawKeywords = prefs.getString("discord_keywords", "Butterfly Bloom, Slick Rick, Admin Abuse") ?: ""
        val keywords = rawKeywords.split(",")
            .map { it.trim() }
            .filter { it.isNotEmpty() }

        val combinedLower = combined.lowercase(Locale.getDefault())
        val matchedKeyword = if (keywords.isEmpty()) {
            "ทั้งหมด"
        } else {
            keywords.firstOrNull { combinedLower.contains(it.lowercase(Locale.getDefault())) }
        } ?: return

        // Deduplicate rapid repeats from grouped Discord updates (10s window)
        val nowMs = System.currentTimeMillis()
        val sig = "$matchedKeyword|$body".take(120)
        if (sig == lastAlertSig && (nowMs - lastAlertAtMs) < 10_000L) return
        lastAlertSig = sig
        lastAlertAtMs = nowMs

        val defaultPlace = prefs.getString("placeId", "107778070777162") ?: "107778070777162"
        val foundPlace = placeRegex.find(combined)?.groupValues?.getOrNull(1) ?: defaultPlace
        val foundJobId = uuidRegex.find(combined)?.value

        val deepLink = if (!foundJobId.isNullOrBlank()) {
            Uri.parse("roblox://experiences/start?placeId=$foundPlace&gameInstanceId=$foundJobId")
        } else {
            Uri.parse("roblox://experiences/start?placeId=$foundPlace")
        }

        showEggAlertNotification(matchedKeyword, combined, deepLink, !foundJobId.isNullOrBlank())

        if (prefs.getBoolean("discord_auto_open", false)) {
            try {
                val launch = Intent(Intent.ACTION_VIEW, deepLink).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                startActivity(launch)
            } catch (_: Exception) {
            }
        }
    }

    private fun saveRecentLog(entry: String) {
        val prefs = getSharedPreferences("egghopper_prefs", MODE_PRIVATE)
        val oldJson = prefs.getString("discord_logs", "[]") ?: "[]"
        val arr = try {
            JSONArray(oldJson)
        } catch (_: Exception) {
            JSONArray()
        }

        val time = SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date())
        val line = "[$time] ${entry.take(180)}"
        val updated = JSONArray()
        updated.put(line)
        for (i in 0 until minOf(4, arr.length())) {
            val prev = arr.optString(i, "")
            if (prev.isNotBlank()) updated.put(prev)
        }

        prefs.edit().putString("discord_logs", updated.toString()).apply()
    }

    private fun showEggAlertNotification(
        matchedKeyword: String,
        message: String,
        deepLink: Uri,
        hasJobId: Boolean
    ) {
        val channelId = "egghopper_discord_alert_ch"
        val nm = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val ch = NotificationChannel(
                channelId,
                "EggHopper Discord Alerts",
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                enableVibration(true)
            }
            nm.createNotificationChannel(ch)
        }

        val openIntent = Intent(Intent.ACTION_VIEW, deepLink).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        val openPi = PendingIntent.getActivity(
            this,
            (System.currentTimeMillis() and 0xFFFF).toInt(),
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val title = if (hasJobId) {
            "พบตรงเงื่อนไข: $matchedKeyword (มีห้อง!)"
        } else {
            "พบตรงเงื่อนไข: $matchedKeyword"
        }

        val notif = Notification.Builder(this, channelId)
            .setContentTitle(title)
            .setContentText(message.take(200))
            .setStyle(Notification.BigTextStyle().bigText(message.take(400)))
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentIntent(openPi)
            .setAutoCancel(true)
            .build()

        nm.notify(2001, notif)
    }
}
