package com.example.eggserverfinder

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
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
    private lateinit var btnLoginWeb: Button
    private lateinit var btnFindJoin: Button
    private lateinit var btnCopyJob: Button
    private lateinit var btnClearCache: Button
    private lateinit var btnClearHistory: Button
    private lateinit var tvStatus: TextView

    private var lastJobId: String = ""

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        try {
            val settingsPrefs = getSharedPreferences(PREF_SETTINGS, Context.MODE_PRIVATE)
            val rootFrame = FrameLayout(this)

            // --- หน้าหลัก ---
            scrollView = ScrollView(this)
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

            btnClearCache = Button(this).apply {
                text = "บังคับสแกนรายชื่อเซิร์ฟเวอร์ใหม่"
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
            layout.addView(btnLoginWeb)
            layout.addView(spinnerSort)
            layout.addView(btnFindJoin)
            layout.addView(btnCopyJob)
            layout.addView(btnClearCache)
            layout.addView(btnClearHistory)
            layout.addView(tvStatus)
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

            // --- Events ---
            btnLoginWeb.setOnClickListener {
                openLoginWebView()
            }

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

            btnClearCache.setOnClickListener {
                getSharedPreferences(PREF_CACHE, Context.MODE_PRIVATE).edit().clear().apply()
                updateStatus("ล้างรายชื่อที่จำไว้แล้ว กดค้นหาใหม่เพื่อสแกนหน้า 1-7")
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
            updateStatus("ดึง Cookie จากการล็อกอินสำเร็จแล้ว! กดค้นหาเซิร์ฟเวอร์ได้เลย")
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

    private fun startServerSearch(placeId: String, cookie: String, sortOrder: String) {
        btnFindJoin.isEnabled = false
        updateStatus("กำลังตรวจสอบข้อมูลเซิร์ฟเวอร์ ($sortOrder)...")

        thread {
            try {
                val cachePrefs = getSharedPreferences(PREF_CACHE, Context.MODE_PRIVATE)
                val now = System.currentTimeMillis()
                val cachedPlace = cachePrefs.getString("place_id", "") ?: ""
                val cachedSort = cachePrefs.getString("sort_order", "") ?: ""
                val cachedTime = cachePrefs.getLong("cache_time", 0L)
                val cachedJson = cachePrefs.getString("servers_json", "") ?: ""
                val savedPage6Cursor = cachePrefs.getString("page6_cursor", "") ?: ""

                if (cachedPlace == placeId && cachedSort == sortOrder &&
                    now - cachedTime < CACHE_VALID_MS && cachedJson.isNotEmpty()
                ) {
                    val cachedList = parseServerJson(cachedJson)
                    val picked = pickBestServer(cachedList)
                    if (picked != null) {
                        finishAndJoin(placeId, picked, "ใช้รายชื่อที่จำไว้ (ไม่เสียโควตา API)")
                        return@thread
                    }
                }

                if (cachedPlace == placeId && cachedSort == sortOrder && savedPage6Cursor.isNotEmpty()) {
                    updateStatus("กำลังกระโดดไปหน้า 7 ด้วยโทเค็นที่จำไว้ (1 ครั้ง)...")
                    val res7 = httpGet(buildUrl(placeId, sortOrder, savedPage6Cursor), cookie)
                    if (res7.code == 200) {
                        val page7Servers = parseRobloxPage(JSONObject(res7.body))
                        if (page7Servers.isNotEmpty()) {
                            saveCache(cachePrefs, placeId, sortOrder, page7Servers, savedPage6Cursor)
                            val picked = pickBestServer(page7Servers)
                            if (picked != null) {
                                finishAndJoin(placeId, picked, "กระโดดไปหน้า 7 สำเร็จ (ยิงแค่ 1 ครั้ง)")
                                return@thread
                            }
                        }
                    }
                    cachePrefs.edit().remove("page6_cursor").apply()
                }

                val allServers = mutableListOf<RobloxServer>()
                var cursor: String? = null
                var page6Cursor = ""
                var page = 1
                var retry429 = 0

                while (page <= 7) {
                    updateStatus("กำลังโหลดหน้าที่ $page / 7 ...")
                    val res = httpGet(buildUrl(placeId, sortOrder, cursor), cookie)

                    if (res.code == 401) {
                        throw Exception("ต้องใส่ Cookie (.ROBLOSECURITY) กรุณากดปุ่ม 'ล็อกอิน Roblox' ด้านบน")
                    } else if (res.code == 429) {
                        if (retry429 < 3) {
                            retry429++
                            val backoffSec = (5L * retry429)
                            val waitSec = maxOf(res.retryAfterSec, backoffSec)
                            updateStatus("ติด Rate Limit (429) กำลังรอ $waitSec วินาที (ครั้งที่ $retry429/3)...")
                            Thread.sleep(waitSec * 1000L)
                            continue
                        } else {
                            throw Exception(
                                "ติด Rate Limit (429) ต่อเนื่อง\n" +
                                "• แนะนำกดปุ่ม 'ล็อกอิน Roblox' เพื่อใช้บัญชีรองเพิ่มโควตา\n" +
                                "• หรือรอสัก 30-60 วินาทีแล้วลองใหม่"
                            )
                        }
                    } else if (res.code != 200) {
                        throw Exception("ดึงข้อมูลไม่สำเร็จ HTTP Code: ${res.code}")
                    }

                    retry429 = 0
                    val json = JSONObject(res.body)
                    allServers.addAll(parseRobloxPage(json))

                    cursor = if (json.isNull("nextPageCursor")) null else json.optString("nextPageCursor")
                    if (page == 6 && !cursor.isNullOrEmpty()) {
                        page6Cursor = cursor
                    }
                    if (cursor.isNullOrEmpty()) break

                    page++
                    Thread.sleep(1200)
                }

                if (allServers.isEmpty()) {
                    throw Exception("ไม่พบเซิร์ฟเวอร์สาธารณะเลย")
                }

                val targetRange = if (allServers.size > 600) {
                    allServers.subList(600, minOf(700, allServers.size))
                } else {
                    allServers.takeLast(100)
                }

                saveCache(cachePrefs, placeId, sortOrder, targetRange, page6Cursor)

                val bestServer = pickBestServer(targetRange)
                    ?: throw Exception("ไม่พบห้องที่ว่างและไม่ซ้ำใน 5 นาที (จาก ${targetRange.size} ห้อง)")

                finishAndJoin(placeId, bestServer, "สแกนหน้า 1-7 สำเร็จ")

            } catch (e: Exception) {
                updateStatus("เกิดข้อผิดพลาด:\n${e.message}")
            } finally {
                runOnUiThread { btnFindJoin.isEnabled = true }
            }
        }
    }

    private fun pickBestServer(servers: List<RobloxServer>): RobloxServer? {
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

        return servers
            .filter { it.playing < it.maxPlayers && !recentIds.contains(it.id) }
            .sortedWith(compareBy<RobloxServer> { it.playing }.thenBy { it.ping })
            .firstOrNull()
    }

    private fun finishAndJoin(placeId: String, bestServer: RobloxServer, note: String) {
        val historyPrefs = getSharedPreferences(PREF_HISTORY, Context.MODE_PRIVATE)
        historyPrefs.edit().putLong(bestServer.id, System.currentTimeMillis()).apply()
        lastJobId = bestServer.id

        updateStatus(
            "$note\n" +
            "Job ID: ${bestServer.id}\n" +
            "คน: ${bestServer.playing}/${bestServer.maxPlayers}\n" +
            "Ping: ${bestServer.ping} ms\n" +
            "กำลังเปิด Roblox..."
        )

        runOnUiThread {
            btnCopyJob.isEnabled = true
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
        servers: List<RobloxServer>,
        page6Cursor: String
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
            .putString("page6_cursor", page6Cursor)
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
