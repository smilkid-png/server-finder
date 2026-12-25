package com.example.eggserverfinder

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ComponentName
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.text.TextUtils
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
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
import java.util.concurrent.atomic.AtomicInteger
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
    private lateinit var miniContainer: LinearLayout
    private lateinit var miniBar: LinearLayout
    private lateinit var miniBubble: Button
    private lateinit var miniBtnNext: Button
    private lateinit var miniLblAlertPreview: TextView
    private lateinit var layoutParams: WindowManager.LayoutParams

    private lateinit var btnScan: Button
    private lateinit var btnBack: Button
    private lateinit var btnNext: Button
    private lateinit var btnSave: Button
    private lateinit var btnLoad: Button
    private lateinit var btnMove: ImageButton
    private lateinit var btnMin: Button
    private lateinit var btnClose: Button
    private lateinit var lblStatus: TextView
    private lateinit var lblAlertPreview: TextView

    private val mainHandler = Handler(Looper.getMainLooper())
    private val scanGeneration = AtomicInteger(0)

    // topQueue holds Top-2 per page ordered LAST scanned page first
    private val topQueue = mutableListOf<String>()
    // allQueue holds all remaining valid rooms in sorted order (used after topQueue runs out)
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

    // UI state cache keys to avoid reallocating GradientDrawable every second
    private var lastScanKey = ""
    private var lastBackKey = ""
    private var lastNextKey = ""
    private var lastLoadKey = ""
    private var lastAlertStyleKey = ""
    private var lastAlertTextKey = ""
    private var lastAlertVisKey = ""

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
        ensureDiscordListenerBound()
        mainHandler.post(tickRunnable)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        ensureDiscordListenerBound()
        when (intent?.action) {
            "ACTION_TOGGLE_COLLAPSE" -> {
                if (::expandedBox.isInitialized) {
                    setCollapsed(!isCollapsed)
                }
            }
            "ACTION_IMPORTANT_TRIGGER" -> {
                val kw = intent.getStringExtra("keyword").orEmpty()
                val jobId = intent.getStringExtra("jobId").orEmpty()
                val placeId = intent.getStringExtra("placeId").orEmpty()
                if (::expandedBox.isInitialized) {
                    updateButtonsState()
                }
                handleImportantKeywordTrigger(kw, jobId, placeId)
            }
        }
        return START_STICKY
    }

    override fun onDestroy() {
        scanGeneration.incrementAndGet()
        mainHandler.removeCallbacks(tickRunnable)
        if (::overlayRoot.isInitialized) {
            try {
                windowManager.removeView(overlayRoot)
            } catch (_: Exception) {
            }
        }
        super.onDestroy()
    }

    private fun ensureDiscordListenerBound() {
        try {
            val enabled = Settings.Secure.getString(contentResolver, "enabled_notification_listeners") ?: return
            if (enabled.contains(packageName)) {
                NotificationListenerService.requestRebind(
                    ComponentName(this, DiscordAlertService::class.java)
                )
            }
        } catch (_: Exception) {
        }
    }

    private fun handleImportantKeywordTrigger(keyword: String, jobId: String, placeId: String) {
        if (isJoining) return
        val label = keyword.ifBlank { "สำคัญ" }
        setStatus("★ พบ '$label' · กำลังสแกนและเข้าเกมอัตโนมัติ...")

        if (jobId.isNotBlank()) {
            val (defaultPlace, cookie, _) = getCfg()
            val targetPlace = placeId.ifBlank { defaultPlace }
            isJoining = true
            updateButtonsState()
            Thread {
                var ready = true
                var fatalMsg: String? = null
                if (cookie.isNotBlank()) {
                    val chk = testServerJoinable(targetPlace, jobId, cookie)
                    when (chk.kind) {
                        "Fatal" -> {
                            ready = false
                            fatalMsg = chk.message.ifBlank { "status=${chk.status}" }
                        }
                        "Queued", "Dead", "Unknown" -> ready = false
                    }
                }
                val finalReady = ready
                val finalFatalMsg = fatalMsg
                mainHandler.post {
                    isJoining = false
                    updateButtonsState()
                    when {
                        finalFatalMsg != null -> setStatus("ตรวจสถานะไม่ได้: $finalFatalMsg")
                        finalReady -> {
                            launchRobloxServer(jobId, targetPlace, fromSaved = false, fromBack = false)
                            // สแกนต่อเบื้องหลังทันทีเพื่อให้คิวถัดไป (Top2 หน้าท้าย + ห้องที่เหลือ) พร้อมกด ▶ ต่อได้
                            startServerScan(autoJoinAfter = false, autoRescanLeft = 0)
                        }
                        else -> startServerScan(autoJoinAfter = true, autoRescanLeft = 2)
                    }
                }
            }.start()
            return
        }

        // ยกเลิกสแกนเดิมอย่างปลอดภัยด้วย scanGeneration แล้วเริ่มสแกนใหม่พร้อมต่อคิวเข้าเกมอัตโนมัติ
        startServerScan(autoJoinAfter = true, autoRescanLeft = 2)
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

    private fun createMoveArrowDrawable(color: Int): Drawable {
        return object : Drawable() {
            private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                this.color = color
                style = Paint.Style.STROKE
                strokeCap = Paint.Cap.ROUND
                strokeJoin = Paint.Join.ROUND
            }
            private val headPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                this.color = color
                style = Paint.Style.FILL
            }
            private val path = Path()

            override fun draw(canvas: Canvas) {
                val b = bounds
                if (b.isEmpty) return
                val cx = b.exactCenterX()
                val cy = b.exactCenterY()
                val r = (minOf(b.width(), b.height()) * 0.45f).coerceAtLeast(4f)
                val head = r * 0.38f
                val shaftEnd = r - head * 0.55f
                paint.strokeWidth = (r * 0.16f).coerceAtLeast(1.8f)

                // Horizontal & vertical cross shafts
                canvas.drawLine(cx - shaftEnd, cy, cx + shaftEnd, cy, paint)
                canvas.drawLine(cx, cy - shaftEnd, cx, cy + shaftEnd, paint)

                // Up arrow
                path.reset()
                path.moveTo(cx, cy - r)
                path.lineTo(cx - head * 0.7f, cy - r + head)
                path.lineTo(cx + head * 0.7f, cy - r + head)
                path.close()
                canvas.drawPath(path, headPaint)

                // Down arrow
                path.reset()
                path.moveTo(cx, cy + r)
                path.lineTo(cx - head * 0.7f, cy + r - head)
                path.lineTo(cx + head * 0.7f, cy + r - head)
                path.close()
                canvas.drawPath(path, headPaint)

                // Left arrow
                path.reset()
                path.moveTo(cx - r, cy)
                path.lineTo(cx - r + head, cy - head * 0.7f)
                path.lineTo(cx - r + head, cy + head * 0.7f)
                path.close()
                canvas.drawPath(path, headPaint)

                // Right arrow
                path.reset()
                path.moveTo(cx + r, cy)
                path.lineTo(cx + r - head, cy - head * 0.7f)
                path.lineTo(cx + r - head, cy + head * 0.7f)
                path.close()
                canvas.drawPath(path, headPaint)
            }

            override fun setAlpha(alpha: Int) {
                paint.alpha = alpha
                headPaint.alpha = alpha
            }

            override fun setColorFilter(colorFilter: ColorFilter?) {
                paint.colorFilter = colorFilter
                headPaint.colorFilter = colorFilter
            }

            @Deprecated("Deprecated in Java")
            override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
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

        // --- Collapsed Mini Container: [EH] [▶] + optional keyword preview pill below ---
        miniContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.START
            visibility = View.GONE
        }

        miniBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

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
            background = makeBg("#D90F172A", "#64748B", 40f)
            layoutParams = LinearLayout.LayoutParams(px(38), px(38)).apply {
                rightMargin = px(4)
            }
        }

        miniBtnNext = Button(this).apply {
            text = "▶"
            isAllCaps = false
            textSize = 12f
            setTextColor(Color.parseColor("#64748B"))
            setPadding(0, 0, 0, 0)
            minWidth = 0
            minimumWidth = 0
            minHeight = 0
            minimumHeight = 0
            background = makeBg("#D9182236", "#334155", 40f)
            layoutParams = LinearLayout.LayoutParams(px(38), px(38))
            setOnClickListener { invokeNextQueuedServer() }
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

        miniBar.addView(miniBubble)
        miniBar.addView(miniBtnNext)

        miniLblAlertPreview = TextView(this).apply {
            textSize = 9.5f
            isSingleLine = true
            ellipsize = TextUtils.TruncateAt.END
            maxWidth = px(180)
            setPadding(px(7), px(2), px(7), px(2))
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = px(3)
            }
        }

        miniContainer.addView(miniBar)
        miniContainer.addView(miniLblAlertPreview)

        // --- Expanded Control Bar ---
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
                layoutParams = LinearLayout.LayoutParams(px(wDp), px(30)).apply {
                    rightMargin = px(3)
                }
            }
        }

        btnScan = makeBtn("สแกน", 44, "#2563EB", "#3B82F6")
        btnBack = makeBtn("◀", 40, "#182236", "#334155")
        btnNext = makeBtn("▶", 36, "#182236", "#334155")
        btnSave = makeBtn("Save", 40, "#2563EB", "#3B82F6")
        btnLoad = makeBtn("Load", 56, "#182236", "#334155")
        btnMove = ImageButton(this).apply {
            contentDescription = "ย้ายตำแหน่ง"
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            setImageDrawable(createMoveArrowDrawable(Color.parseColor("#E2E8F0")))
            setPadding(px(6), px(5), px(6), px(5))
            background = makeBg("#182236", "#475569")
            layoutParams = LinearLayout.LayoutParams(px(32), px(30)).apply {
                rightMargin = px(3)
            }
        }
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

        lblAlertPreview = TextView(this).apply {
            textSize = 10f
            isSingleLine = true
            ellipsize = TextUtils.TruncateAt.END
            setPadding(px(7), px(2), px(7), px(2))
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = px(3)
            }
        }
        expandedBox.addView(lblAlertPreview)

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
        overlayRoot.addView(miniContainer)
        windowManager.addView(overlayRoot, layoutParams)
        updateButtonsState()
    }

    private fun setCollapsed(collapse: Boolean) {
        isCollapsed = collapse
        expandedBox.visibility = if (collapse) View.GONE else View.VISIBLE
        miniContainer.visibility = if (collapse) View.VISIBLE else View.GONE
        try {
            windowManager.updateViewLayout(overlayRoot, layoutParams)
        } catch (_: Exception) {
        }
    }

    private fun getCfg(): Triple<String, String, Triple<Int, Int, String>> {
        val p = getSharedPreferences(DiscordAlertService.PREFS_NAME, MODE_PRIVATE)
        val placeId = p.getString("placeId", "107778070777162") ?: "107778070777162"
        val cookie = p.getString("cookie", "") ?: ""
        val maxPing = p.getInt("maxPing", 100)
        val maxPages = p.getInt("maxPages", 3)
        val sortMode = p.getString("sortMode", "players_asc") ?: "players_asc"
        return Triple(placeId, cookie, Triple(maxPing, maxPages, sortMode))
    }

    private fun toggleScan() {
        if (isScanning) {
            scanGeneration.incrementAndGet()
            isScanning = false
            setStatus("หยุดสแกนแล้ว · คงเหลือ ${allQueue.size} ห้อง")
            updateButtonsState()
            return
        }
        startServerScan(autoJoinAfter = false, autoRescanLeft = 0)
    }

    private fun startServerScan(autoJoinAfter: Boolean = false, autoRescanLeft: Int = 0) {
        val myGen = scanGeneration.incrementAndGet()
        val (placeId, cookie, rest) = getCfg()
        val (maxPing, maxPages, sortMode) = rest
        val apiSort = if (sortMode == "players_desc") "Desc" else "Asc"

        isScanning = true
        topQueue.clear()
        allQueue.clear()
        dismissedIds.clear()
        updateButtonsState()
        setStatus("กำลังสแกนหน้า 1/$maxPages...")

        Thread {
            val rawAll = mutableListOf<ServerItem>()
            // Collect Top-2 per page in scanned order; reverse after scan so LAST page comes FIRST
            val pagesTop2 = mutableListOf<List<String>>()
            val seenAll = hashSetOf<String>()
            var orderCounter = 0
            var cursor = ""

            try {
                for (page in 1..maxPages) {
                    if (scanGeneration.get() != myGen) return@Thread

                    var pageJson: JSONObject? = null
                    var attempt = 0
                    while (attempt < 4 && scanGeneration.get() == myGen) {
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
                            mainHandler.post {
                                if (scanGeneration.get() == myGen) {
                                    setStatus("ติด 429 (หน้า $page) รอ ${retrySec}วิ...")
                                }
                            }
                            Thread.sleep(retrySec * 1000L)
                            continue
                        }

                        if (code !in 200..299) {
                            conn.disconnect()
                            mainHandler.post {
                                if (scanGeneration.get() == myGen) {
                                    setStatus("API ตอบ HTTP $code")
                                }
                            }
                            break
                        }

                        val body = BufferedReader(InputStreamReader(conn.inputStream)).use { it.readText() }
                        conn.disconnect()
                        pageJson = JSONObject(body)
                        break
                    }

                    if (pageJson == null || scanGeneration.get() != myGen) break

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
                    val pageTop2 = mutableListOf<String>()
                    for (k in 0 until minOf(2, sortedPage.size)) {
                        pageTop2.add(sortedPage[k].id)
                    }
                    if (pageTop2.isNotEmpty()) {
                        pagesTop2.add(pageTop2)
                    }

                    // Build reversed Top-2 queue (last scanned page first)
                    val reversedTop2 = mutableListOf<String>()
                    val seenTop = hashSetOf<String>()
                    for (pIdx in pagesTop2.size - 1 downTo 0) {
                        for (sid in pagesTop2[pIdx]) {
                            if (seenTop.add(sid)) reversedTop2.add(sid)
                        }
                    }

                    val sortedTotal = sortServers(rawAll, sortMode)
                    val nextCursor = if (!pageJson.isNull("nextPageCursor")) {
                        pageJson.optString("nextPageCursor", "")
                    } else {
                        ""
                    }

                    val snapshotTop = reversedTop2.toList()
                    val snapshotAll = sortedTotal.map { it.id }
                    mainHandler.post {
                        if (scanGeneration.get() != myGen) return@post
                        topQueue.clear()
                        topQueue.addAll(snapshotTop.filter { !dismissedIds.contains(it) })
                        allQueue.clear()
                        allQueue.addAll(snapshotAll.filter { !dismissedIds.contains(it) })
                        updateButtonsState()
                        setStatus("หน้า $page/$maxPages · พบ ${allQueue.size} ห้อง (Top2 หน้าท้ายก่อน: ${topQueue.size})")
                    }

                    if (nextCursor.isBlank()) break
                    cursor = nextCursor
                }
            } catch (e: Exception) {
                mainHandler.post {
                    if (scanGeneration.get() == myGen) {
                        setStatus("สแกนผิดพลาด: ${e.message ?: "Network"}")
                    }
                }
            } finally {
                mainHandler.post {
                    if (scanGeneration.get() != myGen) return@post
                    isScanning = false
                    updateButtonsState()
                    if (allQueue.isEmpty()) {
                        setStatus("ไม่พบห้องที่ผ่านเกณฑ์ (Ping <= $maxPing)")
                    } else {
                        setStatus("สแกนเสร็จ · หน้าท้ายขึ้นก่อน (Top2: ${topQueue.size}, ทั้งหมด: ${allQueue.size})")
                        if (autoJoinAfter && !isJoining) {
                            joinWithPrecheck(getCandidateIds(), autoJoinAfter = true, autoRescanLeft = autoRescanLeft)
                        }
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

    // Priority: 1) Top-2 from each page (last scanned page first), 2) ALL remaining scanned rooms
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

        for (poll in 1..3) {
            var resObj: JSONObject? = null
            for (tryCount in 1..2) {
                try {
                    val conn = (URL("https://gamejoin.roblox.com/v1/join-game-instance").openConnection() as HttpURLConnection).apply {
                        requestMethod = "POST"
                        connectTimeout = 4000
                        readTimeout = 4000
                        doOutput = true
                        setFixedLengthStreamingMode(payload.size)
                        setRequestProperty("Content-Type", "application/json; charset=utf-8")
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
                        return JoinCheckResult("Fatal", status = 403, message = "Cookie หมดอายุ/ติดสิทธิ์ (HTTP 403)")
                    }
                    if (code == 401) {
                        conn.disconnect()
                        return JoinCheckResult("Fatal", status = 401, message = "Cookie หมดอายุ/ไม่ถูกต้อง (HTTP 401)")
                    }
                    if (code == 429) {
                        conn.disconnect()
                        return JoinCheckResult("Fatal", status = 429, message = "เช็กถี่เกินไป (HTTP 429) รอสักครู่")
                    }
                    if (code == 403) {
                        conn.disconnect()
                        return JoinCheckResult("Fatal", status = 403, message = "ตรวจสถานะไม่ได้ (HTTP 403)")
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
            val rawMsg = if (resObj.isNull("message")) "" else resObj.optString("message", "")
            val msgLower = rawMsg.lowercase()
            val hasJoin = !resObj.isNull("joinScript") ||
                (!resObj.isNull("joinScriptUrl") && resObj.optString("joinScriptUrl", "").isNotBlank())

            if (qPos > 0) return JoinCheckResult("Queued", qPos, st, rawMsg)
            if (st == 2) return JoinCheckResult("Ready", 0, st, rawMsg)
            if (st == 6) return JoinCheckResult("Queued", qPos, st, rawMsg)
            // status 12 มักเกี่ยวกับสิทธิ์/Cookie จึงไม่ควรลบห้องทิ้งเป็นห้องตาย
            if (st == 12) {
                val detail = if (rawMsg.isNotBlank()) "status=12 $rawMsg" else "status=12 (เช็ก Cookie/สิทธิ์)"
                return JoinCheckResult("Fatal", 0, st, detail)
            }
            if (st in listOf(3, 4, 5, 10, 11, 14, 15, 16, 17, 18)) {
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
                if (poll < 3) {
                    Thread.sleep(500)
                    continue
                }
                return if (hasJoin) {
                    JoinCheckResult("Ready", 0, st, rawMsg)
                } else {
                    JoinCheckResult("Unknown", 0, st, if (rawMsg.isNotBlank()) "status=$st $rawMsg" else "status=$st")
                }
            }
            return if (hasJoin) {
                JoinCheckResult("Ready", 0, st, rawMsg)
            } else {
                JoinCheckResult("Unknown", 0, st, if (rawMsg.isNotBlank()) "status=$st $rawMsg" else "status=$st")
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

    private fun joinWithPrecheck(
        candidates: List<String>,
        autoJoinAfter: Boolean = false,
        autoRescanLeft: Int = 0
    ) {
        if (isJoining) return
        if (candidates.isEmpty()) {
            if (!isScanning) {
                val nextAuto = autoJoinAfter && autoRescanLeft > 0
                startServerScan(
                    autoJoinAfter = nextAuto,
                    autoRescanLeft = if (nextAuto) autoRescanLeft - 1 else 0
                )
            }
            return
        }

        isJoining = true
        updateButtonsState()
        val (placeId, cookie, _) = getCfg()

        Thread {
            var chosenId: String? = null
            var needRescan = false
            var skippedUnknownCount = 0
            var consecutiveUnknown = 0
            var skippedRemovedCount = 0
            var lastUnknownDetail = ""
            var fatalMsg: String? = null
            try {
                // จำกัดสูงสุด 15 ห้อง + เว้นจังหวะ 150ms กัน Roblox บล็อก HTTP 429
                val maxCheck = minOf(15, candidates.size)
                for (i in 0 until maxCheck) {
                    val cid = candidates[i]
                    val shortId = cid.take(8)
                    if (cookie.isNotBlank()) {
                        if (i > 0) Thread.sleep(150)
                        mainHandler.post { setStatus("ตรวจสถานะห้อง $shortId (${i + 1}/$maxCheck)...") }
                        val chk = testServerJoinable(placeId, cid, cookie)
                        if (chk.kind == "Fatal") {
                            fatalMsg = formatUnknownDetail(chk)
                            break
                        }
                        if (chk.kind == "Queued" || chk.kind == "Dead") {
                            consecutiveUnknown = 0
                            skippedRemovedCount++
                            dismissedIds.add(cid)
                            joinedHistory[cid] = System.currentTimeMillis() / 1000L
                            val txt = if (chk.kind == "Queued") {
                                val qTxt = if (chk.queuePos > 0) " (คิวที่ ${chk.queuePos})" else ""
                                "ห้อง $shortId ต้องต่อคิว$qTxt · ข้ามไปห้องถัดไป..."
                            } else {
                                "ห้อง $shortId ปิดไปแล้ว (status=${chk.status}) · ข้ามไปห้องถัดไป..."
                            }
                            mainHandler.post { setStatus(txt) }
                            continue
                        }
                        if (chk.kind == "Unknown") {
                            skippedUnknownCount++
                            consecutiveUnknown++
                            val detail = formatUnknownDetail(chk)
                            lastUnknownDetail = detail
                            mainHandler.post {
                                setStatus("ห้อง $shortId สถานะไม่แน่นอน ($detail) · ข้ามไปห้องถัดไป...")
                            }
                            // ถ้าไม่แน่นอนติดกัน 3 ห้อง ให้หยุดทันทีแทนการไล่ข้ามทั้งรายการ
                            if (consecutiveUnknown >= 3) break
                            continue
                        }
                    }
                    chosenId = cid
                    break
                }
                if (fatalMsg == null && chosenId == null && consecutiveUnknown < 3 && (skippedRemovedCount > 0 || skippedUnknownCount == 0)) {
                    needRescan = true
                }
            } finally {
                val finalChosen = chosenId
                val finalNeedRescan = needRescan
                val finalUnknownCount = skippedUnknownCount
                val finalUnknownDetail = lastUnknownDetail
                val finalFatalMsg = fatalMsg
                mainHandler.post {
                    if (finalChosen != null) {
                        launchRobloxServer(finalChosen, placeId, fromSaved = false, fromBack = false)
                    }
                    isJoining = false
                    updateButtonsState()
                    if (finalFatalMsg != null) {
                        setStatus("หยุดตรวจ: $finalFatalMsg (เก็บรายการเดิมไว้)")
                    } else if (finalNeedRescan && !isScanning) {
                        val nextAuto = autoJoinAfter && autoRescanLeft > 0
                        setStatus(
                            if (nextAuto) "ห้องชุดนี้ไม่ว่างแล้ว · สแกนใหม่เพื่อเข้าต่ออัตโนมัติ..."
                            else "ห้องในรายการไม่ว่างแล้ว · กำลังสแกนใหม่..."
                        )
                        startServerScan(
                            autoJoinAfter = nextAuto,
                            autoRescanLeft = if (nextAuto) autoRescanLeft - 1 else 0
                        )
                    } else if (finalChosen == null && finalUnknownCount > 0) {
                        setStatus("ตรวจไม่ผ่าน ($finalUnknownDetail) · หยุดเพื่อเก็บรายการเดิมไว้")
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
            var fatalMsg: String? = null
            try {
                while (prevServers.isNotEmpty()) {
                    val prev = prevServers.removeAt(0)
                    mainHandler.post { updateButtonsState() }
                    val pid = prev.placeId.ifBlank { defaultPlace }
                    val shortId = prev.id.take(8)

                    if (cookie.isNotBlank()) {
                        mainHandler.post { setStatus("ตรวจเซิร์ฟเดิม $shortId...") }
                        val chk = testServerJoinable(pid, prev.id, cookie)
                        if (chk.kind == "Fatal") {
                            prevServers.add(0, prev)
                            fatalMsg = formatUnknownDetail(chk)
                            break
                        }
                        if (chk.kind == "Queued" || chk.kind == "Dead" || chk.kind == "Unknown") {
                            val reason = when (chk.kind) {
                                "Queued" -> "ต้องต่อคิว"
                                "Dead" -> "ปิดไปแล้ว (status=${chk.status})"
                                else -> "สถานะไม่แน่นอน (${formatUnknownDetail(chk)})"
                            }
                            mainHandler.post { setStatus("เซิร์ฟเดิม $shortId $reason · เลื่อนถัดไป...") }
                            continue
                        }
                    }
                    chosen = RoomRef(prev.id, pid)
                    break
                }
                if (fatalMsg == null && chosen == null) {
                    fallbackQueue = true
                }
            } finally {
                val finalChosen = chosen
                val finalFallback = fallbackQueue
                val finalFatalMsg = fatalMsg
                mainHandler.post {
                    if (finalChosen != null) {
                        launchRobloxServer(finalChosen.id, finalChosen.placeId, fromSaved = false, fromBack = true)
                    }
                    isJoining = false
                    updateButtonsState()
                    if (finalFatalMsg != null) {
                        setStatus("หยุดตรวจ: $finalFatalMsg")
                    } else if (finalFallback) {
                        val nextCands = getCandidateIds()
                        if (nextCands.isNotEmpty()) {
                            joinWithPrecheck(nextCands)
                        } else if (!isScanning) {
                            setStatus("เซิร์ฟเดิมและคิวไม่ว่าง · กำลังสแกนใหม่...")
                            startServerScan(autoJoinAfter = false)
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

    // Exception per requirement #10: Saved room DOES NOT skip when queued — allow entering queue!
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
            var queuedMsg: String? = null
            if (cookie.isNotBlank()) {
                mainHandler.post { setStatus("ตรวจสถานะห้องที่ Save $shortId...") }
                val chk = testServerJoinable(pid, sId, cookie)
                when (chk.kind) {
                    "Queued" -> {
                        val qTxt = if (chk.queuePos > 0) " (คิวที่ ${chk.queuePos})" else ""
                        queuedMsg = "ห้องที่ Save $shortId มีคิว$qTxt · เข้าต่อคิวตามที่เซฟไว้..."
                    }
                    "Dead" -> {
                        ok = false
                        mainHandler.post { setStatus("ห้องที่ Save $shortId ปิดไปแล้ว · ยังไม่ย้ายห้อง") }
                    }
                    "Fatal" -> {
                        ok = false
                        mainHandler.post {
                            setStatus("ห้องที่ Save $shortId ตรวจไม่ได้ (${formatUnknownDetail(chk)}) · ยังไม่ย้ายห้อง")
                        }
                    }
                    "Unknown" -> {
                        ok = false
                        mainHandler.post {
                            setStatus("ห้องที่ Save $shortId สถานะไม่แน่นอน (${formatUnknownDetail(chk)}) · ยังไม่ย้ายห้อง")
                        }
                    }
                }
            }
            val finalOk = ok
            val finalQueuedMsg = queuedMsg
            mainHandler.post {
                if (finalOk) {
                    if (finalQueuedMsg != null) setStatus(finalQueuedMsg)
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
            if (!fromSaved) {
                setStatus(if (fromBack) "ย้อนกลับเซิร์ฟเดิม $shortId..." else "เปิดเข้าห้อง $shortId...")
            }
        } catch (_: Exception) {
            setStatus("ไม่พบแอป Roblox ในเครื่อง")
        }
    }

    private fun updateButtonsState() {
        val nowMs = System.currentTimeMillis()
        val prefs = getSharedPreferences(DiscordAlertService.PREFS_NAME, MODE_PRIVATE)
        val alertUntilMs = prefs.getLong(DiscordAlertService.PREF_ALERT_UNTIL_MS, 0L)
        val alertImportant = prefs.getBoolean(DiscordAlertService.PREF_ALERT_IMPORTANT, false)
        val alertKeyword = prefs.getString(DiscordAlertService.PREF_ALERT_KEYWORD, "").orEmpty().trim()
        val alertActive = nowMs < alertUntilMs
        val alertColorMode = when {
            alertActive && alertImportant -> "gold"
            alertActive -> "purple"
            else -> "none"
        }

        val showPreview = alertActive && alertKeyword.isNotEmpty()
        val alertVisKey = "$showPreview"
        if (alertVisKey != lastAlertVisKey) {
            lastAlertVisKey = alertVisKey
            val vis = if (showPreview) View.VISIBLE else View.GONE
            lblAlertPreview.visibility = vis
            miniLblAlertPreview.visibility = vis
            try {
                windowManager.updateViewLayout(overlayRoot, layoutParams)
            } catch (_: Exception) {
            }
        }
        if (showPreview) {
            val styleKey = alertColorMode
            if (styleKey != lastAlertStyleKey) {
                lastAlertStyleKey = styleKey
                if (alertColorMode == "gold") {
                    lblAlertPreview.background = makeBg("#FACC15", "#FEF08A", 6f)
                    lblAlertPreview.setTextColor(Color.parseColor("#111827"))
                    miniLblAlertPreview.background = makeBg("#E6FACC15", "#FEF08A", 8f)
                    miniLblAlertPreview.setTextColor(Color.parseColor("#111827"))
                } else {
                    lblAlertPreview.background = makeBg("#A855F7", "#E9D5FF", 6f)
                    lblAlertPreview.setTextColor(Color.WHITE)
                    miniLblAlertPreview.background = makeBg("#E6A855F7", "#E9D5FF", 8f)
                    miniLblAlertPreview.setTextColor(Color.WHITE)
                }
            }
            val remSec = ((alertUntilMs - nowMs) / 1000L).coerceAtLeast(0L).toInt()
            val mm = remSec / 60
            val ss = remSec % 60
            val prefix = if (alertImportant) "★" else "●"
            val previewTxt = String.format("%s %s · %02d:%02d", prefix, alertKeyword, mm, ss)
            if (previewTxt != lastAlertTextKey) {
                lastAlertTextKey = previewTxt
                lblAlertPreview.text = previewTxt
                miniLblAlertPreview.text = previewTxt
            }
        } else {
            lastAlertStyleKey = ""
            lastAlertTextKey = ""
        }

        val scanKey = "$isScanning"
        if (scanKey != lastScanKey) {
            lastScanKey = scanKey
            btnScan.text = if (isScanning) "หยุด" else "สแกน"
            btnScan.background = if (isScanning) makeBg("#DC2626", "#EF4444") else makeBg("#2563EB", "#3B82F6")
        }

        val backCnt = prevServers.size
        val canBack = backCnt > 0 && !isJoining
        val backKey = "$canBack|$backCnt"
        if (backKey != lastBackKey) {
            lastBackKey = backKey
            btnBack.isEnabled = canBack
            btnBack.text = if (backCnt > 0) "◀ ($backCnt)" else "◀"
            btnBack.background = if (canBack) makeBg("#182236", "#3B82F6") else makeBg("#182236", "#334155")
            btnBack.setTextColor(Color.parseColor(if (canBack) "#F1F5F9" else "#64748B"))
        }

        val hasNext = getCandidateIds().isNotEmpty()
        val canNext = hasNext && !isJoining && nowMs >= nextReadyAtMs
        val nextKey = "$canNext|$isScanning|$alertColorMode"
        if (nextKey != lastNextKey) {
            lastNextKey = nextKey
            btnNext.isEnabled = canNext
            miniBtnNext.isEnabled = canNext

            when (alertColorMode) {
                "gold" -> {
                    btnNext.background = makeBg("#FACC15", "#FEF08A")
                    btnNext.setTextColor(Color.parseColor("#111827"))
                    miniBtnNext.background = makeBg("#E6FACC15", "#FEF08A", 40f)
                    miniBtnNext.setTextColor(Color.parseColor("#111827"))
                    miniBubble.background = makeBg("#D9422006", "#FACC15", 40f)
                }
                "purple" -> {
                    btnNext.background = makeBg("#A855F7", "#E9D5FF")
                    btnNext.setTextColor(Color.WHITE)
                    miniBtnNext.background = makeBg("#E6A855F7", "#E9D5FF", 40f)
                    miniBtnNext.setTextColor(Color.WHITE)
                    miniBubble.background = makeBg("#D93B0764", "#C084FC", 40f)
                }
                else -> {
                    btnNext.background = if (canNext) makeBg("#059669", "#10B981") else makeBg("#182236", "#334155")
                    btnNext.setTextColor(Color.parseColor(if (canNext) "#FFFFFF" else "#64748B"))
                    miniBtnNext.background = if (canNext) makeBg("#D9059669", "#10B981", 40f) else makeBg("#D9182236", "#334155", 40f)
                    miniBtnNext.setTextColor(Color.parseColor(if (canNext) "#FFFFFF" else "#64748B"))
                    miniBubble.background = when {
                        isScanning -> makeBg("#D91E293B", "#3B82F6", 40f)
                        canNext -> makeBg("#D9064E3B", "#10B981", 40f)
                        else -> makeBg("#D90F172A", "#64748B", 40f)
                    }
                }
            }
        }

        val sId = savedSlotId
        if (!sId.isNullOrBlank()) {
            val remSec = ((savedAtMs + 300_000L - nowMs) / 1000L).toInt()
            if (remSec <= 0) {
                savedSlotId = null
                persistState()
                val loadKey = "empty"
                if (loadKey != lastLoadKey) {
                    lastLoadKey = loadKey
                    btnLoad.isEnabled = false
                    btnLoad.text = "Load"
                    btnLoad.background = makeBg("#182236", "#334155")
                    btnLoad.setTextColor(Color.parseColor("#64748B"))
                }
            } else {
                val mm = remSec / 60
                val ss = remSec % 60
                val txt = String.format("%02d:%02d", mm, ss)
                val loadKey = "$txt|$isJoining"
                if (loadKey != lastLoadKey) {
                    lastLoadKey = loadKey
                    btnLoad.isEnabled = !isJoining
                    btnLoad.text = txt
                    btnLoad.background = makeBg("#059669", "#10B981")
                    btnLoad.setTextColor(Color.WHITE)
                }
            }
        } else {
            val loadKey = "empty"
            if (loadKey != lastLoadKey) {
                lastLoadKey = loadKey
                btnLoad.isEnabled = false
                btnLoad.text = "Load"
                btnLoad.background = makeBg("#182236", "#334155")
                btnLoad.setTextColor(Color.parseColor("#64748B"))
            }
        }
    }

    private fun setStatus(msg: String) {
        lblStatus.text = msg
    }

    private fun loadPersistedState() {
        val p = getSharedPreferences(DiscordAlertService.PREFS_NAME, MODE_PRIVATE)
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
        getSharedPreferences(DiscordAlertService.PREFS_NAME, MODE_PRIVATE).edit()
            .putString("savedSlotId", savedSlotId)
            .putString("savedSlotPlaceId", savedSlotPlaceId)
            .putLong("savedAtMs", savedAtMs)
            .apply()
    }
}
