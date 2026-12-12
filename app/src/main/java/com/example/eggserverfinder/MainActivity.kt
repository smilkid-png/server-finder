package com.example.eggserverfinder

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.text.InputType
import android.widget.*
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import kotlin.concurrent.thread

data class RobloxServer(
    val id: String,
    val playing: Int,
    val maxPlayers: Int,
    val ping: Int
)

class MainActivity : Activity() {

    companion object {
        private const val DEFAULT_PLACE_ID = "114667206840982"
        private const val COOLDOWN_MS = 5 * 60 * 1000L
        private const val PREF_HISTORY = "joined_servers_history"
        private const val PREF_SETTINGS = "app_settings"
    }

    private lateinit var etPlaceId: EditText
    private lateinit var etCookie: EditText
    private lateinit var spinnerSort: Spinner
    private lateinit var btnFindJoin: Button
    private lateinit var btnCopyJob: Button
    private lateinit var btnClearHistory: Button
    private lateinit var tvStatus: TextView

    private var lastJobId: String = ""

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        try {
            val settingsPrefs = getSharedPreferences(PREF_SETTINGS, Context.MODE_PRIVATE)

            val scrollView = ScrollView(this)
            val layout = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(48, 120, 48, 48)
            }

            val tvTitle = TextView(this).apply {
                text = "Egg Server Finder (601-700)"
                textSize = 20f
                setPadding(0, 0, 0, 24)
            }

            etPlaceId = EditText(this).apply {
                hint = "Place ID"
                setText(settingsPrefs.getString("place_id", DEFAULT_PLACE_ID))
            }

            etCookie = EditText(this).apply {
                hint = "Cookie (.ROBLOSECURITY) - ใส่เมื่อจำเป็น"
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
                setText(settingsPrefs.getString("cookie", ""))
            }

            spinnerSort = Spinner(this).apply {
                adapter = ArrayAdapter(
                    this@MainActivity,
                    android.R.layout.simple_spinner_dropdown_item,
                    listOf("Desc (มากไปน้อย - 601-700 คนจะน้อย)", "Asc (น้อยไปมาก)")
                )
            }

            btnFindJoin = Button(this).apply {
                text = "ค้นหาและเข้าเซิร์ฟเวอร์ (601-700)"
            }

            btnCopyJob = Button(this).apply {
                text = "คัดลอก Job ID ล่าสุด"
                isEnabled = false
            }

            btnClearHistory = Button(this).apply {
                text = "ล้างประวัติกันเข้าซ้ำ 5 นาที"
            }

            tvStatus = TextView(this).apply {
                text = "พร้อมทำงาน..."
                textSize = 15f
                setPadding(0, 32, 0, 0)
            }

            layout.addView(tvTitle)
            layout.addView(etPlaceId)
            layout.addView(etCookie)
            layout.addView(spinnerSort)
            layout.addView(btnFindJoin)
            layout.addView(btnCopyJob)
            layout.addView(btnClearHistory)
            layout.addView(tvStatus)

            scrollView.addView(layout)
            setContentView(scrollView)

            btnFindJoin.setOnClickListener {
                val placeId = etPlaceId.text.toString().trim().ifEmpty { DEFAULT_PLACE_ID }
                val cookie = etCookie.text.toString().trim()
                val sortOrder = if (spinnerSort.selectedItemPosition == 0) "Desc" else "Asc"

                settingsPrefs.edit()
                    .putString("place_id", placeId)
                    .putString("cookie", cookie)
                    .apply()

                startServerSearch(placeId, cookie, sortOrder)
            }

            btnCopyJob.setOnClickListener {
                if (lastJobId.isNotEmpty()) {
                    val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    clipboard.setPrimaryClip(ClipData.newPlainText("Roblox Job ID", lastJobId))
                    Toast.makeText(this, "คัดลอก Job ID แล้ว", Toast.LENGTH_SHORT).show()
                }
            }

            btnClearHistory.setOnClickListener {
                getSharedPreferences(PREF_HISTORY, Context.MODE_PRIVATE).edit().clear().apply()
                updateStatus("ล้างประวัติคูลดาวน์ 5 นาทีเรียบร้อยแล้ว")
            }
        } catch (e: Throwable) {
            setContentView(TextView(this).apply {
                text = "Startup Error: ${e.message}\n${e.stackTraceToString()}"
                setPadding(48, 120, 48, 48)
            })
        }
    }

    private fun startServerSearch(placeId: String, cookie: String, sortOrder: String) {
        btnFindJoin.isEnabled = false
        updateStatus("กำลังเริ่มดึงข้อมูลเซิร์ฟเวอร์ ($sortOrder)...")

        thread {
            try {
                val allServers = mutableListOf<RobloxServer>()
                var cursor: String? = null
                var page = 1
                var retry429 = 0

                while (page <= 7) {
                    updateStatus("กำลังโหลดหน้าที่ $page / 7 ...")

                    val urlStr = buildString {
                        append("https://games.roblox.com/v1/games/")
                        append(placeId)
                        append("/servers/Public?sortOrder=")
                        append(sortOrder)
                        append("&excludeFullGames=true&limit=100")
                        if (!cursor.isNullOrEmpty()) {
                            append("&cursor=").append(Uri.encode(cursor))
                        }
                    }

                    val (code, body) = httpGet(urlStr, cookie)
                    if (code == 401) {
                        throw Exception("ต้องใส่ Cookie (.ROBLOSECURITY) เนื่องจาก Roblox บังคับล็อกอิน (HTTP 401)")
                    } else if (code == 429) {
                        if (retry429 < 3) {
                            retry429++
                            updateStatus("ติด Rate Limit (429) รอ 3 วินาที แล้วลองใหม่ ($retry429/3)...")
                            Thread.sleep(3000)
                            continue
                        } else {
                            throw Exception("ยิงคำขอถี่เกินไป (HTTP 429) กรุณารอสักครู่แล้วกดใหม่")
                        }
                    } else if (code != 200) {
                        throw Exception("ดึงข้อมูลไม่สำเร็จ HTTP Code: $code")
                    }

                    retry429 = 0
                    val json = JSONObject(body)
                    val dataArray = json.optJSONArray("data")
                    if (dataArray != null) {
                        for (i in 0 until dataArray.length()) {
                            val obj = dataArray.getJSONObject(i)
                            val id = obj.optString("id", "")
                            if (id.isNotEmpty()) {
                                val playing = if (obj.isNull("playing")) 999 else obj.optInt("playing", 999)
                                val maxPlayers = if (obj.isNull("maxPlayers")) 0 else obj.optInt("maxPlayers", 0)
                                val ping = if (obj.isNull("ping")) 9999 else obj.optInt("ping", 9999)
                                allServers.add(RobloxServer(id, playing, maxPlayers, ping))
                            }
                        }
                    }

                    cursor = if (json.isNull("nextPageCursor")) null else json.optString("nextPageCursor")
                    if (cursor.isNullOrEmpty()) break

                    page++
                    Thread.sleep(450)
                }

                if (allServers.isEmpty()) {
                    throw Exception("ไม่พบเซิร์ฟเวอร์สาธารณะเลย")
                }

                val targetRange = if (allServers.size > 600) {
                    allServers.subList(600, minOf(700, allServers.size))
                } else {
                    updateStatus("พบทั้งหมด ${allServers.size} ห้อง (ไม่ถึง 601) กำลังคัดจาก 100 ห้องท้ายสุด...")
                    allServers.takeLast(100)
                }

                val historyPrefs = getSharedPreferences(PREF_HISTORY, Context.MODE_PRIVATE)
                val now = System.currentTimeMillis()
                val editor = historyPrefs.edit()
                val recentIds = mutableSetOf<String>()

                for ((key, value) in historyPrefs.all) {
                    val time = (value as? Long) ?: 0L
                    if (now - time < COOLDOWN_MS) {
                        recentIds.add(key)
                    } else {
                        editor.remove(key)
                    }
                }
                editor.apply()

                val bestServer = targetRange
                    .filter { it.playing < it.maxPlayers && !recentIds.contains(it.id) }
                    .sortedWith(compareBy<RobloxServer> { it.playing }.thenBy { it.ping })
                    .firstOrNull()
                    ?: throw Exception("ไม่พบห้องที่ว่างและไม่ซ้ำใน 5 นาที (จากช่วงเป้าหมาย ${targetRange.size} ห้อง)")

                historyPrefs.edit().putLong(bestServer.id, now).apply()
                lastJobId = bestServer.id

                updateStatus(
                    "พบห้องที่เหมาะสม!\n" +
                    "Job ID: ${bestServer.id}\n" +
                    "คน: ${bestServer.playing}/${bestServer.maxPlayers}\n" +
                    "Ping: ${bestServer.ping} ms\n" +
                    "กำลังเปิด Roblox..."
                )

                runOnUiThread {
                    btnCopyJob.isEnabled = true
                    joinRobloxServer(placeId, bestServer.id)
                }

            } catch (e: Exception) {
                updateStatus("เกิดข้อผิดพลาด: ${e.message}")
            } finally {
                runOnUiThread { btnFindJoin.isEnabled = true }
            }
        }
    }

    private fun joinRobloxServer(placeId: String, jobId: String) {
        val deepLink = "roblox://experiences/start?placeId=$placeId&gameInstanceId=$jobId"
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(deepLink))
        try {
            startActivity(intent)
        } catch (e: Exception) {
            Toast.makeText(this, "ไม่พบแอป Roblox ในเครื่อง", Toast.LENGTH_LONG).show()
        }
    }

    private fun httpGet(urlStr: String, cookie: String): Pair<Int, String> {
        val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 12000
            readTimeout = 12000
            setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36")
            setRequestProperty("Accept", "application/json")
            if (cookie.isNotEmpty()) {
                setRequestProperty("Cookie", ".ROBLOSECURITY=$cookie")
            }
        }

        return try {
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val body = stream?.let {
                BufferedReader(InputStreamReader(it)).use { reader -> reader.readText() }
            } ?: ""
            Pair(code, body)
        } finally {
            conn.disconnect()
        }
    }

    private fun updateStatus(msg: String) {
        runOnUiThread { tvStatus.text = msg }
    }
}
