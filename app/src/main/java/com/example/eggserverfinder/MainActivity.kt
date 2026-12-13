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
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast

class MainActivity : Activity() {

    private lateinit var edtPlaceId: EditText
    private lateinit var edtCookie: EditText
    private lateinit var edtMaxPing: EditText
    private lateinit var spnPages: Spinner
    private lateinit var spnSort: Spinner
    private lateinit var txtPermStatus: TextView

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
            setPadding(44, 56, 44, 56)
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
            setPadding(0, 4, 0, 16)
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
                val intent = Intent(
                    Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:$packageName")
                )
                startActivity(intent)
            }
        }
        val permLp = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = 36 }
        root.addView(btnPerm, permLp)

        val btnStart = Button(this).apply {
            text = "2. บันทึกและเปิดหน้าต่างลอย"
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
                val svc = Intent(this@MainActivity, OverlayService::class.java)
                startForegroundService(svc)
                Toast.makeText(this@MainActivity, "เปิดหน้าต่างลอยแล้ว", Toast.LENGTH_SHORT).show()
            }
        }
        val startLp = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = 20 }
        root.addView(btnStart, startLp)

        setContentView(scroll)
        refreshPermissionStatus()
    }

    override fun onResume() {
        super.onResume()
        refreshPermissionStatus()
    }

    private fun refreshPermissionStatus() {
        val granted = Settings.canDrawOverlays(this)
        txtPermStatus.text = if (granted) {
            "สถานะสิทธิ์หน้าต่างลอย: อนุญาตแล้ว"
        } else {
            "สถานะสิทธิ์หน้าต่างลอย: ยังไม่ได้อนุญาต (กดปุ่ม 1 ก่อน)"
        }
        txtPermStatus.setTextColor(
            Color.parseColor(if (granted) "#34D399" else "#FBBF24")
        )
    }

    private fun saveSettings() {
        val rawPlace = edtPlaceId.text.toString().trim()
        val cleanPlace = rawPlace.replace(Regex("[^0-9]"), "").ifEmpty { "107778070777162" }
        val cleanCookie = edtCookie.text.toString().replace("\r", "").replace("\n", "").trim()
        val maxPing = edtMaxPing.text.toString().toIntOrNull()?.coerceIn(10, 2000) ?: 100
        val maxPages = (spnPages.selectedItemPosition + 1).coerceIn(1, 7)
        val sortMode = sortValues.getOrElse(spnSort.selectedItemPosition) { "players_asc" }

        getSharedPreferences("egghopper_prefs", MODE_PRIVATE).edit()
            .putString("placeId", cleanPlace)
            .putString("cookie", cleanCookie)
            .putInt("maxPing", maxPing)
            .putInt("maxPages", maxPages)
            .putString("sortMode", sortMode)
            .apply()
    }
}
