package com.example.eggserverfinder

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.MediaPlayer
import android.media.RingtoneManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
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

    override fun onDestroy() {
        stopAlertSound()
        super.onDestroy()
    }

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        if (sbn.packageName != "com.discord") return

        val prefs = getSharedPreferences(PREFS_NAME, MODE_PRIVATE)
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

        // บันทึกสถานะสีปุ่ม ▶ + ข้อความคีย์เวิร์ด นาน 4 นาที 30 วินาที (สำคัญ=เหลืองทอง, ทั่วไป=ม่วงสว่าง)
        saveKeywordAlertHighlight(prefs, matchedWord, isImportant)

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
            playImportantAlertSound(this, loops = 3)
            // Trigger OverlayService to scan & auto-join immediately
            if (Settings.canDrawOverlays(this)) {
                val trig = Intent(this, OverlayService::class.java).apply {
                    action = "ACTION_IMPORTANT_TRIGGER"
                    putExtra("keyword", matchedWord)
                    putExtra("isImportant", true)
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

    private fun saveKeywordAlertHighlight(
        prefs: SharedPreferences,
        matchedWord: String,
        isImportant: Boolean
    ) {
        val now = System.currentTimeMillis()
        val prevUntil = prefs.getLong(PREF_ALERT_UNTIL_MS, 0L)
        val prevImportant = prefs.getBoolean(PREF_ALERT_IMPORTANT, false)
        // ถ้าคีย์เวิร์ดสำคัญ (เหลืองทอง) ยังไม่หมดเวลา อย่าให้คีย์เวิร์ดทั่วไปมาทับ
        if (!isImportant && prevImportant && now < prevUntil) return

        prefs.edit()
            .putLong(PREF_ALERT_UNTIL_MS, now + ALERT_HIGHLIGHT_DURATION_MS)
            .putBoolean(PREF_ALERT_IMPORTANT, isImportant)
            .putString(PREF_ALERT_KEYWORD, matchedWord.take(40))
            .apply()
    }

    private fun loadKeywordRules(prefs: SharedPreferences): List<Pair<String, Boolean>> {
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

    private fun saveRecentLog(entry: String) {
        val prefs = getSharedPreferences(PREFS_NAME, MODE_PRIVATE)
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

    companion object {
        const val PREFS_NAME = "egghopper_prefs"
        const val PREF_ALARM_CAP_PCT = "alert_alarm_max_pct"
        const val PREF_ALERT_UNTIL_MS = "keyword_alert_until_ms"
        const val PREF_ALERT_IMPORTANT = "keyword_alert_important"
        const val PREF_ALERT_KEYWORD = "keyword_alert_word"
        const val ALERT_HIGHLIGHT_DURATION_MS = 270_000L

        private val soundLock = Any()
        private var activePlayer: MediaPlayer? = null

        fun playImportantAlertSound(context: Context, loops: Int = 3) {
            synchronized(soundLock) {
                stopAlertSoundInternal()

                val appCtx = context.applicationContext
                val prefs = appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                val capPct = prefs.getInt(PREF_ALARM_CAP_PCT, 60).coerceIn(0, 100)
                if (capPct == 0) return

                val audioManager = appCtx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
                val maxVol = audioManager.getStreamMaxVolume(AudioManager.STREAM_ALARM).coerceAtLeast(1)
                val curVol = audioManager.getStreamVolume(AudioManager.STREAM_ALARM)
                if (curVol <= 0) return

                val curRatio = curVol.toFloat() / maxVol.toFloat()
                val capRatio = capPct / 100f
                val playerVol = if (curRatio > capRatio) {
                    (capRatio / curRatio).coerceIn(0f, 1f)
                } else {
                    1f
                }

                try {
                    val mp = MediaPlayer()
                    val attrs = AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_ALARM)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .build()
                    mp.setAudioAttributes(attrs)

                    try {
                        mp.setWakeMode(appCtx, PowerManager.PARTIAL_WAKE_LOCK)
                    } catch (_: Exception) {
                    }

                    val rawResId = appCtx.resources.getIdentifier("alert_sound", "raw", appCtx.packageName)
                    if (rawResId != 0) {
                        val afd = appCtx.resources.openRawResourceFd(rawResId)
                        try {
                            mp.setDataSource(afd.fileDescriptor, afd.startOffset, afd.length)
                        } finally {
                            afd.close()
                        }
                    } else {
                        val fallbackUri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
                            ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)
                        mp.setDataSource(appCtx, fallbackUri)
                    }

                    var playsLeft = loops.coerceAtLeast(1)
                    mp.setOnCompletionListener { player ->
                        synchronized(soundLock) {
                            playsLeft--
                            if (playsLeft > 0 && activePlayer === player) {
                                try {
                                    player.seekTo(0)
                                    player.start()
                                } catch (_: Exception) {
                                    stopAlertSoundInternal()
                                }
                            } else {
                                stopAlertSoundInternal()
                            }
                        }
                    }
                    mp.setOnErrorListener { _, _, _ ->
                        stopAlertSound()
                        true
                    }
                    mp.prepare()
                    mp.setVolume(playerVol, playerVol)
                    mp.start()
                    activePlayer = mp
                } catch (_: Exception) {
                    stopAlertSoundInternal()
                }
            }
        }

        fun stopAlertSound() {
            synchronized(soundLock) {
                stopAlertSoundInternal()
            }
        }

        private fun stopAlertSoundInternal() {
            val mp = activePlayer
            activePlayer = null
            if (mp != null) {
                try {
                    mp.stop()
                } catch (_: Exception) {
                }
                try {
                    mp.release()
                } catch (_: Exception) {
                }
            }
        }
    }
}
