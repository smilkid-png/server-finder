package com.example.eggserverfinder

import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.ServiceInfo
import android.graphics.Color
import android.graphics.PixelFormat
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.Settings
import android.text.InputType
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.webkit.CookieManager
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.*
import org.json.JSONArray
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

data class HttpResult(
    val code: Int,
    val body: String,
    val retryAfterSec: Long
)

object ServerHelper {
    const val DEFAULT_PLACE_ID = "114667206840982"
    const val COOLDOWN_MS = 5 * 60 * 1000L     // กันเข้าซ้ำ 5 นาที
    const val CACHE_VALID_MS = 3 * 60 * 1000L  // จำห้องที่โหลดไว้ 3 นาที
    const val PREF_HISTORY = "joined_servers_history"
    const val PREF_SETTINGS = "app_settings"
    const val PREF_CACHE = "server_list_cache"

    fun getActiveHistoryIds(context: Context): Set<String> {
        val prefs = context.getSharedPreferences(PREF_HISTORY, Context.MODE_PRIVATE)
        val now = System.currentTimeMillis()
        val editor = prefs.edit()
        val recentIds = mutableSetOf<String>()
        for ((key, value) in prefs.all) {
            val time = (value as? Long) ?: 0L
            if (now - time < COOLDOWN_MS) {
                recentIds.add(key)
            } else {
                editor.remove(key)
            }
        }
        editor.apply()
        return recentIds
    }

    fun markServerJoined(context: Context, jobId: String) {
        context.getSharedPreferences(PREF_HISTORY, Context.MODE_PRIVATE)
            .edit()
            .putLong(jobId, System.currentTimeMillis())
            .apply()
    }

    fun filterAvailableServers(
        context: Context,
        servers: List<RobloxServer>,
        sortOrder: String
    ): List<RobloxServer> {
        val recentIds = getActiveHistoryIds(context)
        val available = servers.filter { it.playing < it.maxPlayers && !recentIds.contains(it.id) }
        return if (sortOrder == "Asc") {
            // โหมด Asc: เรียงตามหน้า 1 -> 7 (คนน้อยสุดอยู่หน้าแรก และแต่ละหน้าเรียง Ping น้อยสุดไว้แล้ว)
            available
        } else {
            available.sortedWith(compareBy<RobloxServer> { it.playing }.thenBy { it.ping })
        }
    }

    fun loadValidCache(context: Context, placeId: String, sortOrder: String): List<RobloxServer> {
        val prefs = context.getSharedPreferences(PREF_CACHE, Context.MODE_PRIVATE)
        val now = System.currentTimeMillis()
        val cachedPlace = prefs.getString("place_id", "") ?: ""
        val cachedSort = prefs.getString("sort_order", "") ?: ""
        val cachedTime = prefs.getLong("cache_time", 0L)
        val cachedJson = prefs.getString("servers_json", "") ?: ""

        if (cachedPlace == placeId && cachedSort == sortOrder &&
            now - cachedTime < CACHE_VALID_MS && cachedJson.isNotEmpty()
        ) {
            return parseServerJson(cachedJson)
        }
        return emptyList()
    }

    fun saveCache(context: Context, placeId: String, sortOrder: String, servers: List<RobloxServer>) {
        val prefs = context.getSharedPreferences(PREF_CACHE, Context.MODE_PRIVATE)
        val arr = JSONArray()
        for (s in servers) {
            arr.put(JSONObject().apply {
                put("id", s.id)
                put("playing", s.playing)
                put("maxPlayers", s.maxPlayers)
                put("ping", s.ping)
            })
        }
        prefs.edit()
            .putString("place_id", placeId)
            .putString("sort_order", sortOrder)
            .putLong("cache_time", System.currentTimeMillis())
            .putString("servers_json", arr.toString())
            .apply()
    }

    fun parseServerJson(jsonStr: String): List<RobloxServer> {
        val list = mutableListOf<RobloxServer>()
        return try {
            val arr = JSONArray(jsonStr)
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                list.add(
                    RobloxServer(
                        id = o.getString("id"),
                        playing = o.getInt("playing"),
                        maxPlayers = o.getInt("maxPlayers"),
                        ping = o.getInt("ping")
                    )
                )
            }
            list
        } catch (e: Exception) {
            emptyList()
        }
    }

    fun buildUrl(placeId: String, sortOrder: String, cursor: String?): String {
        return buildString {
            append("https://games.roblox.com/v1/games/")
            append(placeId)
            append("/servers/Public?sortOrder=")
            append(sortOrder)
            append("&excludeFullGames=true&limit=100")
            if (!cursor.isNullOrEmpty()) {
                append("&cursor=").append(Uri.encode(cursor))
            }
        }
    }

    fun parseRobloxPage(json: JSONObject): List<RobloxServer> {
        val list = mutableListOf<RobloxServer>()
        val dataArray = json.optJSONArray("data") ?: return list
        for (i in 0 until dataArray.length()) {
            val obj = dataArray.getJSONObject(i)
            val id = obj.optString("id", "")
            if (id.isNotEmpty()) {
                val playing = if (obj.isNull("playing")) 999 else obj.optInt("playing", 999)
                val maxPlayers = if (obj.isNull("maxPlayers")) 0 else obj.optInt("maxPlayers", 0)
                val ping = if (obj.isNull("ping")) 9999 else obj.optInt("ping", 9999)
                list.add(RobloxServer(id, playing, maxPlayers, ping))
            }
        }
        return list
    }

    fun httpGet(urlStr: String, cookie: String): HttpResult {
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
            val retryAfter = conn.getHeaderField("Retry-After")?.trim()?.toLongOrNull() ?: 0L
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val body = stream?.let {
                BufferedReader(InputStreamReader(it)).use { reader -> reader.readText() }
            } ?: ""
            HttpResult(code, body, retryAfter)
        } finally {
            conn.disconnect()
        }
    }

    fun launchRoblox(context: Context, placeId: String, jobId: String): Boolean {
        val deepLink = "roblox://experiences/start?placeId=$placeId&gameInstanceId=$jobId"
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(deepLink)).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return try {
            context.startActivity(intent)
            true
        } catch (e: Exception) {
            false
        }
    }
}

class MainActivity : Activity() {

    private lateinit var scrollView: ScrollView
    private lateinit var webViewContainer: LinearLayout
    private lateinit var webView: WebView

    private lateinit var etPlaceId: EditText
    private lateinit var etCookie: EditText
    private lateinit var spinnerSort: Spinner
    private lateinit var cbAutoJoin: CheckBox
    private lateinit var btnLoginWeb: Button
    private lateinit var btnOverlay: Button
    private lateinit var btnFindJoin: Button
    private lateinit var btnStopScan: Button
    private lateinit var btnCopyJob: Button
    private lateinit var btnClearCache: Button
    private lateinit var btnClearHistory: Button
    private lateinit var tvStatus: TextView
    private lateinit var resultsLayout: LinearLayout

    private var lastJobId: String = ""
    @Volatile
    private var stopScanRequested = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        try {
            val settingsPrefs = getSharedPreferences(ServerHelper.PREF_SETTINGS, Context.MODE_PRIVATE)
            val rootFrame = FrameLayout(this)

            scrollView = ScrollView(this)
            val layout = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(48, 120, 48, 48)
            }

            val tvTitle = TextView(this).apply {
                text = "Egg Server Finder (คนน้อยสุด -> 2 Ping ต่ำ/หน้า)"
                textSize = 18f
                setPadding(0, 0, 0, 20)
            }

            etPlaceId = EditText(this).apply {
                hint = "Place ID"
                setText(settingsPrefs.getString("place_id", ServerHelper.DEFAULT_PLACE_ID))
            }

            etCookie = EditText(this).apply {
                hint = "Cookie (.ROBLOSECURITY) - กดปุ่มล็อกอินด้านล่าง"
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
                setText(settingsPrefs.getString("cookie", ""))
            }

            btnLoginWeb = Button(this).apply {
                text = "ล็อกอิน Roblox (Pre-login ดึง Cookie)"
            }

            spinnerSort = Spinner(this).apply {
                adapter = ArrayAdapter(
                    this@MainActivity,
                    android.R.layout.simple_spinner_dropdown_item,
                    listOf(
                        "Asc (น้อยไปมาก - ไล่คนน้อยสุด หน้า 1-7)",
                        "Desc (มากไปน้อย)"
                    )
                )
                val savedSort = settingsPrefs.getString("sort_order_v2", "Asc")
                setSelection(if (savedSort == "Desc") 1 else 0)
            }

            cbAutoJoin = CheckBox(this).apply {
                text = "เข้าห้องแรก (คนน้อย + Ping ต่ำ) อัตโนมัติหลังโหลดครบ"
                isChecked = false
            }

            btnOverlay = Button(this).apply {
                text = "เปิดหน้าต่างลอย (ทับเกม Roblox)"
            }

            val actionRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
            }

            btnFindJoin = Button(this).apply {
                text = "ค้นหา (หน้า 1-7, 2 Ping ต่ำ/หน้า)"
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            }

            btnStopScan = Button(this).apply {
                text = "หยุดโหลด"
                isEnabled = false
            }

            actionRow.addView(btnFindJoin)
            actionRow.addView(btnStopScan)

            btnCopyJob = Button(this).apply {
                text = "คัดลอก Job ID ล่าสุด"
                isEnabled = false
            }

            btnClearCache = Button(this).apply {
                text = "บังคับสแกนรายชื่อเซิร์ฟเวอร์ใหม่"
            }

            btnClearHistory = Button(this).apply {
                text = "ล้างประวัติกันเข้าซ้ำ 5 นาที"
            }

            tvStatus = TextView(this).apply {
                text = "พร้อมทำงาน..."
                textSize = 15f
                setPadding(0, 20, 0, 16)
            }

            resultsLayout = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
            }

            layout.addView(tvTitle)
            layout.addView(etPlaceId)
            layout.addView(etCookie)
            layout.addView(btnLoginWeb)
            layout.addView(spinnerSort)
            layout.addView(cbAutoJoin)
            layout.addView(btnOverlay)
            layout.addView(actionRow)
            layout.addView(btnCopyJob)
            layout.addView(btnClearCache)
            layout.addView(btnClearHistory)
            layout.addView(tvStatus)
            layout.addView(resultsLayout)
            scrollView.addView(layout)

            // --- หน้าต่าง WebView ---
            webViewContainer = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                visibility = View.GONE
            }

            val topBar = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(24, 110, 24, 16)
            }

            val btnCancelWeb = Button(this).apply {
                text = "ยกเลิก"
                setOnClickListener { closeLoginWebView() }
            }

            val btnGrabCookie = Button(this).apply {
                text = "ดึง Cookie ตอนนี้"
                setOnClickListener { checkAndSaveCookieFromWebView(showFailToast = true) }
            }

            topBar.addView(btnCancelWeb)
            topBar.addView(btnGrabCookie)

            webView = WebView(this).apply {
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f
                )
                settings.javaScriptEnabled = true
                settings.domStorageEnabled = true
                CookieManager.getInstance().setAcceptCookie(true)
                CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
                webViewClient = object : WebViewClient() {
                    override fun onPageFinished(view: WebView?, url: String?) {
                        super.onPageFinished(view, url)
                        checkAndSaveCookieFromWebView(showFailToast = false)
                    }
                }
            }

            webViewContainer.addView(topBar)
            webViewContainer.addView(webView)

            rootFrame.addView(scrollView)
            rootFrame.addView(webViewContainer)
            setContentView(rootFrame)

            btnLoginWeb.setOnClickListener { openLoginWebView() }

            btnOverlay.setOnClickListener {
                saveInputs(settingsPrefs)
                openFloatingOverlay()
            }

            btnFindJoin.setOnClickListener {
                val (placeId, cookie, sortOrder) = saveInputs(settingsPrefs)
                startServerSearch(placeId, cookie, sortOrder, cbAutoJoin.isChecked)
            }

            btnStopScan.setOnClickListener {
                stopScanRequested = true
                btnStopScan.isEnabled = false
                updateStatus("สั่งหยุดโหลดแล้ว (ยังกดเข้าห้องที่รายงานด้านล่างได้)")
            }

            btnCopyJob.setOnClickListener {
                if (lastJobId.isNotEmpty()) {
                    val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    clipboard.setPrimaryClip(ClipData.newPlainText("Roblox Job ID", lastJobId))
                    Toast.makeText(this, "คัดลอก Job ID แล้ว", Toast.LENGTH_SHORT).show()
                }
            }

            btnClearCache.setOnClickListener {
                getSharedPreferences(ServerHelper.PREF_CACHE, Context.MODE_PRIVATE).edit().clear().apply()
                resultsLayout.removeAllViews()
                updateStatus("ล้างรายชื่อที่จำไว้แล้ว กดค้นหาใหม่เพื่อโหลดสด")
            }

            btnClearHistory.setOnClickListener {
                getSharedPreferences(ServerHelper.PREF_HISTORY, Context.MODE_PRIVATE).edit().clear().apply()
                updateStatus("ล้างประวัติคูลดาวน์ 5 นาทีเรียบร้อยแล้ว")
            }
        } catch (e: Throwable) {
            setContentView(TextView(this).apply {
                text = "Startup Error: ${e.message}\n${e.stackTraceToString()}"
                setPadding(48, 120, 48, 48)
            })
        }
    }

    private fun saveInputs(prefs: SharedPreferences): Triple<String, String, String> {
        val placeId = etPlaceId.text.toString().trim().ifEmpty { ServerHelper.DEFAULT_PLACE_ID }
        val cookie = etCookie.text.toString().trim()
        val sortOrder = if (spinnerSort.selectedItemPosition == 0) "Asc" else "Desc"
        prefs.edit()
            .putString("place_id", placeId)
            .putString("cookie", cookie)
            .putString("sort_order_v2", sortOrder)
            .apply()
        return Triple(placeId, cookie, sortOrder)
    }

    private fun openFloatingOverlay() {
        if (!Settings.canDrawOverlays(this)) {
            val intent = Intent(
                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                Uri.parse("package:$packageName")
            )
            startActivity(intent)
            Toast.makeText(this, "กรุณาอนุญาต 'แสดงทับแอปอื่น' แล้วกลับมากดปุ่มนี้อีกครั้ง", Toast.LENGTH_LONG).show()
            return
        }
        val svcIntent = Intent(this, OverlayService::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            startForegroundService(svcIntent)
        } else {
            startService(svcIntent)
        }
        Toast.makeText(this, "เปิดหน้าต่างลอยแล้ว! สามารถเปิดเกม Roblox ได้เลย", Toast.LENGTH_SHORT).show()
    }

    private fun openLoginWebView() {
        scrollView.visibility = View.GONE
        webViewContainer.visibility = View.VISIBLE
        val cm = CookieManager.getInstance()
        cm.removeAllCookies {
            cm.flush()
            runOnUiThread {
                webView.loadUrl("https://www.roblox.com/login")
            }
        }
    }

    private fun closeLoginWebView() {
        webView.stopLoading()
        webViewContainer.visibility = View.GONE
        scrollView.visibility = View.VISIBLE
    }

    private fun checkAndSaveCookieFromWebView(showFailToast: Boolean) {
        val cm = CookieManager.getInstance()
        cm.flush()
        val raw1 = cm.getCookie("https://www.roblox.com") ?: ""
        val raw2 = cm.getCookie("https://roblox.com") ?: ""
        val combined = "$raw1; $raw2"

        var foundCookie = ""
        for (part in combined.split(";")) {
            val trimmed = part.trim()
            if (trimmed.startsWith(".ROBLOSECURITY=")) {
                foundCookie = trimmed.removePrefix(".ROBLOSECURITY=").trim()
                break
            }
        }

        if (foundCookie.isNotEmpty()) {
            etCookie.setText(foundCookie)
            getSharedPreferences(ServerHelper.PREF_SETTINGS, Context.MODE_PRIVATE)
                .edit()
                .putString("cookie", foundCookie)
                .apply()
            closeLoginWebView()
            updateStatus("Pre-login บันทึก Cookie สำเร็จแล้ว!")
            Toast.makeText(this, "บันทึก Cookie สำเร็จ!", Toast.LENGTH_SHORT).show()
        } else if (showFailToast) {
            Toast.makeText(this, "ยังไม่พบ Cookie (กรุณาล็อกอินให้เสร็จก่อน)", Toast.LENGTH_SHORT).show()
        }
    }

    @Suppress("DEPRECATION")
    override fun onBackPressed() {
        if (::webViewContainer.isInitialized && webViewContainer.visibility == View.VISIBLE) {
            if (webView.canGoBack()) {
                webView.goBack()
            } else {
                closeLoginWebView()
            }
            return
        }
        super.onBackPressed()
    }

    private fun startServerSearch(
        placeId: String,
        cookie: String,
        sortOrder: String,
        autoJoin: Boolean
    ) {
        stopScanRequested = false
        btnFindJoin.isEnabled = false
        btnStopScan.isEnabled = true
        runOnUiThread { resultsLayout.removeAllViews() }
        updateStatus("กำลังเริ่มค้นหา ($sortOrder)...")

        thread {
            try {
                val cachedList = ServerHelper.loadValidCache(this, placeId, sortOrder)
                if (cachedList.isNotEmpty()) {
                    val remaining = ServerHelper.filterAvailableServers(this, cachedList, sortOrder)
                    if (remaining.isNotEmpty()) {
                        updateStatus("แสดงจากข้อมูลที่จำไว้ (${remaining.size} ห้อง) — ไม่เสียโควตา 429")
                        runOnUiThread {
                            for (s in remaining) {
                                addServerReportRow("แคช", s, placeId)
                            }
                        }
                        if (autoJoin) {
                            finishAndJoin(placeId, remaining.first(), "เข้าห้องที่ดีที่สุดจากแคชอัตโนมัติ")
                        }
                        return@thread
                    }
                }

                val recentIds = ServerHelper.getActiveHistoryIds(this)
                val seenIds = mutableSetOf<String>()
                val selectedFromPages = mutableListOf<RobloxServer>()

                var cursor: String? = null
                var page = 1
                var retry429 = 0

                while (page <= 7 && !stopScanRequested) {
                    updateStatus("กำลังโหลดหน้าที่ $page / 7 ... (พบแล้ว ${selectedFromPages.size} ห้อง)")
                    val res = ServerHelper.httpGet(ServerHelper.buildUrl(placeId, sortOrder, cursor), cookie)

                    if (res.code == 401) {
                        throw Exception("ต้องใส่ Cookie (.ROBLOSECURITY) กรุณากดปุ่ม 'ล็อกอิน Roblox' ด้านบน")
                    } else if (res.code == 429) {
                        if (retry429 < 3 && !stopScanRequested) {
                            retry429++
                            val backoffSec = (5L * retry429)
                            val waitSec = maxOf(res.retryAfterSec, backoffSec)
                            updateStatus("ติด Rate Limit (429) รอ $waitSec วิ (ครั้งที่ $retry429/3)...")
                            sleepInterruptible(waitSec * 1000L)
                            continue
                        } else {
                            if (selectedFromPages.isNotEmpty()) {
                                updateStatus("ติด 429 ที่หน้า $page — แสดงห้องที่โหลดได้แล้ว ${selectedFromPages.size} ห้อง")
                                break
                            }
                            throw Exception(
                                "ติด Rate Limit (429) ต่อเนื่อง\n" +
                                "• กดปุ่ม 'ล็อกอิน Roblox' เพื่อใช้บัญชีรองเพิ่มโควตา\n" +
                                "• หรือรอสัก 30-60 วินาทีแล้วลองใหม่"
                            )
                        }
                    } else if (res.code != 200) {
                        throw Exception("ดึงข้อมูลไม่สำเร็จ HTTP Code: ${res.code}")
                    }

                    retry429 = 0
                    val json = JSONObject(res.body)
                    val pageServers = ServerHelper.parseRobloxPage(json)

                    // แต่ละหน้า: เลือกห้องที่ Ping น้อยที่สุด ออกมา 2 ห้อง (ไม่เต็ม + ไม่ซ้ำใน 5 นาที)
                    val top2LowestPing = pageServers
                        .filter {
                            it.playing < it.maxPlayers &&
                            !recentIds.contains(it.id) &&
                            !seenIds.contains(it.id)
                        }
                        .sortedWith(compareBy<RobloxServer> { it.ping }.thenBy { it.playing })
                        .take(2)

                    if (top2LowestPing.isNotEmpty()) {
                        val currentPage = page
                        for (s in top2LowestPing) {
                            seenIds.add(s.id)
                            selectedFromPages.add(s)
                            runOnUiThread {
                                addServerReportRow("หน้า $currentPage", s, placeId)
                            }
                        }
                        val bestInPage = top2LowestPing.first()
                        updateStatus(
                            "หน้า $page เสร็จ! Ping ต่ำสุด: ${bestInPage.ping} ms (คน ${bestInPage.playing}/${bestInPage.maxPlayers})\n" +
                            "รวมรายงานแล้ว ${selectedFromPages.size} ห้อง"
                        )
                    } else {
                        updateStatus("หน้า $page ไม่มีห้องว่างที่ไม่ซ้ำ กำลังดูหน้าถัดไป...")
                    }

                    cursor = if (json.isNull("nextPageCursor")) null else json.optString("nextPageCursor")
                    if (cursor.isNullOrEmpty() || stopScanRequested) break

                    page++
                    sleepInterruptible(1200L)
                }

                if (selectedFromPages.isEmpty()) {
                    throw Exception("ไม่พบห้องที่ว่างและไม่ซ้ำใน 5 นาทีเลย")
                }

                ServerHelper.saveCache(this, placeId, sortOrder, selectedFromPages)

                val sortedBest = ServerHelper.filterAvailableServers(this, selectedFromPages, sortOrder)
                val bestServer = sortedBest.firstOrNull()

                if (!stopScanRequested) {
                    updateStatus(
                        "โหลดเสร็จแล้ว! รวม ${selectedFromPages.size} ห้อง (2 Ping ต่ำสุด/หน้า)\n" +
                        if (bestServer != null) "แนะนำห้องแรก: คน ${bestServer.playing}/${bestServer.maxPlayers} | Ping ${bestServer.ping} ms" else ""
                    )
                }

                if (autoJoin && !stopScanRequested && bestServer != null) {
                    finishAndJoin(placeId, bestServer, "เข้าห้องแรกอัตโนมัติ")
                }

            } catch (e: Exception) {
                updateStatus("เกิดข้อผิดพลาด:\n${e.message}")
            } finally {
                runOnUiThread {
                    btnFindJoin.isEnabled = true
                    btnStopScan.isEnabled = false
                }
            }
        }
    }

    private fun addServerReportRow(label: String, server: RobloxServer, placeId: String) {
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setBackgroundColor(Color.parseColor("#242424"))
            setPadding(24, 20, 24, 20)
            val lp = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
            lp.setMargins(0, 0, 0, 16)
            layoutParams = lp
        }

        val infoText = TextView(this).apply {
            text = "[$label] คน: ${server.playing}/${server.maxPlayers} | Ping: ${server.ping} ms\nID: ${server.id.take(8)}..."
            textSize = 14f
            setTextColor(Color.WHITE)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }

        val joinBtn = Button(this).apply {
            text = "เข้าห้องนี้"
            setOnClickListener {
                stopScanRequested = true
                finishAndJoin(placeId, server, "เลือกเข้าห้อง ($label)")
            }
        }

        card.addView(infoText)
        card.addView(joinBtn)
        resultsLayout.addView(card)
    }

    private fun sleepInterruptible(totalMs: Long) {
        var elapsed = 0L
        while (elapsed < totalMs && !stopScanRequested) {
            val step = minOf(300L, totalMs - elapsed)
            Thread.sleep(step)
            elapsed += step
        }
    }

    private fun finishAndJoin(placeId: String, bestServer: RobloxServer, note: String) {
        ServerHelper.markServerJoined(this, bestServer.id)
        lastJobId = bestServer.id

        updateStatus(
            "$note\n" +
            "Job ID: ${bestServer.id}\n" +
            "คน: ${bestServer.playing}/${bestServer.maxPlayers} | Ping: ${bestServer.ping} ms\n" +
            "กำลังเปิด Roblox..."
        )

        runOnUiThread {
            btnCopyJob.isEnabled = true
            btnStopScan.isEnabled = false
            if (!ServerHelper.launchRoblox(this, placeId, bestServer.id)) {
                Toast.makeText(this, "ไม่พบแอป Roblox ในเครื่อง", Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun updateStatus(msg: String) {
        runOnUiThread { tvStatus.text = msg }
    }
}

class OverlayService : Service() {

    private lateinit var windowManager: WindowManager
    private lateinit var overlayView: LinearLayout
    private lateinit var tvMiniStatus: TextView
    private lateinit var btnScan: Button
    private lateinit var btnNext: Button

    private val mainHandler = Handler(Looper.getMainLooper())
    @Volatile
    private var isScanning = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        startOverlayForeground()
        createOverlayWindow()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        return START_NOT_STICKY
    }

    private fun startOverlayForeground() {
        val channelId = "egg_overlay_channel"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            val ch = NotificationChannel(
                channelId,
                "Egg Server Overlay",
                NotificationManager.IMPORTANCE_LOW
            )
            nm.createNotificationChannel(ch)
        }

        val notif = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(this, channelId)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this)
        }
            .setContentTitle("Egg Server Finder")
            .setContentText("หน้าต่างลอยกำลังทำงานอยู่")
            .setSmallIcon(android.R.drawable.ic_menu_compass)
            .build()

        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(101, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(101, notif)
        }
    }

    private fun createOverlayWindow() {
        windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager

        val layoutType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            layoutType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = 40
            y = 220
        }

        overlayView = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#DD1A1A1A"))
            setPadding(20, 14, 20, 14)
        }

        val topRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
        }

        val tvDrag = TextView(this).apply {
            text = "⠿ ลากย้าย  "
            textSize = 13f
            setTextColor(Color.LTGRAY)
            setPadding(4, 8, 12, 8)
        }

        btnScan = Button(this).apply {
            text = "สแกน"
            textSize = 12f
            setOnClickListener { scanInBackground(autoJoinFirst = false) }
        }

        btnNext = Button(this).apply {
            text = "เข้าถัดไป"
            textSize = 12f
            setOnClickListener { joinNextBest() }
        }

        val btnClose = Button(this).apply {
            text = "✕"
            textSize = 12f
            setOnClickListener { stopSelf() }
        }

        topRow.addView(tvDrag)
        topRow.addView(btnScan)
        topRow.addView(btnNext)
        topRow.addView(btnClose)

        tvMiniStatus = TextView(this).apply {
            text = "พร้อม! กด 'สแกน' ล่วงหน้าได้"
            textSize = 12f
            setTextColor(Color.WHITE)
            setPadding(4, 6, 4, 2)
        }

        overlayView.addView(topRow)
        overlayView.addView(tvMiniStatus)

        tvDrag.setOnTouchListener(object : View.OnTouchListener {
            private var initX = 0
            private var initY = 0
            private var touchX = 0f
            private var touchY = 0f

            override fun onTouch(v: View?, event: MotionEvent): Boolean {
                when (event.action) {
                    MotionEvent.ACTION_DOWN -> {
                        initX = params.x
                        initY = params.y
                        touchX = event.rawX
                        touchY = event.rawY
                        return true
                    }
                    MotionEvent.ACTION_MOVE -> {
                        params.x = initX + (event.rawX - touchX).toInt()
                        params.y = initY + (event.rawY - touchY).toInt()
                        windowManager.updateViewLayout(overlayView, params)
                        return true
                    }
                }
                return false
            }
        })

        windowManager.addView(overlayView, params)
    }

    private fun joinNextBest() {
        if (isScanning) return
        val prefs = getSharedPreferences(ServerHelper.PREF_SETTINGS, Context.MODE_PRIVATE)
        val placeId = prefs.getString("place_id", ServerHelper.DEFAULT_PLACE_ID) ?: ServerHelper.DEFAULT_PLACE_ID
        val sortOrder = prefs.getString("sort_order_v2", "Asc") ?: "Asc"

        val cached = ServerHelper.loadValidCache(this, placeId, sortOrder)
        val remaining = ServerHelper.filterAvailableServers(this, cached, sortOrder)
        if (remaining.isNotEmpty()) {
            val best = remaining.first()
            ServerHelper.markServerJoined(this, best.id)
            val left = remaining.size - 1
            updateMini("เข้า: ${best.playing}/${best.maxPlayers}คน ${best.ping}ms (เหลือ $left)")
            ServerHelper.launchRoblox(this, placeId, best.id)
        } else {
            scanInBackground(autoJoinFirst = true)
        }
    }

    private fun scanInBackground(autoJoinFirst: Boolean) {
        if (isScanning) return
        isScanning = true
        mainHandler.post {
            btnScan.isEnabled = false
            btnNext.isEnabled = false
        }

        val prefs = getSharedPreferences(ServerHelper.PREF_SETTINGS, Context.MODE_PRIVATE)
        val placeId = prefs.getString("place_id", ServerHelper.DEFAULT_PLACE_ID) ?: ServerHelper.DEFAULT_PLACE_ID
        val cookie = prefs.getString("cookie", "") ?: ""
        val sortOrder = prefs.getString("sort_order_v2", "Asc") ?: "Asc"

        thread {
            try {
                val recentIds = ServerHelper.getActiveHistoryIds(this)
                val seenIds = mutableSetOf<String>()
                val selected = mutableListOf<RobloxServer>()
                var cursor: String? = null
                var page = 1
                var retry429 = 0

                while (page <= 7) {
                    updateMini("โหลดหน้า $page/7 (ได้ ${selected.size} ห้อง)...")
                    val res = ServerHelper.httpGet(ServerHelper.buildUrl(placeId, sortOrder, cursor), cookie)

                    if (res.code == 401) {
                        updateMini("ต้องล็อกอิน Cookie ในแอปหลักก่อน (401)")
                        return@thread
                    } else if (res.code == 429) {
                        if (retry429 < 3) {
                            retry429++
                            val waitSec = maxOf(res.retryAfterSec, 5L * retry429)
                            updateMini("ติด 429 รอ ${waitSec}วิ...")
                            Thread.sleep(waitSec * 1000L)
                            continue
                        } else {
                            if (selected.isNotEmpty()) break
                            updateMini("ติด 429 รอสักครู่แล้วกดใหม่")
                            return@thread
                        }
                    } else if (res.code != 200) {
                        updateMini("Error HTTP ${res.code}")
                        return@thread
                    }

                    retry429 = 0
                    val json = JSONObject(res.body)
                    // แต่ละหน้า: เลือกห้องที่ Ping น้อยที่สุด ออกมา 2 ห้อง
                    val top2LowestPing = ServerHelper.parseRobloxPage(json)
                        .filter {
                            it.playing < it.maxPlayers &&
                            !recentIds.contains(it.id) &&
                            !seenIds.contains(it.id)
                        }
                        .sortedWith(compareBy<RobloxServer> { it.ping }.thenBy { it.playing })
                        .take(2)

                    for (s in top2LowestPing) {
                        seenIds.add(s.id)
                        selected.add(s)
                    }

                    cursor = if (json.isNull("nextPageCursor")) null else json.optString("nextPageCursor")
                    if (cursor.isNullOrEmpty()) break
                    page++
                    Thread.sleep(1200L)
                }

                if (selected.isEmpty()) {
                    updateMini("ไม่พบห้องว่างที่ไม่ซ้ำ")
                    return@thread
                }

                ServerHelper.saveCache(this, placeId, sortOrder, selected)
                val sorted = ServerHelper.filterAvailableServers(this, selected, sortOrder)
                val best = sorted.firstOrNull()
                if (best != null) {
                    if (autoJoinFirst) {
                        ServerHelper.markServerJoined(this, best.id)
                        updateMini("เข้า: ${best.playing}/${best.maxPlayers}คน ${best.ping}ms (เหลือ ${sorted.size - 1})")
                        mainHandler.post { ServerHelper.launchRoblox(this, placeId, best.id) }
                    } else {
                        updateMini("พร้อม ${sorted.size} ห้อง | แรก: ${best.playing}/${best.maxPlayers}คน ${best.ping}ms")
                    }
                }
            } catch (e: Exception) {
                updateMini("ผิดพลาด: ${e.message}")
            } finally {
                isScanning = false
                mainHandler.post {
                    btnScan.isEnabled = true
                    btnNext.isEnabled = true
                }
            }
        }
    }

    private fun updateMini(msg: String) {
        mainHandler.post { tvMiniStatus.text = msg }
    }

    override fun onDestroy() {
        super.onDestroy()
        try {
            if (::overlayView.isInitialized) {
                windowManager.removeView(overlayView)
            }
        } catch (_: Exception) {
        }
    }
}
