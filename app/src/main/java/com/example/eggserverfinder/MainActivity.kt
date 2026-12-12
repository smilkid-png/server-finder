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
import java.util.Locale
import kotlin.concurrent.thread

data class RobloxServer(
    val id: String,
    val playing: Int,
    val maxPlayers: Int,
    val ping: Int,
    val fps: Double
)

data class HttpResult(
    val code: Int,
    val body: String,
    val retryAfterSec: Long
)

object ServerHelper {
    const val DEFAULT_PLACE_ID = "114667206840982"
    const val DEFAULT_MAX_PING = 100
    const val COOLDOWN_MS = 5 * 60 * 1000L
    const val CACHE_VALID_MS = 3 * 60 * 1000L
    const val CACHE_VERSION = 2
    const val PREF_HISTORY = "joined_servers_history"
    const val PREF_SETTINGS = "app_settings"
    const val PREF_CACHE = "server_list_cache"

    fun fmtFps(fps: Double): String {
        return if (fps >= 90.0) "-" else String.format(Locale.US, "%.1f", fps)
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

    // 1) คนน้อยสุด -> 2) Ping น้อยสุด -> 3) FPS น้อยสุด
    fun sortGroupedServers(servers: List<RobloxServer>): List<RobloxServer> {
        return servers.sortedWith(
            compareBy<RobloxServer> { it.playing }
                .thenBy { it.ping }
                .thenBy { it.fps }
        )
    }

    fun filterAvailable(
        context: Context,
        servers: List<RobloxServer>,
        maxPing: Int
    ): List<RobloxServer> {
        val recentIds = getActiveHistoryIds(context)
        return sortGroupedServers(
            servers.filter {
                it.playing < it.maxPlayers &&
                it.ping <= maxPing &&
                !recentIds.contains(it.id)
            }
        )
    }

    @Synchronized
    fun loadValidCache(
        context: Context,
        placeId: String,
        maxPages: Int,
        maxPing: Int
    ): List<RobloxServer> {
        val prefs = context.getSharedPreferences(PREF_CACHE, Context.MODE_PRIVATE)
        val now = System.currentTimeMillis()
        val cachedVer = prefs.getInt("cache_ver", 0)
        val cachedPlace = prefs.getString("place_id", "") ?: ""
        val cachedPages = prefs.getInt("max_pages", 0)
        val cachedPing = prefs.getInt("max_ping", -1)
        val cachedTime = prefs.getLong("cache_time", 0L)
        val cachedJson = prefs.getString("servers_json", "") ?: ""

        if (cachedVer == CACHE_VERSION && cachedPlace == placeId && cachedPages == maxPages &&
            cachedPing == maxPing && now - cachedTime < CACHE_VALID_MS && cachedJson.isNotEmpty()
        ) {
            return parseServerJson(cachedJson)
        }
        return emptyList()
    }

    @Synchronized
    fun saveCache(
        context: Context,
        placeId: String,
        maxPages: Int,
        maxPing: Int,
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
                put("fps", s.fps)
            })
        }
        prefs.edit()
            .putInt("cache_ver", CACHE_VERSION)
            .putString("place_id", placeId)
            .putInt("max_pages", maxPages)
            .putInt("max_ping", maxPing)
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
                        ping = o.getInt("ping"),
                        fps = o.optDouble("fps", 99.0)
                    )
                )
            }
            list
        } catch (e: Exception) {
            emptyList()
        }
    }

    fun buildAscUrl(placeId: String, cursor: String?): String {
        return buildString {
            append("https://games.roblox.com/v1/games/")
            append(placeId)
            append("/servers/Public?sortOrder=Asc&excludeFullGames=true&limit=100")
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
                val fps = if (obj.isNull("fps")) 99.0 else obj.optDouble("fps", 99.0)
                list.add(RobloxServer(id, playing, maxPlayers, ping, fps))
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

    fun makePill(colorHex: String, radius: Float): GradientDrawable {
        return GradientDrawable().apply {
            setColor(Color.parseColor(colorHex))
            cornerRadius = radius
        }
    }
}

class MainActivity : Activity() {

    private lateinit var scrollView: ScrollView
    private lateinit var webViewContainer: LinearLayout
    private lateinit var webView: WebView

    private lateinit var etPlaceId: EditText
    private lateinit var etCookie: EditText
    private lateinit var etMaxPing: EditText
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
    private lateinit var chipScroll: HorizontalScrollView
    private lateinit var chipLayout: LinearLayout
    private lateinit var resultsLayout: LinearLayout

    private var lastJobId: String = ""
    private var currentServers: List<RobloxServer> = emptyList()
    private var selectedPlayerFilter: Int? = null
    private var activePlaceId: String = ServerHelper.DEFAULT_PLACE_ID

    @Volatile
    private var stopScanRequested = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        try {
            val prefs = getSharedPreferences(ServerHelper.PREF_SETTINGS, Context.MODE_PRIVATE)
            val rootFrame = FrameLayout(this)

            scrollView = ScrollView(this)
            val layout = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(48, 120, 48, 48)
            }

            val tvTitle = TextView(this).apply {
                text = "Egg Server Finder (คน + Ping + FPS)"
                textSize = 19f
                setPadding(0, 0, 0, 16)
            }

            etPlaceId = EditText(this).apply {
                hint = "Place ID"
                setText(prefs.getString("place_id", ServerHelper.DEFAULT_PLACE_ID))
            }

            etCookie = EditText(this).apply {
                hint = "Cookie (.ROBLOSECURITY)"
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
                setText(prefs.getString("cookie", ""))
            }

            btnLoginWeb = Button(this).apply {
                text = "ล็อกอิน Roblox (Pre-login ดึง Cookie)"
            }

            val pingRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, 10, 0, 4)
            }
            val tvPingLabel = TextView(this).apply {
                text = "Ping สูงสุดไม่เกิน (ms): "
                textSize = 14f
            }
            etMaxPing = EditText(this).apply {
                hint = "100"
                inputType = InputType.TYPE_CLASS_NUMBER
                setText(prefs.getInt("max_ping", ServerHelper.DEFAULT_MAX_PING).toString())
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            }
            pingRow.addView(tvPingLabel)
            pingRow.addView(etMaxPing)

            val tvPageLabel = TextView(this).apply {
                text = "จำนวนหน้าที่จะสแกน (ดึงทั้งหมดทุกห้องในหน้า):"
                textSize = 13f
                setPadding(0, 8, 0, 2)
            }

            spinnerMaxPages = Spinner(this).apply {
                adapter = ArrayAdapter(
                    this@MainActivity,
                    android.R.layout.simple_spinner_dropdown_item,
                    (1..7).map { "สแกนสูงสุด $it หน้า (${it * 100} ห้อง)" }
                )
                val savedPages = prefs.getInt("max_pages", 7)
                setSelection((savedPages - 1).coerceIn(0, 6))
            }

            cbAutoJoin = CheckBox(this).apply {
                text = "เจอห้องแรกแล้วเข้าอัตโนมัติ"
                isChecked = false
            }

            btnOverlay = Button(this).apply {
                text = "เปิดหน้าต่างลอย (สแกน / ย้าย)"
            }

            val actionRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
            }

            btnFindJoin = Button(this).apply {
                text = "ค้นหา (เรียงใหม่ทุกหน้า)"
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
                textSize = 14f
                setPadding(0, 16, 0, 12)
            }

            chipLayout = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
            }
            chipScroll = HorizontalScrollView(this).apply {
                visibility = View.GONE
                setPadding(0, 0, 0, 14)
                addView(chipLayout)
            }

            resultsLayout = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
            }

            layout.addView(tvTitle)
            layout.addView(etPlaceId)
            layout.addView(etCookie)
            layout.addView(btnLoginWeb)
            layout.addView(pingRow)
            layout.addView(tvPageLabel)
            layout.addView(spinnerMaxPages)
            layout.addView(cbAutoJoin)
            layout.addView(btnOverlay)
            layout.addView(actionRow)
            layout.addView(btnCopyJob)
            layout.addView(btnClearCache)
            layout.addView(btnClearHistory)
            layout.addView(tvStatus)
            layout.addView(chipScroll)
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
                saveInputs(prefs)
                openFloatingOverlay()
            }

            btnFindJoin.setOnClickListener {
                val (placeId, cookie, maxPages, maxPing) = saveInputs(prefs)
                startServerSearch(placeId, cookie, maxPages, maxPing, cbAutoJoin.isChecked)
            }

            btnStopScan.setOnClickListener {
                stopScanRequested = true
                btnStopScan.isEnabled = false
                updateStatus("สั่งหยุดโหลดแล้ว (เลือกกลุ่มคนหรือกดเข้าห้องด้านล่างได้เลย)")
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
                currentServers = emptyList()
                selectedPlayerFilter = null
                chipScroll.visibility = View.GONE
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
        val maxPages: Int,
        val maxPing: Int
    )

    private fun saveInputs(prefs: SharedPreferences): SavedInputs {
        val placeId = etPlaceId.text.toString().trim().ifEmpty { ServerHelper.DEFAULT_PLACE_ID }
        val cookie = etCookie.text.toString().trim()
        val maxPages = (spinnerMaxPages.selectedItemPosition + 1).coerceIn(1, 7)
        val maxPing = (etMaxPing.text.toString().trim().toIntOrNull() ?: ServerHelper.DEFAULT_MAX_PING).coerceAtLeast(1)

        etMaxPing.setText(maxPing.toString())
        prefs.edit()
            .putString("place_id", placeId)
            .putString("cookie", cookie)
            .putInt("max_pages", maxPages)
            .putInt("max_ping", maxPing)
            .apply()

        return SavedInputs(placeId, cookie, maxPages, maxPing)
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
            runOnUiThread { webView.loadUrl("https://www.roblox.com/login") }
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
            if (webView.canGoBack()) webView.goBack() else closeLoginWebView()
            return
        }
        super.onBackPressed()
    }

    private fun startServerSearch(
        placeId: String,
        cookie: String,
        maxPages: Int,
        maxPing: Int,
        autoJoinFirst: Boolean
    ) {
        activePlaceId = placeId
        stopScanRequested = false
        selectedPlayerFilter = null
        currentServers = emptyList()
        btnFindJoin.isEnabled = false
        btnStopScan.isEnabled = true

        runOnUiThread {
            chipScroll.visibility = View.GONE
            resultsLayout.removeAllViews()
        }
        updateStatus("กำลังเริ่มค้นหา (Ping <= $maxPing ms | สูงสุด $maxPages หน้า)...")

        thread {
            try {
                val cachedList = ServerHelper.loadValidCache(this, placeId, maxPages, maxPing)
                if (cachedList.isNotEmpty()) {
                    val remaining = ServerHelper.filterAvailable(this, cachedList, maxPing)
                    if (remaining.isNotEmpty()) {
                        currentServers = remaining
                        updateStatus("แสดงจากข้อมูลที่จำไว้ (${remaining.size} ห้อง | Ping <= $maxPing ms)")
                        runOnUiThread { renderMainResults() }
                        if (autoJoinFirst) {
                            finishAndJoin(placeId, remaining.first(), "เข้าห้องแรกทันที")
                        }
                        return@thread
                    }
                }

                val recentIds = ServerHelper.getActiveHistoryIds(this)
                val seenIds = mutableSetOf<String>()
                val collected = mutableListOf<RobloxServer>()

                var cursor: String? = null
                var page = 1
                var retry429 = 0

                while (page <= maxPages && !stopScanRequested) {
                    updateStatus("กำลังโหลดหน้าที่ $page / $maxPages ... (ผ่านเกณฑ์แล้ว ${collected.size} ห้อง)")
                    val res = ServerHelper.httpGet(ServerHelper.buildAscUrl(placeId, cursor), cookie)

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
                            if (collected.isNotEmpty()) {
                                updateStatus("ติด 429 ที่หน้า $page — แสดงห้องที่โหลดได้แล้ว ${collected.size} ห้อง")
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

                    for (s in pageServers) {
                        if (s.playing < s.maxPlayers &&
                            s.ping <= maxPing &&
                            !recentIds.contains(s.id) &&
                            !seenIds.contains(s.id)
                        ) {
                            seenIds.add(s.id)
                            collected.add(s)
                        }
                    }

                    val sortedNow = ServerHelper.sortGroupedServers(collected)
                    currentServers = sortedNow

                    if (sortedNow.isNotEmpty()) {
                        ServerHelper.saveCache(this, placeId, maxPages, maxPing, sortedNow)
                        runOnUiThread { renderMainResults() }

                        val bestNow = sortedNow.first()
                        if (autoJoinFirst) {
                            stopScanRequested = true
                            finishAndJoin(placeId, bestNow, "เจอห้องที่หน้า $page — เข้าทันที!")
                            return@thread
                        }
                        updateStatus(
                            "หน้า $page เสร็จ! พบ ${sortedNow.size} ห้อง (Ping <= $maxPing ms)\n" +
                            "ดีสุด: ${bestNow.playing}/${bestNow.maxPlayers} คน | Ping ${bestNow.ping} ms | FPS ${ServerHelper.fmtFps(bestNow.fps)}"
                        )
                    } else {
                        updateStatus("หน้า $page ยังไม่พบห้องที่ Ping <= $maxPing ms กำลังดูหน้าถัดไป...")
                    }

                    cursor = if (json.isNull("nextPageCursor")) null else json.optString("nextPageCursor")
                    if (cursor.isNullOrEmpty() || stopScanRequested) break

                    page++
                    sleepInterruptible(1200L)
                }

                if (currentServers.isEmpty() && !stopScanRequested) {
                    throw Exception("ไม่พบห้องที่ว่าง, ไม่ซ้ำใน 5 นาที และ Ping <= $maxPing ms เลย")
                }

                if (!stopScanRequested && currentServers.isNotEmpty()) {
                    val best = currentServers.first()
                    updateStatus(
                        "โหลดครบ $maxPages หน้าแล้ว! รวม ${currentServers.size} ห้อง (Ping <= $maxPing ms)\n" +
                        "อันดับ 1: ${best.playing}/${best.maxPlayers} คน | Ping ${best.ping} ms | FPS ${ServerHelper.fmtFps(best.fps)}"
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

    private fun renderMainResults() {
        val grouped = currentServers.groupBy { it.playing }.toSortedMap()

        if (grouped.isEmpty()) {
            chipScroll.visibility = View.GONE
            resultsLayout.removeAllViews()
            return
        }

        if (selectedPlayerFilter != null && !grouped.containsKey(selectedPlayerFilter)) {
            selectedPlayerFilter = null
        }

        chipLayout.removeAllViews()
        chipScroll.visibility = View.VISIBLE

        fun addChip(label: String, filterValue: Int?) {
            val isSelected = (selectedPlayerFilter == filterValue)
            val chip = TextView(this).apply {
                text = label
                textSize = 13f
                setTextColor(Color.WHITE)
                background = ServerHelper.makePill(if (isSelected) "#1976D2" else "#383838", 20f)
                setPadding(24, 12, 24, 12)
                val lp = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                )
                lp.setMargins(0, 0, 12, 0)
                layoutParams = lp
                setOnClickListener {
                    selectedPlayerFilter = filterValue
                    renderMainResults()
                }
            }
            chipLayout.addView(chip)
        }

        addChip("ทั้งหมด (${currentServers.size})", null)
        for ((playerCount, list) in grouped) {
            addChip("$playerCount คน (${list.size})", playerCount)
        }

        resultsLayout.removeAllViews()
        val groupsToShow = if (selectedPlayerFilter != null) {
            mapOf(selectedPlayerFilter!! to (grouped[selectedPlayerFilter!!] ?: emptyList()))
        } else {
            grouped
        }

        for ((playerCount, serversInGroup) in groupsToShow) {
            if (serversInGroup.isEmpty()) continue

            val header = TextView(this).apply {
                text = "── กลุ่ม $playerCount คน (${serversInGroup.size} ห้อง | Ping น้อยสุด, เท่ากันเอา FPS ต่ำ) ──"
                textSize = 12f
                setTextColor(Color.parseColor("#90CAF9"))
                setPadding(4, 14, 4, 8)
            }
            resultsLayout.addView(header)

            for (s in serversInGroup) {
                addServerRow(s, activePlaceId)
            }
        }
    }

    private fun addServerRow(server: RobloxServer, placeId: String) {
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setBackgroundColor(Color.parseColor("#242424"))
            setPadding(24, 16, 24, 16)
            val lp = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
            lp.setMargins(0, 0, 0, 10)
            layoutParams = lp
        }

        val infoText = TextView(this).apply {
            text = "คน: ${server.playing}/${server.maxPlayers} | Ping: ${server.ping} ms | FPS: ${ServerHelper.fmtFps(server.fps)}\nID: ${server.id.take(8)}..."
            textSize = 13f
            setTextColor(Color.WHITE)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }

        val joinBtn = Button(this).apply {
            text = "เข้าห้องนี้"
            setOnClickListener {
                stopScanRequested = true
                finishAndJoin(
                    placeId,
                    server,
                    "เลือกเข้าห้อง (${server.playing} คน | ${server.ping} ms | FPS ${ServerHelper.fmtFps(server.fps)})"
                )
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

        val maxPing = etMaxPing.text.toString().trim().toIntOrNull() ?: ServerHelper.DEFAULT_MAX_PING
        currentServers = ServerHelper.filterAvailable(this, currentServers, maxPing)

        updateStatus(
            "$note\n" +
            "Job ID: ${bestServer.id}\n" +
            "คน: ${bestServer.playing}/${bestServer.maxPlayers} | Ping: ${bestServer.ping} ms | FPS: ${ServerHelper.fmtFps(bestServer.fps)}\n" +
            "กำลังเปิด Roblox..."
        )

        runOnUiThread {
            btnCopyJob.isEnabled = true
            btnStopScan.isEnabled = false
            renderMainResults()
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
    private lateinit var chipScroll: HorizontalScrollView
    private lateinit var chipLayout: LinearLayout
    private lateinit var tvMiniStatus: TextView
    private lateinit var btnScan: TextView
    private lateinit var btnMove: TextView

    private val mainHandler = Handler(Looper.getMainLooper())
    private var selectedPlayerCount: Int? = null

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
        refreshChipsFromCurrentCache()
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

        overlayView = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = ServerHelper.makePill("#CC141414", 26f)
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
            background = ServerHelper.makePill("#2E7D32", 18f)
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
            background = ServerHelper.makePill("#1565C0", 18f)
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

        chipLayout = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
        }
        chipScroll = HorizontalScrollView(this).apply {
            visibility = View.GONE
            isHorizontalScrollBarEnabled = false
            setPadding(0, 8, 0, 2)
            addView(chipLayout)
        }

        tvMiniStatus = TextView(this).apply {
            text = "พร้อม"
            textSize = 11f
            setTextColor(Color.parseColor("#E0E0E0"))
            maxLines = 1
            setPadding(4, 6, 4, 0)
        }

        overlayView.addView(topRow)
        overlayView.addView(chipScroll)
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
        refreshChipsFromCurrentCache()
    }

    private fun refreshChipsFromCurrentCache() {
        val prefs = getSharedPreferences(ServerHelper.PREF_SETTINGS, Context.MODE_PRIVATE)
        val placeId = prefs.getString("place_id", ServerHelper.DEFAULT_PLACE_ID) ?: ServerHelper.DEFAULT_PLACE_ID
        val maxPages = prefs.getInt("max_pages", 7)
        val maxPing = prefs.getInt("max_ping", ServerHelper.DEFAULT_MAX_PING)

        val cached = ServerHelper.loadValidCache(this, placeId, maxPages, maxPing)
        val available = ServerHelper.filterAvailable(this, cached, maxPing)
        updateOverlayChips(available)
    }

    private fun updateOverlayChips(available: List<RobloxServer>) {
        mainHandler.post {
            val grouped = available.groupBy { it.playing }.toSortedMap()
            if (grouped.isEmpty()) {
                selectedPlayerCount = null
                chipScroll.visibility = View.GONE
                chipLayout.removeAllViews()
                return@post
            }

            if (selectedPlayerCount != null && !grouped.containsKey(selectedPlayerCount)) {
                selectedPlayerCount = null
            }

            chipLayout.removeAllViews()
            chipScroll.visibility = View.VISIBLE

            val totalGroups = grouped.size + 1
            val maxW = (resources.displayMetrics.widthPixels * 0.72).toInt()
            val lp = chipScroll.layoutParams
            lp.width = if (totalGroups > 4) maxW else LinearLayout.LayoutParams.WRAP_CONTENT
            chipScroll.layoutParams = lp

            fun addMiniChip(textLabel: String, filterVal: Int?) {
                val active = (selectedPlayerCount == filterVal)
                val chip = TextView(this).apply {
                    text = textLabel
                    textSize = 11f
                    setTextColor(Color.WHITE)
                    background = ServerHelper.makePill(if (active) "#1976D2" else "#333333", 14f)
                    setPadding(16, 6, 16, 6)
                    val marginLp = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    )
                    marginLp.setMargins(0, 0, 8, 0)
                    layoutParams = marginLp
                    setOnClickListener {
                        selectedPlayerCount = filterVal
                        refreshChipsFromCurrentCache()
                        val filtered = if (filterVal == null) available else (grouped[filterVal] ?: emptyList())
                        val next = filtered.firstOrNull()
                        if (next != null) {
                            updateMini("${next.playing}คน(${filtered.size}) | ${next.ping}ms ${ServerHelper.fmtFps(next.fps)}fps")
                        }
                    }
                }
                chipLayout.addView(chip)
            }

            addMiniChip("ทั้งหมด", null)
            for ((playerCount, _) in grouped) {
                addMiniChip("${playerCount}คน", playerCount)
            }
        }
    }

    private fun joinNextBest() {
        val prefs = getSharedPreferences(ServerHelper.PREF_SETTINGS, Context.MODE_PRIVATE)
        val placeId = prefs.getString("place_id", ServerHelper.DEFAULT_PLACE_ID) ?: ServerHelper.DEFAULT_PLACE_ID
        val maxPages = prefs.getInt("max_pages", 7)
        val maxPing = prefs.getInt("max_ping", ServerHelper.DEFAULT_MAX_PING)

        val cached = ServerHelper.loadValidCache(this, placeId, maxPages, maxPing)
        val availableAll = ServerHelper.filterAvailable(this, cached, maxPing)
        val targetPool = if (selectedPlayerCount != null) {
            val sub = availableAll.filter { it.playing == selectedPlayerCount }
            if (sub.isNotEmpty()) sub else {
                selectedPlayerCount = null
                availableAll
            }
        } else {
            availableAll
        }

        if (targetPool.isNotEmpty()) {
            stopScanRequested = true
            val best = targetPool.first()
            ServerHelper.markServerJoined(this, best.id)

            val remainingAfter = ServerHelper.filterAvailable(this, cached, maxPing)
            updateOverlayChips(remainingAfter)

            val leftInGroup = if (selectedPlayerCount != null) {
                remainingAfter.count { it.playing == selectedPlayerCount }
            } else {
                remainingAfter.size
            }
            updateMini("${best.playing}คน ${best.ping}ms ${ServerHelper.fmtFps(best.fps)}fps (เหลือ $leftInGroup)")
            ServerHelper.launchRoblox(this, placeId, best.id)
        } else if (!isScanning) {
            scanInBackground(autoJoinFirst = true)
        }
    }

    private fun scanInBackground(autoJoinFirst: Boolean) {
        if (isScanning) return
        isScanning = true
        stopScanRequested = false
        selectedPlayerCount = null

        mainHandler.post {
            setPillEnabled(btnScan, false)
            setPillEnabled(btnMove, false)
            chipScroll.visibility = View.GONE
        }

        val prefs = getSharedPreferences(ServerHelper.PREF_SETTINGS, Context.MODE_PRIVATE)
        val placeId = prefs.getString("place_id", ServerHelper.DEFAULT_PLACE_ID) ?: ServerHelper.DEFAULT_PLACE_ID
        val cookie = prefs.getString("cookie", "") ?: ""
        val maxPages = prefs.getInt("max_pages", 7)
        val maxPing = prefs.getInt("max_ping", ServerHelper.DEFAULT_MAX_PING)

        thread {
            try {
                val recentIds = ServerHelper.getActiveHistoryIds(this)
                val seenIds = mutableSetOf<String>()
                val collected = mutableListOf<RobloxServer>()
                var cursor: String? = null
                var page = 1
                var retry429 = 0

                while (page <= maxPages && !stopScanRequested) {
                    if (!stopScanRequested) {
                        updateMini("สแกน $page/$maxPages (${collected.size} ห้อง)")
                    }
                    val res = ServerHelper.httpGet(ServerHelper.buildAscUrl(placeId, cursor), cookie)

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
                            if (collected.isNotEmpty()) break
                            updateMini("ติด 429 รอสักครู่")
                            return@thread
                        }
                    } else if (res.code != 200) {
                        updateMini("Error ${res.code}")
                        return@thread
                    }

                    retry429 = 0
                    val json = JSONObject(res.body)
                    val pageServers = ServerHelper.parseRobloxPage(json)

                    for (s in pageServers) {
                        if (s.playing < s.maxPlayers &&
                            s.ping <= maxPing &&
                            !recentIds.contains(s.id) &&
                            !seenIds.contains(s.id)
                        ) {
                            seenIds.add(s.id)
                            collected.add(s)
                        }
                    }

                    val sortedNow = ServerHelper.sortGroupedServers(collected)
                    if (sortedNow.isNotEmpty()) {
                        ServerHelper.saveCache(this, placeId, maxPages, maxPing, sortedNow)
                        updateOverlayChips(sortedNow)

                        if (autoJoinFirst) {
                            stopScanRequested = true
                            val best = sortedNow.first()
                            ServerHelper.markServerJoined(this, best.id)
                            updateMini("${best.playing}คน ${best.ping}ms ${ServerHelper.fmtFps(best.fps)}fps")
                            mainHandler.post {
                                refreshChipsFromCurrentCache()
                                ServerHelper.launchRoblox(this, placeId, best.id)
                            }
                            return@thread
                        } else if (!stopScanRequested) {
                            val best = sortedNow.first()
                            mainHandler.post { setPillEnabled(btnMove, true) }
                            updateMini("เจอ ${sortedNow.size} | ${best.playing}คน ${best.ping}ms ${ServerHelper.fmtFps(best.fps)}fps")
                        }
                    }

                    cursor = if (json.isNull("nextPageCursor")) null else json.optString("nextPageCursor")
                    if (cursor.isNullOrEmpty() || stopScanRequested) break
                    page++
                    sleepInterruptible(1200L)
                }

                if (collected.isEmpty() && !stopScanRequested) {
                    updateMini("ไม่พบห้อง Ping <= ${maxPing}ms")
                } else if (!stopScanRequested) {
                    val finalSorted = ServerHelper.filterAvailable(this, collected, maxPing)
                    val best = finalSorted.firstOrNull()
                    if (best != null) {
                        updateMini("ครบ ${finalSorted.size} | ${best.playing}คน ${best.ping}ms ${ServerHelper.fmtFps(best.fps)}fps")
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
