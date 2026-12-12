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
import android.graphics.drawable.GradientDrawable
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

enum class RankMode {
    PAGE_ORDER,
    PING_FIRST,
    PLAYERS_FIRST
}

data class SortConfig(
    val apiSortOrder: String,
    val rankMode: RankMode,
    val label: String
)

object ServerHelper {
    const val DEFAULT_PLACE_ID = "114667206840982"
    const val COOLDOWN_MS = 5 * 60 * 1000L
    const val CACHE_VALID_MS = 3 * 60 * 1000L
    const val PREF_HISTORY = "joined_servers_history"
    const val PREF_SETTINGS = "app_settings"
    const val PREF_CACHE = "server_list_cache"

    val SORT_MODES = listOf(
        SortConfig("Asc", RankMode.PAGE_ORDER, "Asc: ไล่หน้า 1→N (คัดหน้าละ 2 Ping ต่ำสุด)"),
        SortConfig("Asc", RankMode.PING_FIRST, "Asc: รวมทุกหน้า เอา Ping ต่ำสุดขึ้นก่อน"),
        SortConfig("Asc", RankMode.PLAYERS_FIRST, "Asc: รวมทุกหน้า เอาคนน้อยสุดขึ้นก่อน"),
        SortConfig("Desc", RankMode.PLAYERS_FIRST, "Desc: มากไปน้อย (เอาคนน้อยสุดขึ้นก่อน)")
    )

    fun getSortConfig(index: Int): SortConfig {
        return SORT_MODES.getOrElse(index) { SORT_MODES[0] }
    }

    @Synchronized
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

    @Synchronized
    fun markServerJoined(context: Context, jobId: String) {
        context.getSharedPreferences(PREF_HISTORY, Context.MODE_PRIVATE)
            .edit()
            .putLong(jobId, System.currentTimeMillis())
            .apply()
    }

    fun pickTop2FromPage(
        pageServers: List<RobloxServer>,
        recentIds: Set<String>,
        seenIds: Set<String>,
        rankMode: RankMode
    ): List<RobloxServer> {
        val filtered = pageServers.filter {
            it.playing < it.maxPlayers && !recentIds.contains(it.id) && !seenIds.contains(it.id)
        }
        val comparator = when (rankMode) {
            RankMode.PLAYERS_FIRST -> compareBy<RobloxServer> { it.playing }.thenBy { it.ping }
            else -> compareBy<RobloxServer> { it.ping }.thenBy { it.playing }
        }
        return filtered.sortedWith(comparator).take(2)
    }

    fun filterAvailableServers(
        context: Context,
        servers: List<RobloxServer>,
        rankMode: RankMode
    ): List<RobloxServer> {
        val recentIds = getActiveHistoryIds(context)
        val available = servers.filter { it.playing < it.maxPlayers && !recentIds.contains(it.id) }
        return when (rankMode) {
            RankMode.PAGE_ORDER -> available
            RankMode.PING_FIRST -> available.sortedWith(compareBy<RobloxServer> { it.ping }.thenBy { it.playing })
            RankMode.PLAYERS_FIRST -> available.sortedWith(compareBy<RobloxServer> { it.playing }.thenBy { it.ping })
        }
    }

    @Synchronized
    fun loadValidCache(
        context: Context,
        placeId: String,
        sortModeIndex: Int,
        maxPages: Int
    ): List<RobloxServer> {
        val prefs = context.getSharedPreferences(PREF_CACHE, Context.MODE_PRIVATE)
        val now = System.currentTimeMillis()
        val cachedPlace = prefs.getString("place_id", "") ?: ""
        val cachedMode = prefs.getInt("sort_mode_index", -1)
        val cachedPages = prefs.getInt("max_pages", 0)
        val cachedTime = prefs.getLong("cache_time", 0L)
        val cachedJson = prefs.getString("servers_json", "") ?: ""

        if (cachedPlace == placeId && cachedMode == sortModeIndex &&
            cachedPages == maxPages && now - cachedTime < CACHE_VALID_MS && cachedJson.isNotEmpty()
        ) {
            return parseServerJson(cachedJson)
        }
        return emptyList()
    }

    @Synchronized
    fun saveCache(
        context: Context,
        placeId: String,
        sortModeIndex: Int,
        maxPages: Int,
        servers: List<RobloxServer>
    ) {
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
            .putInt("sort_mode_index", sortModeIndex)
            .putInt("max_pages", maxPages)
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
    private lateinit var spinnerSortMode: Spinner
    private lateinit var spinnerMaxPages: Spinner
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
                text = "Egg Server Finder"
                textSize = 20f
                setPadding(0, 0, 0, 16)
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

            val tvSortLabel = TextView(this).apply {
                text = "เลือกโหมดการโหลด & เรียงลำดับ:"
                textSize = 13f
                setPadding(0, 12, 0, 2)
            }

            spinnerSortMode = Spinner(this).apply {
                adapter = ArrayAdapter(
                    this@MainActivity,
                    android.R.layout.simple_spinner_dropdown_item,
                    ServerHelper.SORT_MODES.map { it.label }
                )
                val savedMode = settingsPrefs.getInt("sort_mode_index", 0)
                setSelection(savedMode.coerceIn(0, ServerHelper.SORT_MODES.lastIndex))
            }

            val tvPageLabel = TextView(this).apply {
                text = "จำนวนหน้าที่จะสแกน (100 ห้อง/หน้า):"
                textSize = 13f
                setPadding(0, 10, 0, 2)
            }

            spinnerMaxPages = Spinner(this).apply {
                adapter = ArrayAdapter(
                    this@MainActivity,
                    android.R.layout.simple_spinner_dropdown_item,
                    (1..7).map { "สแกนสูงสุด $it หน้า (${it * 100} ห้อง)" }
                )
                val savedPages = settingsPrefs.getInt("max_pages", 7)
                setSelection((savedPages - 1).coerceIn(0, 6))
            }

            cbAutoJoin = CheckBox(this).apply {
                text = "เจอห้องแรกแล้วเข้าอัตโนมัติ (ไม่ต้องรอจบ)"
                isChecked = false
            }

            btnOverlay = Button(this).apply {
                text = "เปิดหน้าต่างลอย (ทับเกม Roblox)"
            }

            val actionRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
            }

            btnFindJoin = Button(this).apply {
                text = "ค้นหา (กดเข้าได้เลยไม่ต้องรอจบ)"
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
            layout.addView(tvSortLabel)
            layout.addView(spinnerSortMode)
            layout.addView(tvPageLabel)
            layout.addView(spinnerMaxPages)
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
                val (placeId, cookie, modeIndex, maxPages) = saveInputs(settingsPrefs)
                startServerSearch(placeId, cookie, modeIndex, maxPages, cbAutoJoin.isChecked)
            }

            btnStopScan.setOnClickListener {
                stopScanRequested = true
                btnStopScan.isEnabled = false
                updateStatus("สั่งหยุดโหลดแล้ว (กดเข้าห้องด้านล่างได้เลย)")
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

    private data class SavedInputs(
        val placeId: String,
        val cookie: String,
        val sortModeIndex: Int,
        val maxPages: Int
    )

    private fun saveInputs(prefs: SharedPreferences): SavedInputs {
        val placeId = etPlaceId.text.toString().trim().ifEmpty { ServerHelper.DEFAULT_PLACE_ID }
        val cookie = etCookie.text.toString().trim()
        val sortModeIndex = spinnerSortMode.selectedItemPosition.coerceIn(0, ServerHelper.SORT_MODES.lastIndex)
        val maxPages = (spinnerMaxPages.selectedItemPosition + 1).coerceIn(1, 7)

        prefs.edit()
            .putString("place_id", placeId)
            .putString("cookie", cookie)
            .putInt("sort_mode_index", sortModeIndex)
            .putInt("max_pages", maxPages)
            .apply()

        return SavedInputs(placeId, cookie, sortModeIndex, maxPages)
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
        Toast.makeText(this, "เปิดแถบลอยแล้ว! สามารถเปิดเกม Roblox ได้เลย", Toast.LENGTH_SHORT).show()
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
        sortModeIndex: Int,
        maxPages: Int,
        autoJoinFirst: Boolean
    ) {
        val cfg = ServerHelper.getSortConfig(sortModeIndex)
        stopScanRequested = false
        btnFindJoin.isEnabled = false
        btnStopScan.isEnabled = true
        runOnUiThread { resultsLayout.removeAllViews() }
        updateStatus("กำลังเริ่มค้นหา (${cfg.apiSortOrder} | สูงสุด $maxPages หน้า)...")

        thread {
            try {
                val cachedList = ServerHelper.loadValidCache(this, placeId, sortModeIndex, maxPages)
                if (cachedList.isNotEmpty()) {
                    val remaining = ServerHelper.filterAvailableServers(this, cachedList, cfg.rankMode)
                    if (remaining.isNotEmpty()) {
                        updateStatus("แสดงจากข้อมูลที่จำไว้ (${remaining.size} ห้อง) — กดเข้าได้เลย")
                        runOnUiThread {
                            for (s in remaining) {
                                addServerReportRow("แคช", s, placeId)
                            }
                        }
                        if (autoJoinFirst) {
                            finishAndJoin(placeId, remaining.first(), "เข้าห้องแรกทันที")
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

                while (page <= maxPages && !stopScanRequested) {
                    updateStatus("กำลังโหลดหน้าที่ $page / $maxPages ... (พบแล้ว ${selectedFromPages.size} ห้อง)")
                    val res = ServerHelper.httpGet(ServerHelper.buildUrl(placeId, cfg.apiSortOrder, cursor), cookie)

                    if (stopScanRequested) break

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
                                updateStatus("ติด 429 ที่หน้า $page — เลือกเข้าจาก ${selectedFromPages.size} ห้องด้านล่างได้เลย")
                                break
                            }
                            throw Exception(
                                "ติด Rate Limit (429) ต่อเนื่อง\n" +
                                "• กดปุ่ม 'ล็อกอิน Roblox' เพื่อใช้บัญชีรองเพิ่มโควตา\n" +
                                "• หรือลดจำนวนหน้าสแกน / รอ 30-60 วินาทีแล้วลองใหม่"
                            )
                        }
                    } else if (res.code != 200) {
                        throw Exception("ดึงข้อมูลไม่สำเร็จ HTTP Code: ${res.code}")
                    }

                    retry429 = 0
                    val json = JSONObject(res.body)
                    val pageServers = ServerHelper.parseRobloxPage(json)
                    val top2 = ServerHelper.pickTop2FromPage(pageServers, recentIds, seenIds, cfg.rankMode)

                    if (top2.isNotEmpty()) {
                        val currentPage = page
                        for (s in top2) {
                            seenIds.add(s.id)
                            selectedFromPages.add(s)
                            runOnUiThread {
                                addServerReportRow("หน้า $currentPage", s, placeId)
                            }
                        }
                        ServerHelper.saveCache(this, placeId, sortModeIndex, maxPages, selectedFromPages)

                        val bestInPage = top2.first()
                        if (autoJoinFirst) {
                            stopScanRequested = true
                            finishAndJoin(placeId, bestInPage, "เจอห้องที่หน้า $currentPage — เข้าทันที!")
                            return@thread
                        }

                        updateStatus(
                            "หน้า $page เจอแล้ว! คน ${bestInPage.playing}/${bestInPage.maxPlayers} | Ping ${bestInPage.ping} ms\n" +
                            "กด 'เข้าห้องนี้' ได้เลยไม่ต้องรอจบ (รวม ${selectedFromPages.size} ห้อง)"
                        )
                    } else {
                        updateStatus("หน้า $page ไม่มีห้องว่างที่ไม่ซ้ำ กำลังดูหน้าถัดไป...")
                    }

                    cursor = if (json.isNull("nextPageCursor")) null else json.optString("nextPageCursor")
                    if (cursor.isNullOrEmpty() || stopScanRequested) break

                    page++
                    sleepInterruptible(1200L)
                }

                if (selectedFromPages.isEmpty() && !stopScanRequested) {
                    throw Exception("ไม่พบห้องที่ว่างและไม่ซ้ำใน 5 นาทีเลย")
                }

                if (!stopScanRequested && selectedFromPages.isNotEmpty()) {
                    val sortedBest = ServerHelper.filterAvailableServers(this, selectedFromPages, cfg.rankMode)
                    runOnUiThread {
                        resultsLayout.removeAllViews()
                        for ((idx, s) in sortedBest.withIndex()) {
                            addServerReportRow("อันดับ ${idx + 1}", s, placeId)
                        }
                    }
                    val bestServer = sortedBest.firstOrNull()
                    updateStatus(
                        "โหลดครบ $maxPages หน้าแล้ว! รวม ${sortedBest.size} ห้อง\n" +
                        if (bestServer != null) "อันดับ 1: คน ${bestServer.playing}/${bestServer.maxPlayers} | Ping ${bestServer.ping} ms" else ""
                    )
                }

            } catch (e: Exception) {
                if (!stopScanRequested) {
                    updateStatus("เกิดข้อผิดพลาด:\n${e.message}")
                }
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
            val step = minOf(250L, totalMs - elapsed)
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
    private lateinit var btnScan: TextView
    private lateinit var btnMove: TextView

    private val mainHandler = Handler(Looper.getMainLooper())
    @Volatile
    private var isScanning = false
    @Volatile
    private var stopScanRequested = false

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
            .setContentText("แถบลอยพร้อมใช้งาน")
            .setSmallIcon(android.R.drawable.ic_menu_compass)
            .build()

        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(101, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(101, notif)
        }
    }

    private fun makePill(colorHex: String, radius: Float): GradientDrawable {
        return GradientDrawable().apply {
            setColor(Color.parseColor(colorHex))
            cornerRadius = radius
        }
    }

    private fun setPillEnabled(tv: TextView, enabled: Boolean) {
        tv.isEnabled = enabled
        tv.alpha = if (enabled) 1f else 0.45f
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
            x = 30
            y = 180
        }

        // แถบจิ๋ว กึ่งโปร่งใส มุมมน ไม่บังหน้าจอ
        overlayView = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = makePill("#BB141414", 28f)
            setPadding(16, 10, 16, 10)
        }

        val topRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        val tvDrag = TextView(this).apply {
            text = "⠿"
            textSize = 15f
            setTextColor(Color.LTGRAY)
            setPadding(6, 4, 14, 4)
        }

        btnScan = TextView(this).apply {
            text = "สแกน"
            textSize = 12f
            setTextColor(Color.WHITE)
            background = makePill("#2E7D32", 18f)
            setPadding(22, 8, 22, 8)
            setOnClickListener { scanInBackground(autoJoinFirst = false) }
        }

        val spacer = View(this).apply {
            layoutParams = LinearLayout.LayoutParams(10, 1)
        }

        btnMove = TextView(this).apply {
            text = "ย้าย"
            textSize = 12f
            setTextColor(Color.WHITE)
            background = makePill("#1565C0", 18f)
            setPadding(24, 8, 24, 8)
            setOnClickListener { joinNextBest() }
        }

        val btnClose = TextView(this).apply {
            text = "✕"
            textSize = 13f
            setTextColor(Color.parseColor("#FF8A80"))
            setPadding(16, 4, 6, 4)
            setOnClickListener {
                stopScanRequested = true
                stopSelf()
            }
        }

        topRow.addView(tvDrag)
        topRow.addView(btnScan)
        topRow.addView(spacer)
        topRow.addView(btnMove)
        topRow.addView(btnClose)

        tvMiniStatus = TextView(this).apply {
            text = "พร้อม"
            textSize = 11f
            setTextColor(Color.parseColor("#E0E0E0"))
            maxLines = 1
            setPadding(6, 6, 6, 0)
        }

        overlayView.addView(topRow)
        overlayView.addView(tvMiniStatus)

        val dragListener = object : View.OnTouchListener {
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
        }
        tvDrag.setOnTouchListener(dragListener)
        tvMiniStatus.setOnTouchListener(dragListener)

        windowManager.addView(overlayView, params)
    }

    private fun joinNextBest() {
        val prefs = getSharedPreferences(ServerHelper.PREF_SETTINGS, Context.MODE_PRIVATE)
        val placeId = prefs.getString("place_id", ServerHelper.DEFAULT_PLACE_ID) ?: ServerHelper.DEFAULT_PLACE_ID
        val modeIndex = prefs.getInt("sort_mode_index", 0)
        val maxPages = prefs.getInt("max_pages", 7)
        val cfg = ServerHelper.getSortConfig(modeIndex)

        val cached = ServerHelper.loadValidCache(this, placeId, modeIndex, maxPages)
        val remaining = ServerHelper.filterAvailableServers(this, cached, cfg.rankMode)

        if (remaining.isNotEmpty()) {
            stopScanRequested = true
            val best = remaining.first()
            ServerHelper.markServerJoined(this, best.id)
            updateMini("${best.playing}/${best.maxPlayers}คน ${best.ping}ms (เหลือ ${remaining.size - 1})")
            ServerHelper.launchRoblox(this, placeId, best.id)
        } else if (!isScanning) {
            scanInBackground(autoJoinFirst = true)
        }
    }

    private fun scanInBackground(autoJoinFirst: Boolean) {
        if (isScanning) return
        isScanning = true
        stopScanRequested = false
        mainHandler.post {
            setPillEnabled(btnScan, false)
            setPillEnabled(btnMove, false)
        }

        val prefs = getSharedPreferences(ServerHelper.PREF_SETTINGS, Context.MODE_PRIVATE)
        val placeId = prefs.getString("place_id", ServerHelper.DEFAULT_PLACE_ID) ?: ServerHelper.DEFAULT_PLACE_ID
        val cookie = prefs.getString("cookie", "") ?: ""
        val modeIndex = prefs.getInt("sort_mode_index", 0)
        val maxPages = prefs.getInt("max_pages", 7)
        val cfg = ServerHelper.getSortConfig(modeIndex)

        thread {
            try {
                val recentIds = ServerHelper.getActiveHistoryIds(this)
                val seenIds = mutableSetOf<String>()
                val selected = mutableListOf<RobloxServer>()
                var cursor: String? = null
                var page = 1
                var retry429 = 0

                while (page <= maxPages && !stopScanRequested) {
                    if (!stopScanRequested) {
                        updateMini("สแกน $page/$maxPages (${selected.size} ห้อง)")
                    }
                    val res = ServerHelper.httpGet(ServerHelper.buildUrl(placeId, cfg.apiSortOrder, cursor), cookie)

                    if (stopScanRequested) break

                    if (res.code == 401) {
                        updateMini("ต้องใส่ Cookie ก่อน (401)")
                        return@thread
                    } else if (res.code == 429) {
                        if (retry429 < 3 && !stopScanRequested) {
                            retry429++
                            val waitSec = maxOf(res.retryAfterSec, 5L * retry429)
                            updateMini("429 รอ ${waitSec}วิ...")
                            sleepInterruptible(waitSec * 1000L)
                            continue
                        } else {
                            if (selected.isNotEmpty()) break
                            updateMini("ติด 429 รอสักครู่")
                            return@thread
                        }
                    } else if (res.code != 200) {
                        updateMini("Error ${res.code}")
                        return@thread
                    }

                    retry429 = 0
                    val json = JSONObject(res.body)
                    val top2 = ServerHelper.pickTop2FromPage(
                        ServerHelper.parseRobloxPage(json),
                        recentIds,
                        seenIds,
                        cfg.rankMode
                    )

                    if (top2.isNotEmpty()) {
                        for (s in top2) {
                            seenIds.add(s.id)
                            selected.add(s)
                        }
                        ServerHelper.saveCache(this, placeId, modeIndex, maxPages, selected)

                        if (autoJoinFirst) {
                            stopScanRequested = true
                            val best = top2.first()
                            ServerHelper.markServerJoined(this, best.id)
                            updateMini("ย้าย: ${best.playing}/${best.maxPlayers}คน ${best.ping}ms")
                            mainHandler.post { ServerHelper.launchRoblox(this, placeId, best.id) }
                            return@thread
                        } else if (!stopScanRequested) {
                            val preview = ServerHelper.filterAvailableServers(this, selected, cfg.rankMode).first()
                            mainHandler.post { setPillEnabled(btnMove, true) }
                            updateMini("พร้อม ${selected.size} ห้อง (${preview.playing}/${preview.maxPlayers}คน ${preview.ping}ms)")
                        }
                    }

                    cursor = if (json.isNull("nextPageCursor")) null else json.optString("nextPageCursor")
                    if (cursor.isNullOrEmpty() || stopScanRequested) break
                    page++
                    sleepInterruptible(1200L)
                }

                if (selected.isEmpty() && !stopScanRequested) {
                    updateMini("ไม่พบห้องว่าง")
                } else if (!stopScanRequested) {
                    val sorted = ServerHelper.filterAvailableServers(this, selected, cfg.rankMode)
                    val best = sorted.firstOrNull()
                    if (best != null) {
                        updateMini("ครบ ${sorted.size} ห้อง: ${best.playing}/${best.maxPlayers}คน ${best.ping}ms")
                    }
                }
            } catch (e: Exception) {
                if (!stopScanRequested) {
                    updateMini("ผิดพลาด: ${e.message}")
                }
            } finally {
                isScanning = false
                mainHandler.post {
                    setPillEnabled(btnScan, true)
                    setPillEnabled(btnMove, true)
                }
            }
        }
    }

    private fun sleepInterruptible(totalMs: Long) {
        var elapsed = 0L
        while (elapsed < totalMs && !stopScanRequested) {
            val step = minOf(250L, totalMs - elapsed)
            Thread.sleep(step)
            elapsed += step
        }
    }

    private fun updateMini(msg: String) {
        mainHandler.post { tvMiniStatus.text = msg }
    }

    override fun onDestroy() {
        super.onDestroy()
        stopScanRequested = true
        try {
            if (::overlayView.isInitialized) {
                windowManager.removeView(overlayView)
            }
        } catch (_: Exception) {
        }
    }
}
