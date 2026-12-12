package com.example.eggserverfinder

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.text.InputType
import android.view.View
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

class MainActivity : Activity() {

    companion object {
        private const val DEFAULT_PLACE_ID = "114667206840982"
        private const val COOLDOWN_MS = 5 * 60 * 1000L
        private const val CACHE_VALID_MS = 3 * 60 * 1000L
        private const val PREF_HISTORY = "joined_servers_history"
        private const val PREF_SETTINGS = "app_settings"
        private const val PREF_CACHE = "server_list_cache"
    }

    private lateinit var scrollView: ScrollView
    private lateinit var webViewContainer: LinearLayout
    private lateinit var webView: WebView

    private lateinit var etPlaceId: EditText
    private lateinit var etCookie: EditText
    private lateinit var spinnerSort: Spinner
    private lateinit var cbAutoJoin: CheckBox
    private lateinit var btnLoginWeb: Button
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
            val settingsPrefs = getSharedPreferences(PREF_SETTINGS, Context.MODE_PRIVATE)
            val rootFrame = FrameLayout(this)

            scrollView = ScrollView(this)
            val layout = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(48, 120, 48, 48)
            }

            val tvTitle = TextView(this).apply {
                text = "Egg Server Finder (รายงานสด)"
                textSize = 20f
                setPadding(0, 0, 0, 24)
            }

            etPlaceId = EditText(this).apply {
                hint = "Place ID"
                setText(settingsPrefs.getString("place_id", DEFAULT_PLACE_ID))
            }

            etCookie = EditText(this).apply {
                hint = "Cookie (.ROBLOSECURITY) - กดปุ่มล็อกอินด้านล่างได้"
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
                setText(settingsPrefs.getString("cookie", ""))
            }

            btnLoginWeb = Button(this).apply {
                text = "ล็อกอิน Roblox (ดึง Cookie อัตโนมัติ)"
            }

            spinnerSort = Spinner(this).apply {
                adapter = ArrayAdapter(
                    this@MainActivity,
                    android.R.layout.simple_spinner_dropdown_item,
                    listOf(
                        "Desc (มากไปน้อย - หน้าหลังๆ คนจะน้อย)",
                        "Asc (น้อยไปมาก - หน้าแรกๆ คนจะน้อย)"
                    )
                )
            }

            cbAutoJoin = CheckBox(this).apply {
                text = "เข้าห้องที่ดีที่สุดอัตโนมัติหลังโหลดครบ"
                isChecked = false
            }

            val actionRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
            }

            btnFindJoin = Button(this).apply {
                text = "ค้นหา (รายงานทีละหน้า)"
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
                setPadding(0, 24, 0, 16)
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
            layout.addView(actionRow)
            layout.addView(btnCopyJob)
            layout.addView(btnClearCache)
            layout.addView(btnClearHistory)
            layout.addView(tvStatus)
            layout.addView(resultsLayout)
            scrollView.addView(layout)

            // --- หน้าต่าง WebView สำหรับล็อกอินดึง Cookie ---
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

            btnFindJoin.setOnClickListener {
                val placeId = etPlaceId.text.toString().trim().ifEmpty { DEFAULT_PLACE_ID }
                val cookie = etCookie.text.toString().trim()
                val sortOrder = if (spinnerSort.selectedItemPosition == 0) "Desc" else "Asc"
                val autoJoin = cbAutoJoin.isChecked

                settingsPrefs.edit()
                    .putString("place_id", placeId)
                    .putString("cookie", cookie)
                    .apply()

                startServerSearch(placeId, cookie, sortOrder, autoJoin)
            }

            btnStopScan.setOnClickListener {
                stopScanRequested = true
                btnStopScan.isEnabled = false
                updateStatus("สั่งหยุดโหลดแล้ว (ยังเลือกเข้าห้องที่รายงานไว้ด้านล่างได้)")
            }

            btnCopyJob.setOnClickListener {
                if (lastJobId.isNotEmpty()) {
                    val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    clipboard.setPrimaryClip(ClipData.newPlainText("Roblox Job ID", lastJobId))
                    Toast.makeText(this, "คัดลอก Job ID แล้ว", Toast.LENGTH_SHORT).show()
                }
            }

            btnClearCache.setOnClickListener {
                getSharedPreferences(PREF_CACHE, Context.MODE_PRIVATE).edit().clear().apply()
                resultsLayout.removeAllViews()
                updateStatus("ล้างรายชื่อที่จำไว้แล้ว กดค้นหาใหม่เพื่อโหลดสด")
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
            getSharedPreferences(PREF_SETTINGS, Context.MODE_PRIVATE)
                .edit()
                .putString("cookie", foundCookie)
                .apply()
            closeLoginWebView()
            updateStatus("ดึง Cookie สำเร็จแล้ว! กดค้นหาได้เลย")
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
                val cachePrefs = getSharedPreferences(PREF_CACHE, Context.MODE_PRIVATE)
                val now = System.currentTimeMillis()
                val cachedPlace = cachePrefs.getString("place_id", "") ?: ""
                val cachedSort = cachePrefs.getString("sort_order", "") ?: ""
                val cachedTime = cachePrefs.getLong("cache_time", 0L)
                val cachedJson = cachePrefs.getString("servers_json", "") ?: ""

                // ถ้ามีรายชื่อที่โหลดไว้ไม่เกิน 3 นาที แสดงรายงานทันที
                if (cachedPlace == placeId && cachedSort == sortOrder &&
                    now - cachedTime < CACHE_VALID_MS && cachedJson.isNotEmpty()
                ) {
                    val cachedList = parseServerJson(cachedJson)
                    val remaining = filterAvailableServers(cachedList)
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

                val recentIds = getActiveHistoryIds()
                val seenIds = mutableSetOf<String>()
                val selectedFromPages = mutableListOf<RobloxServer>()

                var cursor: String? = null
                var page = 1
                var retry429 = 0

                while (page <= 7 && !stopScanRequested) {
                    updateStatus("กำลังโหลดหน้าที่ $page / 7 ... (พบแล้ว ${selectedFromPages.size} ห้อง)")
                    val res = httpGet(buildUrl(placeId, sortOrder, cursor), cookie)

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
                    val pageServers = parseRobloxPage(json)

                    val top2 = pageServers
                        .filter {
                            it.playing < it.maxPlayers &&
                            !recentIds.contains(it.id) &&
                            !seenIds.contains(it.id)
                        }
                        .sortedWith(compareBy<RobloxServer> { it.playing }.thenBy { it.ping })
                        .take(2)

                    if (top2.isNotEmpty()) {
                        val currentPage = page
                        for (s in top2) {
                            seenIds.add(s.id)
                            selectedFromPages.add(s)
                            // รายงานทันทีทีละห้องบนหน้าจอ ไม่ต้องรอโหลดครบทุกหน้า
                            runOnUiThread {
                                addServerReportRow("หน้า $currentPage", s, placeId)
                            }
                        }
                        val bestSoFar = top2.first()
                        updateStatus(
                            "หน้า $page โหลดเสร็จ! ล่าสุด: คน ${bestSoFar.playing}/${bestSoFar.maxPlayers} | Ping ${bestSoFar.ping} ms\n" +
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

                saveCache(cachePrefs, placeId, sortOrder, selectedFromPages)

                val sortedBest = filterAvailableServers(selectedFromPages)
                val bestServer = sortedBest.firstOrNull()

                if (!stopScanRequested) {
                    updateStatus(
                        "โหลดเสร็จแล้ว! รายงานทั้งหมด ${selectedFromPages.size} ห้อง\n" +
                        if (bestServer != null) "ดีที่สุด: คน ${bestServer.playing}/${bestServer.maxPlayers} | Ping ${bestServer.ping} ms" else ""
                    )
                }

                if (autoJoin && !stopScanRequested && bestServer != null) {
                    finishAndJoin(placeId, bestServer, "เข้าห้องที่ดีที่สุดอัตโนมัติ")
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

    private fun getActiveHistoryIds(): Set<String> {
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
        return recentIds
    }

    private fun filterAvailableServers(servers: List<RobloxServer>): List<RobloxServer> {
        val recentIds = getActiveHistoryIds()
        return servers
            .filter { it.playing < it.maxPlayers && !recentIds.contains(it.id) }
            .sortedWith(compareBy<RobloxServer> { it.playing }.thenBy { it.ping })
    }

    private fun finishAndJoin(placeId: String, bestServer: RobloxServer, note: String) {
        val historyPrefs = getSharedPreferences(PREF_HISTORY, Context.MODE_PRIVATE)
        historyPrefs.edit().putLong(bestServer.id, System.currentTimeMillis()).apply()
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
            val deepLink = "roblox://experiences/start?placeId=$placeId&gameInstanceId=${bestServer.id}"
            try {
                startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(deepLink)))
            } catch (e: Exception) {
                Toast.makeText(this, "ไม่พบแอป Roblox ในเครื่อง", Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun buildUrl(placeId: String, sortOrder: String, cursor: String?): String {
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

    private fun parseRobloxPage(json: JSONObject): List<RobloxServer> {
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

    private fun saveCache(
        prefs: android.content.SharedPreferences,
        placeId: String,
        sortOrder: String,
        servers: List<RobloxServer>
    ) {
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

    private fun parseServerJson(jsonStr: String): List<RobloxServer> {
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

    private fun httpGet(urlStr: String, cookie: String): HttpResult {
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

    private fun updateStatus(msg: String) {
        runOnUiThread { tvStatus.text = msg }
    }
}
