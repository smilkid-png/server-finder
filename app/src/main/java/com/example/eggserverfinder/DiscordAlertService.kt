package com.example.eggserverfinder

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Intent
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.media.RingtoneManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class DiscordAlertService : NotificationListenerService() {

    private val uuidRegex = Regex("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}")
    private val placeRegex = Regex("(?:placeId=|/games/)(\\d{5,20})", RegexOption.IGNORE_CASE)
    private var lastAlertSig: String = ""
    private var lastAlertAtMs: Long = 0L
    private var mediaPlayer: MediaPlayer? = null

    override fun onDestroy() {
        stopAlertSound()
        super.onDestroy()
    }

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

        saveRecentLog(combined)

        val rules = loadKeywordRules(prefs)
        val combinedLower = combined.lowercase(Locale.getDefault())

        // Prefer important keyword match over normal keyword match
        val matchedRule: Pair<String, Boolean>? = if (rules.isEmpty()) {
            Pair("ทั้งหมด", false)
        } else {
            val impMatch = rules.firstOrNull { it.second && combinedLower.contains(it.first.lowercase(Locale.getDefault())) }
            impMatch ?: rules.firstOrNull { !it.second && combinedLower.contains(it.first.lowercase(Locale.getDefault())) }
        }
        if (matchedRule == null) return

        val matchedWord = matchedRule.first
        val isImportant = matchedRule.second

        val nowMs = System.currentTimeMillis()
        val sig = "$matchedWord|$isImportant|$body".take(120)
        if (sig == lastAlertSig && (nowMs - lastAlertAtMs) < 10_000L) return
        lastAlertSig = sig
        lastAlertAtMs = nowMs

        val defaultPlace = prefs.getString("placeId", "107778070777162") ?: "107778070777162"
        val foundPlace = placeRegex.find(combined)?.groupValues?.getOrNull(1) ?: defaultPlace
        val foundJobId = uuidRegex.find(combined)?.value

        val deepLink = if (!foundJobId.isNullOrBlank()) {
            Uri.parse("roblox://experiences/start?placeId=$foundPlace&gameInstanceId=$foundJobId")
        } else {
            Uri.parse("roblox://experiences/start?placeId=$defaultPlace")
        }

        showEggAlertNotification(matchedWord, isImportant, combined, deepLink, !foundJobId.isNullOrBlank())

        if (isImportant) {
            playAlertSoundThreeTimes()
            // Trigger OverlayService to scan & auto-join immediately
            if (Settings.canDrawOverlays(this)) {
                val trig = Intent(this, OverlayService::class.java).apply {
                    action = "ACTION_IMPORTANT_TRIGGER"
                    putExtra("keyword", matchedWord)
                    putExtra("jobId", foundJobId ?: "")
                    putExtra("placeId", foundPlace)
                }
                try {
                    startForegroundService(trig)
                } catch (_: Exception) {
                }
            }
        } else if (prefs.getBoolean("discord_auto_open", false)) {
            try {
                startActivity(
                    Intent(Intent.ACTION_VIEW, deepLink).apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                )
            } catch (_: Exception) {
            }
        }
    }

    private fun loadKeywordRules(prefs: android.content.SharedPreferences): List<Pair<String, Boolean>> {
        val v2 = prefs.getString("discord_keywords_v2", null)
        if (v2 != null) {
            val out = mutableListOf<Pair<String, Boolean>>()
            try {
                val arr = JSONArray(v2)
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val w = o.optString("word", "").trim()
                    if (w.isNotEmpty()) out.add(Pair(w, o.optBoolean("important", false)))
                }
            } catch (_: Exception) {
            }
            return out
        }

        // One-time fallback from legacy comma-separated string
        val legacy = prefs.getString("discord_keywords", "Butterfly Bloom, Slick Rick, Admin Abuse") ?: ""
        return legacy.split(",")
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .map { Pair(it, false) }
    }

    private fun playAlertSoundThreeTimes() {
        stopAlertSound()
        try {
            val mp = MediaPlayer()
            val attrs = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_ALARM)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                .build()
            mp.setAudioAttributes(attrs)

            val rawResId = resources.getIdentifier("alert_sound", "raw", packageName)
            if (rawResId != 0) {
                val afd = resources.openRawResourceFd(rawResId)
                mp.setDataSource(afd.fileDescriptor, afd.startOffset, afd.length)
                afd.close()
            } else {
                val fallbackUri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)
                    ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
                mp.setDataSource(this, fallbackUri)
            }

            var playsLeft = 3
            mp.setOnCompletionListener { player ->
                playsLeft--
                if (playsLeft > 0) {
                    try {
                        player.seekTo(0)
                        player.start()
                    } catch (_: Exception) {
                        stopAlertSound()
                    }
                } else {
                    stopAlertSound()
                }
            }
            mp.setOnErrorListener { _, _, _ ->
                stopAlertSound()
                true
            }
            mp.prepare()
            mp.start()
            mediaPlayer = mp
        } catch (_: Exception) {
            stopAlertSound()
        }
    }

    private fun stopAlertSound() {
        try {
            mediaPlayer?.stop()
        } catch (_: Exception) {
        }
        try {
            mediaPlayer?.release()
        } catch (_: Exception) {
        }
        mediaPlayer = null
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
        isImportant: Boolean,
        message: String,
        deepLink: Uri,
        hasJobId: Boolean
    ) {
        val channelId = if (isImportant) "egghopper_discord_important_ch" else "egghopper_discord_alert_ch"
        val channelName = if (isImportant) "EggHopper Important Alerts" else "EggHopper Discord Alerts"
        val nm = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val ch = NotificationChannel(
                channelId,
                channelName,
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                enableVibration(true)
                if (isImportant) {
                    setSound(null, null) // Sound handled by MediaPlayer (loops 3x)
                }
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

        val title = when {
            isImportant -> "★ คีย์เวิร์ดสำคัญ: $matchedKeyword (กำลังสแกนเข้าเกม)"
            hasJobId -> "พบตรงเงื่อนไข: $matchedKeyword (มีห้อง!)"
            else -> "พบตรงเงื่อนไข: $matchedKeyword"
        }

        val notif = Notification.Builder(this, channelId)
            .setContentTitle(title)
            .setContentText(message.take(200))
            .setStyle(Notification.BigTextStyle().bigText(message.take(400)))
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentIntent(openPi)
            .setAutoCancel(true)
            .build()

        nm.notify(if (isImportant) 2002 else 2001, notif)
    }
}
