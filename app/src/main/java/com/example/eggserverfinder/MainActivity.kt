package com.example.eggserverfinder

import android.annotation.SuppressLint
import android.app.Activity
import android.app.Dialog
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.webkit.CookieManager
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import org.json.JSONArray
import org.json.JSONObject

class MainActivity : Activity() {

    private data class KeywordRule(
        val word: String,
        val important: Boolean
    )

    private lateinit var edtPlaceId: EditText
    private lateinit var edtCookie: EditText
    private lateinit var edtMaxPing: EditText
    private lateinit var spnPages: Spinner
    private lateinit var spnSort: Spinner

    private lateinit var txtPermStatus: TextView
    private lateinit var btnPermOverlay: Button
    private lateinit var btnPermBattery: Button

    private lateinit var discordSection: LinearLayout
    private lateinit var chkDiscordEnabled: CheckBox
    private lateinit var chkDiscordAutoOpen: CheckBox
    private lateinit var txtDiscordPerm: TextView
    private lateinit var btnNotifAccess: Button
    private lateinit var txtAlarmCap: TextView
    private lateinit var seekAlarmCap: SeekBar
    private lateinit var edtNewKeyword: EditText
    private lateinit var keywordListContainer: LinearLayout
    private lateinit var txtDiscordLogs: TextView

    private val keywordRules = mutableListOf<KeywordRule>()

    private val sortValues = arrayOf("players_asc", "ping_asc", "players_desc", "default")
    private val sortLabels = arrayOf(
        "ผู้เล่น น้อย → มาก (Asc)",
        "Ping น้อย → มาก",
        "ผู้เล่น มาก → น้อย (Desc)",
        "ตามลำดับ API (Asc)"
    )

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        if (Build.VERSION.SDK_INT >= 33) {
            requestPermissions(arrayOf("android.permission.POST_NOTIFICATIONS"), 101)
        }

        val prefs = getSharedPreferences(DiscordAlertService.PREFS_NAME, MODE_PRIVATE)
        loadKeywordRules()

        val scroll = ScrollView(this).apply {
            setBackgroundColor(Color.parseColor("#0B0F17"))
        }

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(44, 56, 44, 72)
        }
        scroll.addView(root)

        fun addLabel(parent: LinearLayout, text: String) {
            val tv = TextView(this).apply {
                this.text = text
                setTextColor(Color.parseColor("#CBD5E1"))
                textSize = 13f
                setPadding(0, 20, 0, 8)
            }
            parent.addView(tv)
        }

        fun styleInput(et: EditText) {
            et.setTextColor(Color.parseColor("#F1F5F9"))
            et.setHintTextColor(Color.parseColor("#64748B"))
            et.textSize = 14f
            et.setPadding(24, 18, 24, 18)
            et.background = makeBoxBg("#0F172A", "#334155")
        }

        val title = TextView(this).apply {
            text = "EggHopper · Android Floating Overlay"
            setTextColor(Color.parseColor("#F8FAFC"))
            textSize = 19f
            setPadding(0, 0, 0, 8)
        }
        root.addView(title)

        txtPermStatus = TextView(this).apply {
            textSize = 12.5f
            setPadding(0, 4, 0, 8)
        }
        root.addView(txtPermStatus)

        addLabel(root, "Place ID")
        edtPlaceId = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_NUMBER
            setText(prefs.getString("placeId", "107778070777162"))
            styleInput(this)
        }
        root.addView(edtPlaceId)

        addLabel(root, "Cookie .ROBLOSECURITY (ไม่บังคับ · ใช้เช็กคิว/ห้องตายก่อนเข้า)")
        edtCookie = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            hint = "_|WARNING:-DO-NOT-SHARE-THIS..."
            setText(prefs.getString("cookie", ""))
            styleInput(this)
        }
        root.addView(edtCookie)

        val cookieBtns = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, 10, 0, 4)
        }
        val btnLoginCookie = Button(this).apply {
            text = "ล็อกอิน Roblox ดึง Cookie"
            isAllCaps = false
            textSize = 12f
            setTextColor(Color.WHITE)
            background = makeBoxBg("#1D4ED8", "#3B82F6")
            setOnClickListener { showRobloxLoginDialog() }
        }
        val btnClearCookie = Button(this).apply {
            text = "ล้าง Cookie"
            isAllCaps = false
            textSize = 12f
            setTextColor(Color.parseColor("#FCA5A5"))
            background = makeBoxBg("#3B1219", "#7F1D1D")
            setOnClickListener {
                edtCookie.setText("")
                getSharedPreferences(DiscordAlertService.PREFS_NAME, MODE_PRIVATE)
                    .edit().putString("cookie", "").apply()
                try {
                    val cm = CookieManager.getInstance()
                    cm.removeAllCookies(null)
                    cm.flush()
                } catch (_: Exception) {
                }
                Toast.makeText(
                    this@MainActivity,
                    "ล้าง Cookie แล้ว (จะเข้าห้องทันทีโดยไม่เช็กคิวก่อน)",
                    Toast.LENGTH_SHORT
                ).show()
            }
        }
        cookieBtns.addView(
            btnLoginCookie,
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1.8f).apply { rightMargin = 10 }
        )
        cookieBtns.addView(
            btnClearCookie,
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        )
        root.addView(cookieBtns)

        addLabel(root, "Ping สูงสุด (ms)")
        edtMaxPing = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_NUMBER
            setText(prefs.getInt("maxPing", 100).toString())
            styleInput(this)
        }
        root.addView(edtMaxPing)

        addLabel(root, "จำนวนหน้าที่สแกน")
        spnPages = Spinner(this).apply {
            background = makeBoxBg("#0F172A", "#334155")
            adapter = ArrayAdapter(
                this@MainActivity,
                android.R.layout.simple_spinner_dropdown_item,
                arrayOf("1 หน้า", "2 หน้า", "3 หน้า", "4 หน้า", "5 หน้า", "6 หน้า", "7 หน้า")
            )
            setSelection((prefs.getInt("maxPages", 3) - 1).coerceIn(0, 6))
        }
        root.addView(spnPages)

        addLabel(root, "รูปแบบจัดเรียง")
        spnSort = Spinner(this).apply {
            background = makeBoxBg("#0F172A", "#334155")
            adapter = ArrayAdapter(
                this@MainActivity,
                android.R.layout.simple_spinner_dropdown_item,
                sortLabels
            )
            val savedSort = prefs.getString("sortMode", "players_asc") ?: "players_asc"
            setSelection(sortValues.indexOf(savedSort).coerceAtLeast(0))
        }
        root.addView(spnSort)

        btnPermOverlay = Button(this).apply {
            text = "ขอสิทธิ์แสดงทับแอปอื่น"
            setTextColor(Color.WHITE)
            background = makeBoxBg("#1E293B", "#475569")
            setOnClickListener {
                startActivity(
                    Intent(
                        Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                        Uri.parse("package:$packageName")
                    )
                )
            }
        }
        root.addView(
            btnPermOverlay,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = 24 }
        )

        btnPermBattery = Button(this).apply {
            text = "อนุญาตทำงานเบื้องหลังไม่จำกัด (EggHopper)"
            setTextColor(Color.WHITE)
            background = makeBoxBg("#1E293B", "#475569")
            setOnClickListener {
                try {
                    startActivity(
                        Intent(
                            Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                            Uri.parse("package:$packageName")
                        )
                    )
                } catch (_: Exception) {
                    startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
                }
            }
        }
        root.addView(
            btnPermBattery,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = 12 }
        )

        val btnStart = Button(this).apply {
            text = "บันทึกและเปิดแถบลอย (สลับเข้า Roblox)"
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            background = makeBoxBg("#059669", "#10B981")
            setOnClickListener {
                saveSettings()
                if (!Settings.canDrawOverlays(this@MainActivity)) {
                    Toast.makeText(
                        this@MainActivity,
                        "กรุณากดอนุญาตแสดงทับแอปอื่นก่อน",
                        Toast.LENGTH_SHORT
                    ).show()
                    return@setOnClickListener
                }
                startForegroundService(Intent(this@MainActivity, OverlayService::class.java))
                val robloxLaunch = packageManager.getLaunchIntentForPackage("com.roblox.client")
                if (robloxLaunch != null) {
                    robloxLaunch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                    startActivity(robloxLaunch)
                } else {
                    moveTaskToBack(true)
                }
            }
        }
        root.addView(
            btnStart,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = 18 }
        )

        // --- Discord Section (hidden automatically if Discord is not installed) ---
        discordSection = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }

        val discordTitle = TextView(this).apply {
            text = "ดักแจ้งเตือน Discord"
            setTextColor(Color.parseColor("#60A5FA"))
            textSize = 16f
            setPadding(0, 40, 0, 6)
        }
        discordSection.addView(discordTitle)

        txtDiscordPerm = TextView(this).apply {
            textSize = 12.5f
            setPadding(0, 0, 0, 8)
        }
        discordSection.addView(txtDiscordPerm)

        btnNotifAccess = Button(this).apply {
            text = "เปิดสิทธิ์เข้าถึงการแจ้งเตือน (Notification Access)"
            setTextColor(Color.WHITE)
            background = makeBoxBg("#1D4ED8", "#3B82F6")
            setOnClickListener {
                saveSettings()
                startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
            }
        }
        discordSection.addView(
            btnNotifAccess,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = 12 }
        )

        val btnDiscordAppInfo = Button(this).apply {
            text = "เปิดตั้งค่า Discord (ตั้งแบตไม่จำกัด / Autostart)"
            setTextColor(Color.parseColor("#CBD5E1"))
            textSize = 12f
            background = makeBoxBg("#0F172A", "#334155")
            setOnClickListener {
                try {
                    startActivity(
                        Intent(
                            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                            Uri.parse("package:com.discord")
                        )
                    )
                } catch (_: Exception) {
                }
            }
        }
        discordSection.addView(
            btnDiscordAppInfo,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = 10 }
        )

        chkDiscordEnabled = CheckBox(this).apply {
            text = "เปิดดักแจ้งเตือนจากแอป Discord"
            setTextColor(Color.parseColor("#E2E8F0"))
            isChecked = prefs.getBoolean("discord_enabled", true)
            setOnCheckedChangeListener { _, _ -> saveSettings() }
        }
        discordSection.addView(chkDiscordEnabled)

        chkDiscordAutoOpen = CheckBox(this).apply {
            text = "คีย์เวิร์ดทั่วไป: เปิด Roblox อัตโนมัติด้วย (สำคัญเข้าเกมเสมอ)"
            setTextColor(Color.parseColor("#E2E8F0"))
            isChecked = prefs.getBoolean("discord_auto_open", false)
            setOnCheckedChangeListener { _, _ -> saveSettings() }
        }
        discordSection.addView(chkDiscordAutoOpen)

        // --- Alarm volume ceiling control ---
        val savedCap = prefs.getInt(DiscordAlertService.PREF_ALARM_CAP_PCT, 60).coerceIn(0, 100)
        val alarmBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(22, 18, 22, 18)
            background = makeBoxBg("#0F172A", "#334155")
        }

        txtAlarmCap = TextView(this).apply {
            setTextColor(Color.parseColor("#E2E8F0"))
            textSize = 12.5f
            setPadding(0, 0, 0, 8)
        }
        alarmBox.addView(txtAlarmCap)

        seekAlarmCap = SeekBar(this).apply {
            max = 100
            progress = savedCap
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar?, value: Int, fromUser: Boolean) {
                    updateAlarmCapLabel(value)
                }
                override fun onStartTrackingTouch(sb: SeekBar?) {}
                override fun onStopTrackingTouch(sb: SeekBar?) {
                    val v = (sb?.progress ?: 60).coerceIn(0, 100)
                    getSharedPreferences(DiscordAlertService.PREFS_NAME, MODE_PRIVATE)
                        .edit()
                        .putInt(DiscordAlertService.PREF_ALARM_CAP_PCT, v)
                        .apply()
                    updateAlarmCapLabel(v)
                }
            })
        }
        alarmBox.addView(seekAlarmCap)

        val alarmBtns = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, 12, 0, 0)
        }
        val btnTestSound = Button(this).apply {
            text = "ทดสอบเสียง (1 รอบ)"
            isAllCaps = false
            textSize = 12f
            setTextColor(Color.WHITE)
            background = makeBoxBg("#1E293B", "#3B82F6")
            setOnClickListener {
                val cap = seekAlarmCap.progress.coerceIn(0, 100)
                getSharedPreferences(DiscordAlertService.PREFS_NAME, MODE_PRIVATE)
                    .edit()
                    .putInt(DiscordAlertService.PREF_ALARM_CAP_PCT, cap)
                    .apply()
                updateAlarmCapLabel(cap)
                when {
                    cap == 0 -> Toast.makeText(
                        this@MainActivity,
                        "เพดานเสียงเป็น 0% (ปิดเสียง)",
                        Toast.LENGTH_SHORT
                    ).show()
                    getSystemAlarmPct() == 0 -> Toast.makeText(
                        this@MainActivity,
                        "เสียงปลุกในเครื่องเป็น 0% กรุณาเพิ่มระดับเสียงปลุกก่อน",
                        Toast.LENGTH_SHORT
                    ).show()
                    else -> DiscordAlertService.playImportantAlertSound(this@MainActivity, loops = 1)
                }
            }
        }
        val btnStopSound = Button(this).apply {
            text = "หยุดเสียง"
            isAllCaps = false
            textSize = 12f
            setTextColor(Color.parseColor("#FCA5A5"))
            background = makeBoxBg("#3B1219", "#7F1D1D")
            setOnClickListener {
                DiscordAlertService.stopAlertSound()
            }
        }
        alarmBtns.addView(
            btnTestSound,
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1.5f).apply { rightMargin = 10 }
        )
        alarmBtns.addView(
            btnStopSound,
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        )
        alarmBox.addView(alarmBtns)

        discordSection.addView(
            alarmBox,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = 12 }
        )
        updateAlarmCapLabel(savedCap)

        addLabel(discordSection, "เพิ่มคีย์เวิร์ด (★ สำคัญ = เสียง MP3 วน 3 ครั้ง + สแกนเข้าเกมทันที)")
        edtNewKeyword = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_TEXT
            hint = "พิมพ์ชื่ออีเวนต์หรือชื่อไข่ทีละคำ..."
            styleInput(this)
        }
        discordSection.addView(edtNewKeyword)

        val addBtns = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, 10, 0, 14)
        }
        val btnAddNormal = Button(this).apply {
            text = "+ เพิ่ม (ทั่วไป)"
            setTextColor(Color.WHITE)
            background = makeBoxBg("#1E293B", "#3B82F6")
            setOnClickListener { addKeyword(important = false) }
        }
        val btnAddImportant = Button(this).apply {
            text = "+ เพิ่ม (★ สำคัญ)"
            setTextColor(Color.WHITE)
            background = makeBoxBg("#B45309", "#F59E0B")
            setOnClickListener { addKeyword(important = true) }
        }
        addBtns.addView(
            btnAddNormal,
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { rightMargin = 10 }
        )
        addBtns.addView(
            btnAddImportant,
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        )
        discordSection.addView(addBtns)

        addLabel(discordSection, "คีย์เวิร์ดทั้งหมด (แตะป้ายเพื่อสลับ ทั่วไป ↔ ★ สำคัญ)")
        keywordListContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        discordSection.addView(keywordListContainer)

        addLabel(discordSection, "ข้อความ Discord ล่าสุดที่ดักได้ (5 รายการ)")
        txtDiscordLogs = TextView(this).apply {
            setTextColor(Color.parseColor("#CBD5E1"))
            textSize = 11.5f
            setPadding(22, 18, 22, 18)
            background = makeBoxBg("#0F172A", "#334155")
        }
        discordSection.addView(txtDiscordLogs)

        val logBtns = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, 12, 0, 0)
        }
        val btnRefreshLog = Button(this).apply {
            text = "รีเฟรชรายการ"
            setTextColor(Color.WHITE)
            background = makeBoxBg("#1E293B", "#475569")
            setOnClickListener { refreshStatusAndLogs() }
        }
        val btnClearLog = Button(this).apply {
            text = "ล้างรายการ"
            setTextColor(Color.parseColor("#FCA5A5"))
            background = makeBoxBg("#1E293B", "#475569")
            setOnClickListener {
                getSharedPreferences(DiscordAlertService.PREFS_NAME, MODE_PRIVATE)
                    .edit().putString("discord_logs", "[]").apply()
                refreshStatusAndLogs()
            }
        }
        logBtns.addView(
            btnRefreshLog,
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { rightMargin = 12 }
        )
        logBtns.addView(
            btnClearLog,
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        )
        discordSection.addView(logBtns)

        root.addView(discordSection)

        setContentView(scroll)
        renderKeywordList()
        refreshStatusAndLogs()
    }

    override fun onResume() {
        super.onResume()
        refreshStatusAndLogs()
    }

    private fun getSystemAlarmPct(): Int {
        val am = getSystemService(AUDIO_SERVICE) as AudioManager
        val max = am.getStreamMaxVolume(AudioManager.STREAM_ALARM).coerceAtLeast(1)
        val cur = am.getStreamVolume(AudioManager.STREAM_ALARM)
        return (cur * 100) / max
    }

    private fun updateAlarmCapLabel(capPct: Int) {
        val sysPct = getSystemAlarmPct()
        val note = when {
            capPct == 0 -> "ปิดเสียง"
            sysPct == 0 -> "เสียงปลุกเครื่องปิดอยู่"
            sysPct > capPct -> "ลดเหลือไม่เกิน $capPct%"
            else -> "ดังตามเครื่อง $sysPct%"
        }
        txtAlarmCap.text = "เพดานเสียงแจ้งเตือน (Alarm): $capPct%  ·  ปลุกเครื่อง: $sysPct% ($note)"
    }

    private fun makeBoxBg(bgHex: String, borderHex: String): GradientDrawable {
        return GradientDrawable().apply {
            setColor(Color.parseColor(bgHex))
            setStroke(2, Color.parseColor(borderHex))
            cornerRadius = 10f
        }
    }

    private fun isPackageInstalled(pkg: String): Boolean {
        return try {
            if (Build.VERSION.SDK_INT >= 33) {
                packageManager.getPackageInfo(pkg, PackageManager.PackageInfoFlags.of(0))
            } else {
                @Suppress("DEPRECATION")
                packageManager.getPackageInfo(pkg, 0)
            }
            true
        } catch (_: Exception) {
            false
        }
    }

    private fun isIgnoringBatteryOpt(): Boolean {
        val pm = getSystemService(POWER_SERVICE) as PowerManager
        return pm.isIgnoringBatteryOptimizations(packageName)
    }

    private fun isNotificationAccessGranted(): Boolean {
        val enabled = Settings.Secure.getString(contentResolver, "enabled_notification_listeners") ?: return false
        return enabled.contains(packageName)
    }

    private fun loadKeywordRules() {
        keywordRules.clear()
        val prefs = getSharedPreferences(DiscordAlertService.PREFS_NAME, MODE_PRIVATE)
        val v2 = prefs.getString("discord_keywords_v2", null)
        if (v2 != null) {
            try {
                val arr = JSONArray(v2)
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val w = o.optString("word", "").trim()
                    if (w.isNotEmpty()) {
                        keywordRules.add(KeywordRule(w, o.optBoolean("important", false)))
                    }
                }
            } catch (_: Exception) {
            }
            return
        }

        // One-time migration from legacy comma-separated keywords
        val legacy = prefs.getString("discord_keywords", "Butterfly Bloom, Slick Rick, Admin Abuse") ?: ""
        legacy.split(",")
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .forEach { keywordRules.add(KeywordRule(it, false)) }
        persistKeywordRules()
    }

    private fun persistKeywordRules() {
        val arr = JSONArray()
        for (rule in keywordRules) {
            arr.put(JSONObject().apply {
                put("word", rule.word)
                put("important", rule.important)
            })
        }
        getSharedPreferences(DiscordAlertService.PREFS_NAME, MODE_PRIVATE).edit()
            .putString("discord_keywords_v2", arr.toString())
            .apply()
    }

    private fun addKeyword(important: Boolean) {
        val word = edtNewKeyword.text.toString().replace("\r", "").replace("\n", "").trim()
        if (word.isEmpty()) {
            Toast.makeText(this, "กรุณาพิมพ์คีย์เวิร์ดก่อน", Toast.LENGTH_SHORT).show()
            return
        }
        val existsIdx = keywordRules.indexOfFirst { it.word.equals(word, ignoreCase = true) }
        if (existsIdx >= 0) {
            keywordRules[existsIdx] = KeywordRule(keywordRules[existsIdx].word, important)
        } else {
            keywordRules.add(KeywordRule(word, important))
        }
        edtNewKeyword.setText("")
        persistKeywordRules()
        renderKeywordList()
    }

    private fun renderKeywordList() {
        keywordListContainer.removeAllViews()
        if (keywordRules.isEmpty()) {
            val emptyTv = TextView(this).apply {
                text = "ยังไม่มีคีย์เวิร์ด (ว่าง = แจ้งเตือนทุกข้อความจาก Discord)"
                setTextColor(Color.parseColor("#94A3B8"))
                textSize = 12f
                setPadding(18, 16, 18, 16)
                background = makeBoxBg("#0F172A", "#334155")
            }
            keywordListContainer.addView(emptyTv)
            return
        }

        for (i in keywordRules.indices) {
            val rule = keywordRules[i]
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(18, 10, 14, 10)
                background = makeBoxBg(
                    if (rule.important) "#2D1E07" else "#0F172A",
                    if (rule.important) "#F59E0B" else "#334155"
                )
            }

            val badgeBtn = Button(this).apply {
                text = if (rule.important) "★ สำคัญ" else "ทั่วไป"
                isAllCaps = false
                textSize = 11f
                setTextColor(Color.WHITE)
                setPadding(16, 6, 16, 6)
                minWidth = 0
                minimumWidth = 0
                minHeight = 0
                minimumHeight = 0
                background = makeBoxBg(
                    if (rule.important) "#B45309" else "#1E293B",
                    if (rule.important) "#F59E0B" else "#475569"
                )
                setOnClickListener {
                    keywordRules[i] = rule.copy(important = !rule.important)
                    persistKeywordRules()
                    renderKeywordList()
                }
            }

            val wordTv = TextView(this).apply {
                text = rule.word
                setTextColor(Color.parseColor("#F1F5F9"))
                textSize = 13f
                setPadding(18, 0, 12, 0)
            }

            val delBtn = Button(this).apply {
                text = "ลบ"
                isAllCaps = false
                textSize = 11f
                setTextColor(Color.parseColor("#FCA5A5"))
                setPadding(18, 6, 18, 6)
                minWidth = 0
                minimumWidth = 0
                minHeight = 0
                minimumHeight = 0
                background = makeBoxBg("#3B1219", "#7F1D1D")
                setOnClickListener {
                    keywordRules.removeAt(i)
                    persistKeywordRules()
                    renderKeywordList()
                }
            }

            row.addView(badgeBtn)
            row.addView(wordTv, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            row.addView(delBtn)

            keywordListContainer.addView(
                row,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = 8 }
            )
        }
    }

    private fun refreshStatusAndLogs() {
        val overlayOk = Settings.canDrawOverlays(this)
        val batteryOk = isIgnoringBatteryOpt()
        val hasDiscord = isPackageInstalled("com.discord")
        val notifOk = isNotificationAccessGranted()

        btnPermOverlay.visibility = if (overlayOk) View.GONE else View.VISIBLE
        btnPermBattery.visibility = if (batteryOk) View.GONE else View.VISIBLE

        val summary = mutableListOf<String>()
        summary.add(if (overlayOk) "✓ หน้าต่างลอย" else "• หน้าต่างลอย (ยังไม่อนุญาต)")
        summary.add(if (batteryOk) "✓ แบตไม่จำกัด" else "• แบต (ยังไม่เปิด)")
        txtPermStatus.text = summary.joinToString("  |  ")
        txtPermStatus.setTextColor(Color.parseColor(if (overlayOk && batteryOk) "#34D399" else "#FBBF24"))

        // Hide entire Discord section if Discord is not installed
        discordSection.visibility = if (hasDiscord) View.VISIBLE else View.GONE
        if (!hasDiscord) return

        btnNotifAccess.visibility = if (notifOk) View.GONE else View.VISIBLE
        txtDiscordPerm.text = if (notifOk) {
            "✓ สิทธิ์อ่านแจ้งเตือน Discord: พร้อมใช้งาน"
        } else {
            "• สิทธิ์อ่านแจ้งเตือน Discord: ยังไม่ได้อนุญาต"
        }
        txtDiscordPerm.setTextColor(Color.parseColor(if (notifOk) "#34D399" else "#FBBF24"))

        updateAlarmCapLabel(seekAlarmCap.progress.coerceIn(0, 100))

        val rawLogs = getSharedPreferences(DiscordAlertService.PREFS_NAME, MODE_PRIVATE)
            .getString("discord_logs", "[]") ?: "[]"
        val arr = try {
            JSONArray(rawLogs)
        } catch (_: Exception) {
            JSONArray()
        }
        if (arr.length() == 0) {
            txtDiscordLogs.text = "ยังไม่มีข้อความ Discord เข้ามา\n(ลองให้แจ้งเตือนเด้ง 1 ครั้งแล้วกดรีเฟรช)"
        } else {
            val sb = StringBuilder()
            for (i in 0 until arr.length()) {
                if (i > 0) sb.append("\n\n")
                sb.append(arr.optString(i))
            }
            txtDiscordLogs.text = sb.toString()
        }
    }

    private fun sanitizeCookieValue(raw: String): String {
        return raw
            .replace("\r", "")
            .replace("\n", "")
            .trim()
            .trim('"')
            .removePrefix(".ROBLOSECURITY=")
            .trim()
    }

    private fun extractRobloSecurityCookie(): String? {
        val cm = CookieManager.getInstance()
        try {
            cm.flush()
        } catch (_: Exception) {
        }
        val candidates = listOf(
            cm.getCookie("https://www.roblox.com"),
            cm.getCookie("https://roblox.com")
        )
        for (header in candidates) {
            if (header.isNullOrBlank()) continue
            val parts = header.split(";")
            for (part in parts) {
                val trimmed = part.trim()
                if (trimmed.startsWith(".ROBLOSECURITY=")) {
                    val value = sanitizeCookieValue(trimmed)
                    if (value.length > 40) return value
                }
            }
        }
        return null
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun showRobloxLoginDialog() {
        val dialog = Dialog(this, android.R.style.Theme_DeviceDefault_NoActionBar_Fullscreen)
        dialog.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)

        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#0B0F17"))
        }

        val topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(24, 20, 20, 16)
            setBackgroundColor(Color.parseColor("#0F172A"))
        }

        val txtHint = TextView(this).apply {
            text = "ล็อกอิน Roblox แล้วระบบจะดึง Cookie ให้เอง"
            setTextColor(Color.parseColor("#E2E8F0"))
            textSize = 12.5f
        }

        var captured = false
        val webView = WebView(this)

        fun tryCaptureCookie(showMissingToast: Boolean) {
            if (captured) return
            val found = extractRobloSecurityCookie()
            if (found != null) {
                captured = true
                edtCookie.setText(found)
                getSharedPreferences(DiscordAlertService.PREFS_NAME, MODE_PRIVATE)
                    .edit().putString("cookie", found).apply()
                Toast.makeText(
                    this@MainActivity,
                    "ดึงและบันทึก Cookie สำเร็จแล้ว",
                    Toast.LENGTH_SHORT
                ).show()
                dialog.dismiss()
            } else if (showMissingToast) {
                Toast.makeText(
                    this@MainActivity,
                    "ยังไม่พบ Cookie กรุณาล็อกอินให้เสร็จก่อน",
                    Toast.LENGTH_SHORT
                ).show()
            }
        }

        val btnGrab = Button(this).apply {
            text = "ดึง Cookie"
            isAllCaps = false
            textSize = 11.5f
            setTextColor(Color.WHITE)
            setPadding(20, 8, 20, 8)
            minWidth = 0
            minimumWidth = 0
            minHeight = 0
            minimumHeight = 0
            background = makeBoxBg("#059669", "#10B981")
            setOnClickListener { tryCaptureCookie(showMissingToast = true) }
        }

        val btnClose = Button(this).apply {
            text = "ปิด"
            isAllCaps = false
            textSize = 11.5f
            setTextColor(Color.parseColor("#FCA5A5"))
            setPadding(20, 8, 20, 8)
            minWidth = 0
            minimumWidth = 0
            minHeight = 0
            minimumHeight = 0
            background = makeBoxBg("#3B1219", "#7F1D1D")
            setOnClickListener { dialog.dismiss() }
        }

        topBar.addView(txtHint, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        topBar.addView(
            btnGrab,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { rightMargin = 10 }
        )
        topBar.addView(btnClose)
        container.addView(topBar)

        val cm = CookieManager.getInstance()
        cm.setAcceptCookie(true)
        cm.setAcceptThirdPartyCookies(webView, true)

        webView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            @Suppress("DEPRECATION")
            databaseEnabled = true
            loadWithOverviewMode = true
            useWideViewPort = true
            setSupportZoom(true)
            builtInZoomControls = true
            displayZoomControls = false
            allowFileAccess = false
            allowContentAccess = false
        }

        webView.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                val scheme = request?.url?.scheme?.lowercase() ?: return false
                // ป้องกันเด้งออกแอป Roblox หรือ error ERR_UNKNOWN_URL_SCHEME ระหว่างล็อกอิน
                return scheme != "http" && scheme != "https"
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                super.onPageFinished(view, url)
                val safeUrl = url.orEmpty().lowercase()
                if (safeUrl.contains("roblox.com") && !safeUrl.contains("/login")) {
                    tryCaptureCookie(showMissingToast = false)
                }
            }
        }

        container.addView(
            webView,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                0,
                1f
            )
        )

        dialog.setContentView(container)
        dialog.setOnDismissListener {
            try {
                webView.stopLoading()
                webView.destroy()
            } catch (_: Exception) {
            }
        }
        dialog.show()
        // ล้างเซสชันเก่าใน WebView ก่อนหน้า เพื่อป้องกันการดึง Cookie ตัวเก่าที่หมดอายุ (HTTP 401)
        cm.removeAllCookies {
            cm.flush()
            runOnUiThread {
                if (dialog.isShowing && !captured) {
                    webView.loadUrl("https://www.roblox.com/login")
                }
            }
        }
    }

    private fun saveSettings() {
        val rawPlace = edtPlaceId.text.toString().trim()
        val cleanPlace = rawPlace.replace(Regex("[^0-9]"), "").ifEmpty { "107778070777162" }
        val cleanCookie = sanitizeCookieValue(edtCookie.text.toString())
        val maxPing = edtMaxPing.text.toString().toIntOrNull()?.coerceIn(10, 2000) ?: 100
        val maxPages = (spnPages.selectedItemPosition + 1).coerceIn(1, 7)
        val sortMode = sortValues.getOrElse(spnSort.selectedItemPosition) { "players_asc" }
        val alarmCap = seekAlarmCap.progress.coerceIn(0, 100)

        getSharedPreferences(DiscordAlertService.PREFS_NAME, MODE_PRIVATE).edit()
            .putString("placeId", cleanPlace)
            .putString("cookie", cleanCookie)
            .putInt("maxPing", maxPing)
            .putInt("maxPages", maxPages)
            .putString("sortMode", sortMode)
            .putBoolean("discord_enabled", chkDiscordEnabled.isChecked)
            .putBoolean("discord_auto_open", chkDiscordAutoOpen.isChecked)
            .putInt(DiscordAlertService.PREF_ALARM_CAP_PCT, alarmCap)
            .apply()
    }
}
