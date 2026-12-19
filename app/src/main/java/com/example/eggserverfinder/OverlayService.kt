package com.example.eggserverfinder

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.text.TextUtils
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.IOException
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs

class OverlayService : Service() {

    private data class ServerItem(
        val id: String,
        val playing: Int,
        val maxPlayers: Int,
        val ping: Int,
        val fps: Double,
        val order: Int
    )

    private data class RoomRef(
        val id: String,
        val placeId: String
    )

    private data class JoinCheckResult(
        val kind: String,
        val queuePos: Int = 0,
        val status: Int = -1,
        val message: String = ""
    )

    private lateinit var windowManager: WindowManager
    private lateinit var overlayRoot: FrameLayout
    private lateinit var expandedBox: LinearLayout
    private lateinit var miniBubble: Button
    private lateinit var layoutParams: WindowManager.LayoutParams

    private lateinit var btnScan: Button
    private lateinit var btnBack: Button
    private lateinit var btnNext: Button
    private lateinit var btnSave: Button
    private lateinit var btnLoad: Button
    private lateinit var btnMove: Button
    private lateinit var btnMin: Button
    private lateinit var btnClose: Button
    private lateinit var lblStatus: TextView

    private val mainHandler = Handler(Looper.getMainLooper())
    private val scanCancelFlag = AtomicBoolean(false)

    private val topQueue = mutableListOf<String>()
    private val allQueue = mutableListOf<String>()
    private val dismissedIds = hashSetOf<String>()
    private val joinedHistory = hashMapOf<String, Long>()
    private val prevServers = mutableListOf<RoomRef>()

    private var lastJoinedRoom: RoomRef? = null
    private var savedSlotId: String? = null
    private var savedSlotPlaceId: String = ""
    private var savedAtMs: Long = 0L

    private var csrfToken: String = ""
    private var isScanning = false
    private var isJoining = false
    private var isCollapsed = false
    private var nextReadyAtMs = 0L

    private val tickRunnable = object : Runnable {
        override fun run() {
            updateButtonsState()
            mainHandler.postDelayed(this, 1000L)
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        startOverlayForeground()
        loadPersistedState()
        buildOverlayView()
        mainHandler.post(tickRunnable)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == "ACTION_TOGGLE_COLLAPSE" && ::expandedBox.isInitialized) {
            setCollapsed(!isCollapsed)
        }
        return START_STICKY
    }

    override fun onDestroy() {
        scanCancelFlag.set(true)
        mainHandler.removeCallbacks(tickRunnable)
        if (::overlayRoot.isInitialized) {
            try {
                windowManager.removeView(overlayRoot)
            } catch (_: Exception) {
            }
        }
        super.onDestroy()
    }

    private fun startOverlayForeground() {
        val channelId = "egghopper_overlay_ch"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val ch = NotificationChannel(
                channelId,
                "EggHopper Overlay",
                NotificationManager.IMPORTANCE_LOW
            )
            val nm = getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(ch)
        }

        val toggleIntent = Intent(this, OverlayService::class.java).apply {
            action = "ACTION_TOGGLE_COLLAPSE"
        }
        val togglePi = PendingIntent.getService(
            this,
            10,
            toggleIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val notif = Notification.Builder(this, channelId)
            .setContentTitle("EggHopper Floating Overlay")
            .setContentText("แตะเพื่อ ย่อ/กาง แถบลอยโดยไม่ต้องออกจาก Roblox")
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setContentIntent(togglePi)
            .build()

        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(1, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(1, notif)
        }
    }

    private fun makeBg(bgHex: String, borderHex: String, radius: Float = 8f): GradientDrawable {
        return GradientDrawable().apply {
            setColor(Color.parseColor(bgHex))
            setStroke(2, Color.parseColor(borderHex))
            cornerRadius = radius
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun buildOverlayView() {
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager

        layoutParams = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = 24
            y = 140
        }

        val dp = resources.displayMetrics.density
        fun px(v: Int): Int = (v * dp).toInt()

        overlayRoot = FrameLayout(this)

        miniBubble = Button(this).apply {
            text = "EH"
            isAllCaps = false
            textSize = 11f
            setTextColor(Color.WHITE)
            setPadding(0, 0, 0, 0)
            minWidth = 0
            minimumWidth = 0
            minHeight = 0
            minimumHeight = 0
            background = makeBg("#D90F172A", "#10B981", 40f)
            layoutParams = FrameLayout.LayoutParams(px(40), px(40))
            visibility = View.GONE
        }

        var bInitX = 0
        var bInitY = 0
        var bTouchX = 0f
        var bTouchY = 0f
        var bMoved = false
        miniBubble.setOnTouchListener { _: View, ev: MotionEvent ->
            when (ev.action) {
                MotionEvent.ACTION_DOWN -> {
                    bInitX = layoutParams.x
                    bInitY = layoutParams.y
                    bTouchX = ev.rawX
                    bTouchY = ev.rawY
                    bMoved = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (ev.rawX - bTouchX).toInt()
                    val dy = (ev.rawY - bTouchY).toInt()
                    if (abs(dx) > px(4) || abs(dy) > px(4)) {
                        bMoved = true
                    }
                    layoutParams.x = bInitX + dx
                    layoutParams.y = bInitY + dy
                    try {
                        windowManager.updateViewLayout(overlayRoot, layoutParams)
                    } catch (_: Exception) {
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (!bMoved) {
                        setCollapsed(false)
                    }
                    true
                }
                else -> false
            }
        }

        expandedBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(px(5), px(5), px(5), px(5))
            background = makeBg("#E60F172A", "#334155")
        }

        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        fun makeBtn(label: String, wDp: Int, bg: String, border: String): Button {
            return Button(this).apply {
                text = label
                isAllCaps = false
                textSize = 10.5f
                setTextColor(Color.WHITE)
                setPadding(px(3), 0, px(3), 0)
                minWidth = 0
                minimumWidth = 0
                minHeight = 0
                minimumHeight = 0
                background = makeBg(bg, border)
                val lp = LinearLayout.LayoutParams(px(wDp), px(30)).apply {
                    rightMargin = px(3)
                }
                layoutParams = lp
            }
        }

        btnScan = makeBtn("สแกน", 44, "#2563EB", "#3B82F6")
        btnBack = makeBtn("◀", 40, "#182236", "#334155")
        btnNext = makeBtn("▶", 36, "#182236", "#334155")
        btnSave = makeBtn("Save", 40, "#2563EB", "#3B82F6")
        btnLoad = makeBtn("Load", 56, "#182236", "#334155")
        btnMove = makeBtn("ย้าย", 34, "#182236", "#475569")
        btnMin = makeBtn("_", 28, "#182236", "#475569")
        btnClose = makeBtn("X", 28, "#182236", "#475569").apply {
            (layoutParams as LinearLayout.LayoutParams).rightMargin = 0
        }

        row.addView(btnScan)
        row.addView(btnBack)
        row.addView(btnNext)
        row.addView(btnSave)
        row.addView(btnLoad)
        row.addView(btnMove)
        row.addView(btnMin)
        row.addView(btnClose)
        expandedBox.addView(row)

        lblStatus = TextView(this).apply {
            text = "พร้อมสแกน · กดสแกนเพื่อเริ่ม"
            textSize = 10f
            setTextColor(Color.parseColor("#94A3B8"))
            isSingleLine = true
            ellipsize = TextUtils.TruncateAt.END
            setPadding(px(2), px(3), px(2), 0)
        }
        expandedBox.addView(lblStatus)

        btnScan.setOnClickListener { toggleScan() }
        btnBack.setOnClickListener { invokeBackServer() }
        btnNext.setOnClickListener { invokeNextQueuedServer() }
        btnSave.setOnClickListener { saveCurrentRoom() }
        btnLoad.setOnClickListener { loadSavedRoom() }
        btnMin.setOnClickListener { setCollapsed(true) }
        btnClose.setOnClickListener {
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
        }

        var initialX = 0
        var initialY = 0
        var touchX = 0f
        var touchY = 0f
        btnMove.setOnTouchListener { _: View, ev: MotionEvent ->
            when (ev.action) {
                MotionEvent.ACTION_DOWN -> {
                    initialX = layoutParams.x
                    initialY = layoutParams.y
                    touchX = ev.rawX
                    touchY = ev.rawY
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    layoutParams.x = initialX + (ev.rawX - touchX).toInt()
                    layoutParams.y = initialY + (ev.rawY - touchY).toInt()
                    try {
                        windowManager.updateViewLayout(overlayRoot, layoutParams)
                    } catch (_: Exception) {
                    }
                    true
                }
                else -> false
            }
        }

        overlayRoot.addView(expandedBox)
        overlayRoot.addView(miniBubble)
        windowManager.addView(overlayRoot, layoutParams)
        updateButtonsState()
    }

    private fun setCollapsed(collapse: Boolean) {
        isCollapsed = collapse
        expandedBox.visibility = if (collapse) View.GONE else View.VISIBLE
        miniBubble.visibility = if (collapse) View.VISIBLE else View.GONE
        try {
            windowManager.updateViewLayout(overlayRoot, layoutParams)
        } catch (_: Exception) {
        }
    }

    private fun getCfg(): Triple<String, String, Triple<Int, Int, String>> {
        val p = getSharedPreferences("egghopper_prefs", MODE_PRIVATE)
        val placeId = p.getString("placeId", "107778070777162") ?: "107778070777162"
        val cookie = p.getString("cookie", "") ?: ""
        val maxPing = p.getInt("maxPing", 100)
        val maxPages = p.getInt("maxPages", 3)
        val sortMode = p.getString("sortMode", "players_asc") ?: "players_asc"
        return Triple(placeId, cookie, Triple(maxPing, maxPages, sortMode))
    }

    private fun toggleScan() {
        if (isScanning) {
            scanCancelFlag.set(true)
            isScanning = false
            setStatus("หยุดสแกนแล้ว · คงเหลือ ${allQueue.size} ห้อง")
            updateButtonsState()
            return
        }
        startServerScan()
    }

    private fun startServerScan() {
        if (isScanning) return
        val (placeId, cookie, rest) = getCfg()
        val (maxPing, maxPages, sortMode) = rest
        val apiSort = if (sortMode == "players_desc") "Desc" else "Asc"

        scanCancelFlag.set(false)
        isScanning = true
        topQueue.clear()
        allQueue.clear()
        dismissedIds.clear()
        updateButtonsState()
        setStatus("กำลังสแกนหน้า 1/$maxPages...")

        Thread {
            val rawAll = mutableListOf<ServerItem>()
            val top2All = mutableListOf<String>()
            val seenTop2 = hashSetOf<String>()
            val seenAll = hashSetOf<String>()
            var orderCounter = 0
            var cursor = ""

            try {
                for (page in 1..maxPages) {
                    if (scanCancelFlag.get()) break

                    var pageJson: JSONObject? = null
                    var attempt = 0
                    while (attempt < 4 && !scanCancelFlag.get()) {
                        attempt++
                        val sb = StringBuilder("https://games.roblox.com/v1/games/")
                            .append(placeId)
                            .append("/servers/Public?sortOrder=")
                            .append(apiSort)
                            .append("&excludeFullGames=true&limit=100")
                        if (cursor.isNotEmpty()) {
                            sb.append("&cursor=").append(Uri.encode(cursor))
                        }

                        val conn = (URL(sb.toString()).openConnection() as HttpURLConnection).apply {
                            requestMethod = "GET"
                            connectTimeout = 6000
                            readTimeout = 8000
                            setRequestProperty("Accept", "application/json")
                            setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 14)")
                            if (cookie.isNotBlank()) {
                                val c = if (cookie.startsWith(".ROBLOSECURITY=")) cookie else ".ROBLOSECURITY=$cookie"
                                setRequestProperty("Cookie", c)
                            }
                        }

                        val code = conn.responseCode
                        if (code == 429 && attempt < 4) {
                            val retrySec = conn.getHeaderField("retry-after")?.toIntOrNull()?.coerceIn(1, 15)
                                ?: (1 shl attempt)
                            conn.disconnect()
                            mainHandler.post { setStatus("ติด 429 (หน้า $page) รอ ${retrySec}วิ...") }
                            Thread.sleep(retrySec * 1000L)
                            continue
                        }

                        if (code !in 200..299) {
                            conn.disconnect()
                            mainHandler.post { setStatus("API ตอบ HTTP $code") }
                            break
                        }

                        val body = BufferedReader(InputStreamReader(conn.inputStream)).use { it.readText() }
                        conn.disconnect()
                        pageJson = JSONObject(body)
                        break
                    }

                    if (pageJson == null || scanCancelFlag.get()) break

                    val arr = pageJson.optJSONArray("data") ?: JSONArray()
                    val nowSec = System.currentTimeMillis() / 1000L
                    val pageCandidates = mutableListOf<ServerItem>()

                    for (i in 0 until arr.length()) {
                        val o = arr.optJSONObject(i) ?: continue
                        val id = o.optString("id", "")
                        if (id.isBlank()) continue
                        val playing = o.optInt("playing", 0)
                        val maxP = o.optInt("maxPlayers", 0)
                        if (maxP <= 0 || playing >= maxP) continue
                        val joinedTs = joinedHistory[id]
                        if (joinedTs != null && (nowSec - joinedTs) < 300) continue
                        val ping = if (!o.isNull("ping")) o.optInt("ping", 9999) else 9999
                        if (ping > maxPing) continue
                        val fps = if (!o.isNull("fps")) o.optDouble("fps", 999.0) else 999.0

                        val item = ServerItem(id, playing, maxP, ping, fps, orderCounter++)
                        pageCandidates.add(item)
                        if (seenAll.add(id)) {
                            rawAll.add(item)
                        }
                    }

                    val sortedPage = sortServers(pageCandidates, sortMode)
                    for (k in 0 until minOf(2, sortedPage.size)) {
                        val pickId = sortedPage[k].id
                        if (seenTop2.add(pickId)) {
                            top2All.add(pickId)
                        }
                    }

                    val sortedTotal = sortServers(rawAll, sortMode)
                    val nextCursor = if (!pageJson.isNull("nextPageCursor")) {
                        pageJson.optString("nextPageCursor", "")
                    } else {
                        ""
                    }

                    mainHandler.post {
                        topQueue.clear()
                        topQueue.addAll(top2All.filter { !dismissedIds.contains(it) })
                        allQueue.clear()
                        allQueue.addAll(sortedTotal.map { it.id }.filter { !dismissedIds.contains(it) })
                        updateButtonsState()
                        setStatus("หน้า $page/$maxPages · พบ ${allQueue.size} ห้อง (คิว ${topQueue.size})")
                    }

                    if (nextCursor.isBlank()) break
                    cursor = nextCursor
                }
            } catch (e: Exception) {
                mainHandler.post { setStatus("สแกนผิดพลาด: ${e.message ?: "Network"}") }
            } finally {
                mainHandler.post {
                    isScanning = false
                    updateButtonsState()
                    if (allQueue.isEmpty()) {
                        setStatus("ไม่พบห้องที่ผ่านเกณฑ์ (Ping <= $maxPing)")
                    } else {
                        setStatus("สแกนเสร็จ · พร้อม ${allQueue.size} ห้อง")
                    }
                }
            }
        }.start()
    }

    private fun sortServers(items: List<ServerItem>, sortMode: String): List<ServerItem> {
        return when (sortMode) {
            "default" -> items.sortedBy { it.order }
            "ping_asc" -> items.sortedWith(compareBy<ServerItem> { it.ping }.thenBy { it.playing }.thenBy { it.fps })
            "players_desc" -> items.sortedWith(compareByDescending<ServerItem> { it.playing }.thenBy { it.ping }.thenBy { it.fps })
            else -> items.sortedWith(compareBy<ServerItem> { it.playing }.thenBy { it.ping }.thenBy { it.fps })
        }
    }

    private fun getCandidateIds(): List<String> {
        val result = mutableListOf<String>()
        val seen = hashSetOf<String>()
        for (id in topQueue) {
            if (!dismissedIds.contains(id) && seen.add(id)) result.add(id)
        }
        for (id in allQueue) {
            if (!dismissedIds.contains(id) && seen.add(id)) result.add(id)
        }
        return result
    }

    private fun formatUnknownDetail(chk: JoinCheckResult): String {
        return when {
            chk.message.isNotBlank() -> chk.message
            chk.status >= 0 -> "status=${chk.status}"
            else -> "ไม่ทราบสถานะ"
        }
    }

    private fun testServerJoinable(placeId: String, serverId: String, cookie: String): JoinCheckResult {
        if (cookie.isBlank() || serverId.isBlank()) {
            return JoinCheckResult("Unknown", message = "ไม่มี Cookie")
        }
        val cleanCookie = if (cookie.startsWith(".ROBLOSECURITY=")) cookie else ".ROBLOSECURITY=$cookie"
        val payload = JSONObject().apply {
            put("placeId", placeId.toLongOrNull() ?: 0L)
            put("gameId", serverId)
            put("gameJoinAttemptId", UUID.randomUUID().toString())
            put("isTeleport", false)
            put("browserTrackerId", 0)
            put("isPartyLeader", false)
            put("isPlayTogetherGame", false)
            put("gamerTag", "")
        }.toString().toByteArray(Charsets.UTF_8)

        for (poll in 1..2) {
            var resObj: JSONObject? = null
            for (tryCount in 1..2) {
                try {
                    val conn = (URL("https://gamejoin.roblox.com/v1/join-game-instance").openConnection() as HttpURLConnection).apply {
                        requestMethod = "POST"
                        connectTimeout = 2500
                        readTimeout = 2500
                        doOutput = true
                        setRequestProperty("Content-Type", "application/json")
                        setRequestProperty("Accept", "application/json")
                        setRequestProperty("User-Agent", "Roblox/WinInet")
                        setRequestProperty("Referer", "https://www.roblox.com/")
                        setRequestProperty("Origin", "https://www.roblox.com")
                        setRequestProperty("Cookie", cleanCookie)
                        if (csrfToken.isNotEmpty()) {
                            setRequestProperty("X-CSRF-TOKEN", csrfToken)
                        }
                    }
                    conn.outputStream.use { it.write(payload) }
                    val code = conn.responseCode
                    if (code == 403 && tryCount == 1) {
                        val nextCsrf = conn.getHeaderField("x-csrf-token") ?: ""
                        conn.disconnect()
                        if (nextCsrf.isNotEmpty()) {
                            csrfToken = nextCsrf
                            continue
                        }
                        return JoinCheckResult("Unknown", status = -1, message = "HTTP $code")
                    }
                    if (code !in 200..299) {
                        conn.disconnect()
                        return JoinCheckResult("Unknown", status = -1, message = "HTTP $code")
                    }
                    val body = BufferedReader(InputStreamReader(conn.inputStream)).use { it.readText() }
                    conn.disconnect()
                    resObj = JSONObject(body)
                    break
                } catch (_: IOException) {
                    return JoinCheckResult("Unknown", status = -1, message = "Timeout/Network")
                } catch (_: Exception) {
                    return JoinCheckResult("Unknown", status = -1, message = "Error")
                }
            }

            if (resObj == null) return JoinCheckResult("Unknown", status = -1, message = "Empty")

            val qPos = resObj.optInt("queuePosition", 0)
            val st = resObj.optInt("status", -1)
            val rawMsg = resObj.optString("message", "")
            val msgLower = rawMsg.lowercase()
            val hasJoin = !resObj.isNull("joinScript") || resObj.optString("joinScriptUrl", "").isNotBlank()

            if (qPos > 0) return JoinCheckResult("Queued", qPos, st, rawMsg)
            if (st == 2) return JoinCheckResult("Ready", 0, st, rawMsg)
            if (st == 6) return JoinCheckResult("Queued", qPos, st, rawMsg)
            if (st in listOf(3, 4, 5, 10, 11, 12, 14, 15, 16, 17, 18)) {
                return JoinCheckResult("Dead", 0, st, rawMsg)
            }
            if (st == 22) {
                return if (msgLower.contains("queue") || msgLower.contains("full") || msgLower.contains("position")) {
                    JoinCheckResult("Queued", qPos, st, rawMsg)
                } else {
                    JoinCheckResult("Dead", 0, st, rawMsg)
                }
            }
            if (st == 0 || st == 1) {
                if (poll == 1) {
                    Thread.sleep(350)
                    continue
                }
                return if (hasJoin) {
                    JoinCheckResult("Ready", 0, st, rawMsg)
                } else {
                    JoinCheckResult("Unknown", 0, st, rawMsg)
                }
            }
            return if (hasJoin) {
                JoinCheckResult("Ready", 0, st, rawMsg)
            } else {
                JoinCheckResult("Unknown", 0, st, rawMsg)
            }
        }
        return JoinCheckResult("Unknown", status = -1, message = "")
    }

    private fun invokeNextQueuedServer() {
        if (isJoining) return
        if (System.currentTimeMillis() < nextReadyAtMs) {
            setStatus("รอคูลดาวน์กันกดรัว...")
            return
        }
        val candidates = getCandidateIds()
        if (candidates.isEmpty()) {
            setStatus("ยังไม่มีห้องพร้อมเข้า · กดสแกนก่อน")
            return
        }
        joinWithPrecheck(candidates)
    }

    private fun joinWithPrecheck(candidates: List<String>) {
        if (isJoining) return
        if (candidates.isEmpty()) {
            if (!isScanning) startServerScan()
            return
        }

        isJoining = true
        updateButtonsState()
        val (placeId, cookie, _) = getCfg()

        Thread {
            var chosenId: String? = null
            var needRescan = false
            var skippedUnknownCount = 0
            var skippedRemovedCount = 0
            var lastUnknownDetail = ""
            try {
                val maxCheck = minOf(15, candidates.size)
                for (i in 0 until maxCheck) {
                    val cid = candidates[i]
                    val shortId = cid.take(8)
                    if (cookie.isNotBlank()) {
                        mainHandler.post { setStatus("ตรวจสถานะห้อง $shortId...") }
                        val chk = testServerJoinable(placeId, cid, cookie)
                        if (chk.kind == "Queued" || chk.kind == "Dead") {
                            skippedRemovedCount++
                            dismissedIds.add(cid)
                            joinedHistory[cid] = System.currentTimeMillis() / 1000L
                            val txt = if (chk.kind == "Queued") {
                                "ห้อง $shortId เต็ม/ติดคิว · ข้ามไปห้องถัดไป..."
                            } else {
                                "ห้อง $shortId ปิดไปแล้ว · ข้ามไปห้องถัดไป..."
                            }
                            mainHandler.post { setStatus(txt) }
                            continue
                        }
                        if (chk.kind == "Unknown") {
                            skippedUnknownCount++
                            val detail = formatUnknownDetail(chk)
                            lastUnknownDetail = detail
                            // Skip to next room WITHOUT deleting from queue or 5-min history
                            mainHandler.post {
                                setStatus("ห้อง $shortId สถานะไม่แน่นอน ($detail) · ข้ามไปห้องถัดไป (ไม่ลบ)...")
                            }
                            continue
                        }
                    }
                    chosenId = cid
                    break
                }
                if (chosenId == null && (skippedRemovedCount > 0 || skippedUnknownCount == 0)) {
                    needRescan = true
                }
            } finally {
                val finalChosen = chosenId
                val finalNeedRescan = needRescan
                val finalUnknownCount = skippedUnknownCount
                val finalUnknownDetail = lastUnknownDetail
                mainHandler.post {
                    if (finalChosen != null) {
                        launchRobloxServer(finalChosen, placeId, fromSaved = false, fromBack = false)
                    }
                    isJoining = false
                    updateButtonsState()
                    if (finalNeedRescan && !isScanning) {
                        setStatus("ห้องในรายการไม่ว่างแล้ว · กำลังสแกนใหม่...")
                        startServerScan()
                    } else if (finalChosen == null && finalUnknownCount > 0) {
                        setStatus("ไม่พบห้องที่ยืนยันพร้อมเข้า ($finalUnknownDetail) · เก็บรายการเดิมไว้")
                    }
                }
            }
        }.start()
    }

    private fun invokeBackServer() {
        if (isJoining) return
        if (prevServers.isEmpty()) {
            setStatus("ยังไม่มีประวัติเซิร์ฟเวอร์ก่อนหน้า")
            return
        }

        isJoining = true
        updateButtonsState()
        val (defaultPlace, cookie, _) = getCfg()

        Thread {
            var chosen: RoomRef? = null
            var fallbackQueue = false
            try {
                while (prevServers.isNotEmpty()) {
                    val prev = prevServers.removeAt(0)
                    mainHandler.post { updateButtonsState() }
                    val pid = prev.placeId.ifBlank { defaultPlace }
                    val shortId = prev.id.take(8)

                    if (cookie.isNotBlank()) {
                        mainHandler.post { setStatus("ตรวจเซิร์ฟเดิม $shortId...") }
                        val chk = testServerJoinable(pid, prev.id, cookie)
                        if (chk.kind == "Queued" || chk.kind == "Dead" || chk.kind == "Unknown") {
                            val reason = when (chk.kind) {
                                "Queued" -> "เต็ม/ติดคิว"
                                "Dead" -> "ปิดไปแล้ว"
                                else -> "สถานะไม่แน่นอน (${formatUnknownDetail(chk)})"
                            }
                            mainHandler.post { setStatus("เซิร์ฟเดิม $shortId $reason · เลื่อนถัดไป...") }
                            continue
                        }
                    }
                    chosen = RoomRef(prev.id, pid)
                    break
                }
                if (chosen == null) {
                    fallbackQueue = true
                }
            } finally {
                val finalChosen = chosen
                val finalFallback = fallbackQueue
                mainHandler.post {
                    if (finalChosen != null) {
                        launchRobloxServer(finalChosen.id, finalChosen.placeId, fromSaved = false, fromBack = true)
                    }
                    isJoining = false
                    updateButtonsState()
                    if (finalFallback) {
                        val nextCands = getCandidateIds()
                        if (nextCands.isNotEmpty()) {
                            joinWithPrecheck(nextCands)
                        } else if (!isScanning) {
                            setStatus("เซิร์ฟเดิมและคิวไม่ว่าง · กำลังสแกนใหม่...")
                            startServerScan()
                        }
                    }
                }
            }
        }.start()
    }

    private fun saveCurrentRoom() {
        val curr = lastJoinedRoom
        if (curr == null || curr.id.isBlank()) {
            setStatus("ยังไม่พบห้องปัจจุบัน · กด ▶ เข้าห้องก่อน 1 ครั้ง")
            return
        }
        savedSlotId = curr.id
        savedSlotPlaceId = curr.placeId
        savedAtMs = System.currentTimeMillis()
        persistState()
        updateButtonsState()
        setStatus("Save ห้อง ${curr.id.take(8)} ไว้แล้ว (5 นาที)")
    }

    private fun loadSavedRoom() {
        if (isJoining) return
        val sId = savedSlotId
        if (sId.isNullOrBlank() || (System.currentTimeMillis() - savedAtMs) >= 300_000L) {
            savedSlotId = null
            persistState()
            updateButtonsState()
            setStatus("Save Slot หมดอายุ 5 นาทีแล้ว")
            return
        }
        val (defaultPlace, cookie, _) = getCfg()
        val pid = savedSlotPlaceId.ifBlank { defaultPlace }
        val shortId = sId.take(8)

        isJoining = true
        updateButtonsState()
        Thread {
            var ok = true
            if (cookie.isNotBlank()) {
                mainHandler.post { setStatus("ตรวจสถานะห้องที่ Save $shortId...") }
                val chk = testServerJoinable(pid, sId, cookie)
                if (chk.kind == "Queued" || chk.kind == "Dead" || chk.kind == "Unknown") {
                    ok = false
                    val msg = when (chk.kind) {
                        "Queued" -> "ห้องที่ Save $shortId เต็ม/ติดคิว · ยังไม่ย้ายห้อง"
                        "Dead" -> "ห้องที่ Save $shortId ปิดไปแล้ว · ยังไม่ย้ายห้อง"
                        else -> "ห้องที่ Save $shortId สถานะไม่แน่นอน (${formatUnknownDetail(chk)}) · ยังไม่ย้ายห้อง"
                    }
                    mainHandler.post { setStatus(msg) }
                }
            }
            val finalOk = ok
            mainHandler.post {
                if (finalOk) {
                    launchRobloxServer(sId, pid, fromSaved = true, fromBack = false)
                }
                isJoining = false
                updateButtonsState()
            }
        }.start()
    }

    private fun launchRobloxServer(serverId: String, placeId: String, fromSaved: Boolean, fromBack: Boolean) {
        val nowMs = System.currentTimeMillis()
        if (!fromBack) {
            val prev = lastJoinedRoom
            if (prev != null && prev.id != serverId) {
                prevServers.removeAll { it.id == prev.id }
                prevServers.add(0, prev)
                while (prevServers.size > 2) {
                    prevServers.removeAt(prevServers.size - 1)
                }
            }
        }

        lastJoinedRoom = RoomRef(serverId, placeId)

        if (!fromSaved && !fromBack) {
            dismissedIds.add(serverId)
            topQueue.removeAll { it == serverId }
            allQueue.removeAll { it == serverId }
            joinedHistory[serverId] = nowMs / 1000L
            nextReadyAtMs = nowMs + 2500L
        }

        persistState()
        updateButtonsState()

        val shortId = serverId.take(8)
        try {
            val deepLink = Uri.parse("roblox://experiences/start?placeId=$placeId&gameInstanceId=$serverId")
            val intent = Intent(Intent.ACTION_VIEW, deepLink).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            startActivity(intent)
            setStatus(if (fromBack) "ย้อนกลับเซิร์ฟเดิม $shortId..." else "เปิดเข้าห้อง $shortId...")
        } catch (_: Exception) {
            setStatus("ไม่พบแอป Roblox ในเครื่อง")
        }
    }

    private fun updateButtonsState() {
        val nowMs = System.currentTimeMillis()

        btnScan.text = if (isScanning) "หยุด" else "สแกน"
        btnScan.background = if (isScanning) makeBg("#DC2626", "#EF4444") else makeBg("#2563EB", "#3B82F6")

        val backCnt = prevServers.size
        val canBack = backCnt > 0 && !isJoining
        btnBack.isEnabled = canBack
        btnBack.text = if (backCnt > 0) "◀ ($backCnt)" else "◀"
        btnBack.background = if (canBack) makeBg("#182236", "#3B82F6") else makeBg("#182236", "#334155")
        btnBack.setTextColor(Color.parseColor(if (canBack) "#F1F5F9" else "#64748B"))

        val hasNext = getCandidateIds().isNotEmpty()
        val canNext = hasNext && !isJoining && nowMs >= nextReadyAtMs
        btnNext.isEnabled = canNext
        btnNext.background = if (canNext) makeBg("#059669", "#10B981") else makeBg("#182236", "#334155")
        btnNext.setTextColor(Color.parseColor(if (canNext) "#FFFFFF" else "#64748B"))

        miniBubble.background = when {
            isScanning -> makeBg("#D91E293B", "#3B82F6", 40f)
            canNext -> makeBg("#D9064E3B", "#10B981", 40f)
            else -> makeBg("#D90F172A", "#64748B", 40f)
        }

        val sId = savedSlotId
        if (!sId.isNullOrBlank()) {
            val remSec = ((savedAtMs + 300_000L - nowMs) / 1000L).toInt()
            if (remSec <= 0) {
                savedSlotId = null
                persistState()
                btnLoad.isEnabled = false
                btnLoad.text = "Load"
                btnLoad.background = makeBg("#182236", "#334155")
                btnLoad.setTextColor(Color.parseColor("#64748B"))
            } else {
                val mm = remSec / 60
                val ss = remSec % 60
                btnLoad.isEnabled = !isJoining
                btnLoad.text = String.format("%02d:%02d", mm, ss)
                btnLoad.background = makeBg("#059669", "#10B981")
                btnLoad.setTextColor(Color.WHITE)
            }
        } else {
            btnLoad.isEnabled = false
            btnLoad.text = "Load"
            btnLoad.background = makeBg("#182236", "#334155")
            btnLoad.setTextColor(Color.parseColor("#64748B"))
        }
    }

    private fun setStatus(msg: String) {
        lblStatus.text = msg
    }

    private fun loadPersistedState() {
        val p = getSharedPreferences("egghopper_prefs", MODE_PRIVATE)
        val sId = p.getString("savedSlotId", null)
        val sPlace = p.getString("savedSlotPlaceId", "") ?: ""
        val sAt = p.getLong("savedAtMs", 0L)
        if (!sId.isNullOrBlank() && (System.currentTimeMillis() - sAt) < 300_000L) {
            savedSlotId = sId
            savedSlotPlaceId = sPlace
            savedAtMs = sAt
        }
    }

    private fun persistState() {
        getSharedPreferences("egghopper_prefs", MODE_PRIVATE).edit()
            .putString("savedSlotId", savedSlotId)
            .putString("savedSlotPlaceId", savedSlotPlaceId)
            .putLong("savedAtMs", savedAtMs)
            .apply()
    }
}
