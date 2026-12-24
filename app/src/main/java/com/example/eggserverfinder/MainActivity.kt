package com.example.eggserverfinder

import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.text.InputType
import android.view.Gravity
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import org.json.JSONArray

class MainActivity : Activity() {

    private lateinit var edtPlaceId: EditText
    private lateinit var edtCookie: EditText
    private lateinit var edtMaxPing: EditText
    private lateinit var spnPages: Spinner
    private lateinit var spnSort: Spinner
    private lateinit var txtPermStatus: TextView

    private lateinit var chkDiscordEnabled: CheckBox
    private lateinit var chkDiscordAutoOpen: CheckBox
    private lateinit var edtDiscordKeywords: EditText
    private lateinit var txtDiscordPerm: TextView
    private lateinit var txtDiscordLogs: TextView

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

        val prefs = getSharedPreferences("egghopper_prefs", MODE_PRIVATE)

        val scroll = ScrollView(this).apply {
            setBackgroundColor(Color.parseColor("#0B0F17"))
        }

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(44, 56, 44, 72)
        }
        scroll.addView(root)

        fun addLabel(text: String) {
            val tv = TextView(this).apply {
                this.text = text
                setTextColor(Color.parseColor("#CBD5E1"))
                textSize = 13f
                setPadding(0, 20, 0, 8)
            }
            root.addView(tv)
        }

        fun makeBoxBg(bgHex: String, borderHex: String): GradientDrawable {
            return GradientDrawable().apply {
                setColor(Color.parseColor(bgHex))
                setStroke(2, Color.parseColor(borderHex))
                cornerRadius = 12f
            }
        }

        fun styleInput(et: EditText) {
            et.setTextColor(Color.parseColor("#F1F5F9"))
            et.setHintTextColor(Color.parseColor("#64748B"))
            et.textSize = 14f
            et.setPadding(24, 20, 24, 20)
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
            textSize = 13f
            setPadding(0, 4, 0, 12)
        }
        root.addView(txtPermStatus)

        addLabel("Place ID")
        edtPlaceId = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_NUMBER
            setText(prefs.getString("placeId", "107778070777162"))
            styleInput(this)
        }
        root.addView(edtPlaceId)

        addLabel("Cookie .ROBLOSECURITY (ไม่บังคับ · ใช้เช็กคิว/ห้องตายก่อนเข้า)")
        edtCookie = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            hint = "_|WARNING:-DO-NOT-SHARE-THIS..."
            setText(prefs.getString("cookie", ""))
            styleInput(this)
        }
        root.addView(edtCookie)

        addLabel("Ping สูงสุด (ms)")
        edtMaxPing = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_NUMBER
            setText(prefs.getInt("maxPing", 100).toString())
            styleInput(this)
        }
        root.addView(edtMaxPing)

        addLabel("จำนวนหน้าที่สแกน")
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

        addLabel("รูปแบบจัดเรียง")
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

        val btnPerm = Button(this).apply {
            text = "1. ขอสิทธิ์แสดงทับแอปอื่น"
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
            btnPerm,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = 32 }
        )

        val btnStart = Button(this).apply {
            text = "2. เปิดแถบลอยและสลับเข้า Roblox"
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

        // --- Discord Notification Alert Section ---
        val discordTitle = TextView(this).apply {
            text = "ดักแจ้งเตือน Discord (ไม่ต้องใช้ Token)"
            setTextColor(Color.parseColor("#60A5FA"))
            textSize = 16f
            setPadding(0, 44, 0, 8)
        }
        root.addView(discordTitle)

        txtDiscordPerm = TextView(this).apply {
            textSize = 13f
            setPadding(0, 0, 0, 10)
        }
        root.addView(txtDiscordPerm)

        chkDiscordEnabled = CheckBox(this).apply {
            text = "เปิดดักแจ้งเตือนจากแอป Discord"
            setTextColor(Color.parseColor("#E2E8F0"))
            isChecked = prefs.getBoolean("discord_enabled", true)
        }
        root.addView(chkDiscordEnabled)

        chkDiscordAutoOpen = CheckBox(this).apply {
            text = "สั่งเปิด Roblox อัตโนมัติเมื่อตรงเงื่อนไข"
            setTextColor(Color.parseColor("#E2E8F0"))
            isChecked = prefs.getBoolean("discord_auto_open", false)
        }
        root.addView(chkDiscordAutoOpen)

        addLabel("คำค้นที่ต้องการเตือน (คั่นด้วย , เว้นว่าง = เตือนทั้งหมด)")
        edtDiscordKeywords = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_TEXT
            hint = "Butterfly Bloom, Slick Rick, Admin Abuse"
            setText(prefs.getString("discord_keywords", "Butterfly Bloom, Slick Rick, Admin Abuse"))
            styleInput(this)
        }
        root.addView(edtDiscordKeywords)

        val btnNotifAccess = Button(this).apply {
            text = "3. เปิดสิทธิ์เข้าถึงการแจ้งเตือน (Notification Access)"
            setTextColor(Color.WHITE)
            background = makeBoxBg("#1D4ED8", "#3B82F6")
            setOnClickListener {
                saveSettings()
                startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
            }
        }
        root.addView(
            btnNotifAccess,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = 20 }
        )

        val btnSaveDiscord = Button(this).apply {
            text = "บันทึกคำค้น Discord"
            setTextColor(Color.WHITE)
            background = makeBoxBg("#1E293B", "#475569")
            setOnClickListener {
                saveSettings()
                refreshStatusAndLogs()
                Toast.makeText(this@MainActivity, "บันทึกคำค้นแล้ว", Toast.LENGTH_SHORT).show()
            }
        }
        root.addView(
            btnSaveDiscord,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = 14 }
        )

        addLabel("ข้อความ Discord ล่าสุดที่ดักได้ (5 รายการ)")
        txtDiscordLogs = TextView(this).apply {
            setTextColor(Color.parseColor("#CBD5E1"))
            textSize = 11.5f
            setPadding(22, 18, 22, 18)
            background = makeBoxBg("#0F172A", "#334155")
        }
        root.addView(txtDiscordLogs)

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
                getSharedPreferences("egghopper_prefs", MODE_PRIVATE)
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
        root.addView(logBtns)

        setContentView(scroll)
        refreshStatusAndLogs()
    }

    override fun onResume() {
        super.onResume()
        refreshStatusAndLogs()
    }

    private fun isNotificationAccessGranted(): Boolean {
        val enabled = Settings.Secure.getString(contentResolver, "enabled_notification_listeners") ?: return false
        return enabled.contains(packageName)
    }

    private fun refreshStatusAndLogs() {
        val overlayOk = Settings.canDrawOverlays(this)
        txtPermStatus.text = if (overlayOk) {
            "สิทธิ์หน้าต่างลอย: อนุญาตแล้ว"
        } else {
            "สิทธิ์หน้าต่างลอย: ยังไม่ได้อนุญาต (กดปุ่ม 1)"
        }
        txtPermStatus.setTextColor(Color.parseColor(if (overlayOk) "#34D399" else "#FBBF24"))

        val notifOk = isNotificationAccessGranted()
        txtDiscordPerm.text = if (notifOk) {
            "สิทธิ์อ่านแจ้งเตือน Discord: อนุญาตแล้ว"
        } else {
            "สิทธิ์อ่านแจ้งเตือน Discord: ยังไม่ได้อนุญาต (กดปุ่ม 3)"
        }
        txtDiscordPerm.setTextColor(Color.parseColor(if (notifOk) "#34D399" else "#FBBF24"))

        val rawLogs = getSharedPreferences("egghopper_prefs", MODE_PRIVATE)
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

    private fun saveSettings() {
        val rawPlace = edtPlaceId.text.toString().trim()
        val cleanPlace = rawPlace.replace(Regex("[^0-9]"), "").ifEmpty { "107778070777162" }
        val cleanCookie = edtCookie.text.toString().replace("\r", "").replace("\n", "").trim()
        val maxPing = edtMaxPing.text.toString().toIntOrNull()?.coerceIn(10, 2000) ?: 100
        val maxPages = (spnPages.selectedItemPosition + 1).coerceIn(1, 7)
        val sortMode = sortValues.getOrElse(spnSort.selectedItemPosition) { "players_asc" }
        val keywords = edtDiscordKeywords.text.toString().replace("\r", "").replace("\n", "").trim()

        getSharedPreferences("egghopper_prefs", MODE_PRIVATE).edit()
            .putString("placeId", cleanPlace)
            .putString("cookie", cleanCookie)
            .putInt("maxPing", maxPing)
            .putInt("maxPages", maxPages)
            .putString("sortMode", sortMode)
            .putBoolean("discord_enabled", chkDiscordEnabled.isChecked)
            .putBoolean("discord_auto_open", chkDiscordAutoOpen.isChecked)
            .putString("discord_keywords", keywords)
            .apply()
    }
}
