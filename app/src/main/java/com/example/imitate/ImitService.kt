package com.example.imitate

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Point
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Looper
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.hypot

/**
 * 녹화(mode 0): 투명 막이 터치를 받아서 그 순간 화면과 함께 저장하고, 같은 터치를 게임에 그대로 보냄.
 *   (누른 위치는 화면에 아무것도 표시하지 않음)
 * 실행(mode 2): AI가 화면을 보고 가만히/탭/드래그를 골라서 직접 누름.
 */
class ImitService : Service() {
    companion object { @Volatile var alive = false }

    private lateinit var wm: WindowManager
    private val ui = Handler(Looper.getMainLooper())
    private lateinit var bg: Handler
    private var proj: MediaProjection? = null
    private var vd: VirtualDisplay? = null
    private var reader: ImageReader? = null
    private var scrW = 0; private var scrH = 0

    private var mode = 0
    @Volatile private var running = false
    private val prefs by lazy { getSharedPreferences("cfg", MODE_PRIVATE) }

    // 최신 화면 (96×96 흑백)
    @Volatile private var latest: ByteArray? = null
    private var lastFrameT = 0L

    // 녹화
    private var layer: View? = null
    private var layerLp: WindowManager.LayoutParams? = null
    @Volatile private var touching = false
    @Volatile private var passing = false
    private var lastTouchEnd = 0L; private var lastNone = 0L
    private var downFrame: ByteArray? = null
    private var downT = 0L
    /** 손가락 하나: 지나간 점들, 누른 시각, 뗀 시각 */
    private class Ptr(val t0: Long) { val pts = ArrayList<Pair<Float, Float>>(); var t1 = -1L; var id = -1 }
    private val active = HashMap<Int, Ptr>()
    private val finished = ArrayList<Ptr>()
    private var recTaps = 0; private var recDrags = 0; private var recMulti = 0; private var recNones = 0

    // 실행
    private var net: Net? = null
    private var lastAct = 0L
    @Volatile private var busy = false
    @Volatile private var judge = "-"
    private var actions = 0
    // RLHF: 최근 AI 행동 (시간, 장면) → 좋아요/싫어요를 누르면 직전 2초 행동에 붙음
    private val recent = ArrayList<Pair<Long, Sample>>()
    private var likes = 0; private var dislikes = 0
    private val rlhf get() = prefs.getBoolean("rlhf", false)
    private val rnd = java.util.Random()
    private fun pick(p: FloatArray): Int {
        var r = rnd.nextFloat(); for (i in p.indices) { r -= p[i]; if (r <= 0f) return i }; return p.size - 1
    }

    // 패널
    private var panel: LinearLayout? = null
    private lateinit var panelLp: WindowManager.LayoutParams
    private var stateText: TextView? = null
    private var infoText: TextView? = null
    private var startBtn: TextView? = null
    private var body: LinearLayout? = null

    private val INK = Color.rgb(17, 17, 17)
    private val SUB = Color.rgb(85, 85, 85)
    private val YEL = Color.rgb(255, 212, 0)
    private val WARN = Color.rgb(178, 34, 34)
    private val MONO = Typeface.MONOSPACE

    override fun onBind(i: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        wm = getSystemService(WINDOW_SERVICE) as WindowManager
        bg = Handler(HandlerThread("cap").apply { start() }.looper)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel("imit", "모방학습 AI", NotificationManager.IMPORTANCE_LOW))
        val n = Notification.Builder(this, "imit").setContentTitle("모방학습 AI 실행 중")
            .setSmallIcon(android.R.drawable.ic_menu_view).build()
        if (Build.VERSION.SDK_INT >= 29) startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        else startForeground(1, n)

        if (proj == null && intent != null) {
            mode = intent.getIntExtra("mode", 0)
            val code = intent.getIntExtra("code", 0)
            @Suppress("DEPRECATION")
            val data: Intent? = intent.getParcelableExtra("data")
            if (data == null) { stopSelf(); return START_NOT_STICKY }
            proj = getSystemService(MediaProjectionManager::class.java).getMediaProjection(code, data)
            proj?.registerCallback(object : MediaProjection.Callback() {
                override fun onStop() { ui.post { stopSelf() } }
            }, ui)
            if (mode == 2) {
                val m = Net()
                net = if (m.loadFrom(Data.modelFile(this))) m else null
            }
            setupCapture()
            bg.postDelayed(ticker, 200)
            if (mode == 0) { if (recMode == 2) startShizuku() else addLayer() }
            showPanel()
            alive = true
            updateStatus()
        }
        return START_NOT_STICKY
    }

    // ---------- 화면 캡처 ----------
    private fun screenSize(): Point {
        val p = Point()
        if (Build.VERSION.SDK_INT >= 30) { val b = wm.currentWindowMetrics.bounds; p.set(b.width(), b.height()) }
        else { @Suppress("DEPRECATION") wm.defaultDisplay.getRealSize(p) }
        return p
    }

    private val SCALE = 0.25f

    @SuppressLint("WrongConstant")
    private fun setupCapture() {
        val s = screenSize(); scrW = s.x; scrH = s.y
        val w = (s.x * SCALE).toInt().coerceAtLeast(S); val h = (s.y * SCALE).toInt().coerceAtLeast(S)
        val dpi = (resources.displayMetrics.densityDpi * SCALE).toInt().coerceAtLeast(60)
        val old = reader
        reader = ImageReader.newInstance(w, h, PixelFormat.RGBA_8888, 2).apply {
            setOnImageAvailableListener({ onFrame() }, bg)
        }
        if (vd == null) vd = proj?.createVirtualDisplay("imit", w, h, dpi,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, reader!!.surface, null, bg)
        else { vd?.resize(w, h, dpi); vd?.surface = reader!!.surface }
        old?.close()
    }

    private var row = ByteArray(0)

    /** 캡처 화면 → 96×96 흑백 (칸마다 4점 평균) */
    private fun shrink(img: android.media.Image): ByteArray {
        val pl = img.planes[0]; val buf = pl.buffer; val rs = pl.rowStride; val ps = pl.pixelStride
        val w = img.width; val h = img.height
        if (row.size < w * ps) row = ByteArray(w * ps)
        val acc = IntArray(S * S)
        for (sy in 0 until S * 2) {
            val y = ((sy + 0.5f) * h / (S * 2)).toInt().coerceIn(0, h - 1)
            buf.position(y * rs); buf.get(row, 0, w * ps)
            val r = sy / 2
            for (sx in 0 until S * 2) {
                val x = ((sx + 0.5f) * w / (S * 2)).toInt().coerceIn(0, w - 1) * ps
                val g = ((row[x].toInt() and 255) * 3 + (row[x + 1].toInt() and 255) * 6 + (row[x + 2].toInt() and 255)) / 10
                acc[r * S + sx / 2] += g
            }
        }
        return ByteArray(S * S) { (acc[it] / 4).toByte() }
    }

    private fun now() = System.nanoTime() / 1_000_000

    private fun onFrame() {
        val img = try { reader?.acquireLatestImage() } catch (e: Exception) { null } ?: return
        try {
            val s = screenSize()
            if (s.x != scrW || s.y != scrH) { bg.post { setupCapture() }; return }
            val t = now()
            if (t - lastFrameT < 100) return
            lastFrameT = t
            val f = shrink(img)
            latest = f
        } finally { img.close() }
    }

    /** 화면이 안 바뀌면 캡처가 새 화면을 안 보내므로, 마지막 화면으로 0.2초마다 계속 판단 */
    private val ticker = object : Runnable {
        override fun run() {
            try {
                val f = latest
                if (running && f != null) {
                    val t = now()
                    if (mode == 0) {
                        // 아무것도 안 누를 때의 화면도 "가만히"로 가끔 저장
                        if (!touching && !passing && t - lastTouchEnd > 800 && t - lastNone > 1500) {
                            lastNone = t; Data.add(this@ImitService, Sample(f, 0, 0, 0)); recNones++
                            ui.post { updateStatus() }
                        }
                    } else runStep(f, t)
                }
            } finally { bg.postDelayed(this, 200) }
        }
    }

    // ---------- 실행 ----------
    private fun runStep(f: ByteArray, t: Long) {
        val m = net ?: return
        if (busy || t - lastAct < 300) return
        val o = m.predict(f)
        // 탐험(피드백 학습이 켜져 있을 때만): 10%는 확률대로 다른 행동·위치를 시도
        val explore = rlhf && prefs.getBoolean("explore", true) && rnd.nextFloat() < 0.1f
        val a = if (explore) pick(o.act) else o.bestAct
        val conf = o.act[a]
        judge = actName(a) + " ${(conf * 100).toInt()}%" + if (explore) " (탐험)" else ""
        ui.post { updateStatus() }
        if (a == 0 || (!explore && conf < prefs.getInt("conf", 60) / 100f)) return
        val ts = TouchService.inst ?: return
        busy = true; lastAct = t; actions++
        val pos = if (explore) pick(o.pos) else o.bestPos
        val end = if (explore) pick(o.end) else o.bestEnd
        val dur = if (explore) pick(o.dur) else o.bestDur
        synchronized(recent) { recent.add(t to Sample(f, a, pos, if (a >= 2) end else 0, dur)); if (recent.size > 30) recent.removeAt(0) }
        val p1 = cellX(pos) * scrW to cellY(pos) * scrH
        val p2 = cellX(end) * scrW to cellY(end) * scrH
        val ms = durMs(dur)
        val done = { ui.postDelayed({ busy = false }, 200); Unit }
        when (a) {
            1 -> ts.gesture(listOf(p1), ms, done)
            2 -> ts.gesture(listOf(p1, p2), maxOf(300L, ms), done)
            else -> ts.strokes(listOf(Stroke(listOf(p1), 0, ms), Stroke(listOf(p2), 0, ms)), done)
        }
    }

    private fun actName(a: Int) = when (a) { 1 -> "탭"; 2 -> "드래그"; 3 -> "동시 탭"; else -> "가만히" }

    /** 좋아요/싫어요: 직전 2초 동안 AI가 한 행동에 점수 붙여 저장 */
    private fun feedback(good: Boolean) {
        val t = now()
        val list = synchronized(recent) { recent.filter { t - it.first <= 2000 }.also { recent.removeAll(it.toSet()) } }
        if (list.isEmpty()) { fbMsg = "직전 2초에 AI가 누른 게 없어요"; updateStatus(); return }
        for (x in list) Data.addFb(this, x.second, good)
        if (good) likes += list.size else dislikes += list.size
        fbMsg = (if (good) "좋아요" else "싫어요") + " +${list.size}"
        updateStatus()
    }
    private var fbMsg = ""

    // ---------- 녹화: 투명 막 ----------
    private fun ovType() = WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
    private fun dp(v: Float) = v * resources.displayMetrics.density
    private fun dpi(v: Int) = (v * resources.displayMetrics.density).toInt()

    @SuppressLint("ClickableViewAccessibility")
    private fun addLayer() {
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT, ovType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE,
            PixelFormat.TRANSLUCENT
        ).apply { gravity = Gravity.TOP or Gravity.START }
        if (Build.VERSION.SDK_INT >= 28) lp.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        val v = View(this)   // 아무것도 그리지 않음 (누른 위치 표시 없음)
        v.setOnTouchListener { _, e -> onLayerTouch(e); true }
        wm.addView(v, lp)
        layer = v; layerLp = lp
    }

    private fun setTouchable(on: Boolean) {
        val v = layer ?: return; val lp = layerLp ?: return
        val f = WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        lp.flags = if (on) lp.flags and f.inv() else lp.flags or f
        try { wm.updateViewLayout(v, lp) } catch (_: Exception) {}
    }

    // 녹화 방식: 0=기본(손 뗀 뒤 전달), 1=실시간 전달(실험), 2=Shizuku(터치 직접 읽기)
    private val recMode get() = prefs.getInt("recMode", 0)
    private var liveId = -1             // 실시간으로 보내는 손가락
    private var liveFin: (() -> Unit)? = null
    private var outPending = 0          // 게임에 보내는 중인 것 수 (0이 되면 막 다시 켬)
    private var modeMsg = ""
    private var shErr = ""
    private var sh: ShizukuTouch? = null
    private val shIgnored = HashSet<Int>()

    private fun onLayerTouch(e: MotionEvent) {
        val t = now()
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> {
                val i = e.actionIndex; val id = e.getPointerId(i)
                val first = active.isEmpty() && finished.isEmpty()
                ptrDown(id, e.getRawX(i), e.getRawY(i), t)
                if (first && recMode == 1 && running) startLive(id, e.getRawX(i), e.getRawY(i))
            }
            MotionEvent.ACTION_MOVE -> for (i in 0 until e.pointerCount) {
                val id = e.getPointerId(i)
                ptrMove(id, e.getRawX(i), e.getRawY(i))
                if (id == liveId) TouchService.inst?.liveMove(e.getRawX(i), e.getRawY(i))
            }
            MotionEvent.ACTION_POINTER_UP, MotionEvent.ACTION_UP -> {
                val i = e.actionIndex; val id = e.getPointerId(i)
                ptrUp(id, e.getRawX(i), e.getRawY(i), t)
                if (id == liveId) TouchService.inst?.liveUp(e.getRawX(i), e.getRawY(i))
                if (active.isEmpty()) finishGesture(true)
            }
            MotionEvent.ACTION_CANCEL -> {
                if (liveId != -1) liveFailed()
                touching = false; active.clear(); finished.clear(); lastTouchEnd = t
            }
        }
    }

    private fun ptrDown(id: Int, x: Float, y: Float, t: Long) {
        if (active.isEmpty() && finished.isEmpty()) { touching = true; downT = t; downFrame = latest?.copyOf() }
        if (active.size + finished.size >= 10) return
        active[id] = Ptr(t).apply { pts.add(x to y); this.id = id }
    }

    private fun ptrMove(id: Int, x: Float, y: Float) {
        val p = active[id] ?: return
        val l = p.pts.last()
        if (p.pts.size < 60 && hypot(x - l.first, y - l.second) > dp(8f)) p.pts.add(x to y)
    }

    private fun ptrUp(id: Int, x: Float, y: Float, t: Long) {
        val p = active.remove(id) ?: return
        p.pts.add(x to y); p.t1 = t
        finished.add(p)
    }

    // ---------- 게임에 보내는 중 표시 (막 통과) ----------
    private fun outStart() { outPending++; passing = true; setTouchable(false) }
    private fun outDone() {
        outPending = maxOf(0, outPending - 1)
        if (outPending == 0) { passing = false; if (running && recMode != 2) setTouchable(true) }
    }
    /** 한 번만 끝나게 */
    private fun once(f: () -> Unit): () -> Unit { var done = false; return { if (!done) { done = true; f() } } }

    // ---------- 실시간 전달 (실험) ----------
    private fun startLive(id: Int, x: Float, y: Float) {
        val ts = TouchService.inst ?: return
        liveId = id
        outStart()
        val fin = once { ui.post { outDone() } }
        liveFin = fin
        ui.postDelayed({ ts.liveDown(x, y, onFail = { ui.post { liveFailed() } }, onDone = { fin() }) }, 20)
    }

    /** 이 폰은 실시간이 안 됨 → 기본 방식으로 */
    private fun liveFailed() {
        if (recMode == 1) {
            prefs.edit().putInt("recMode", 0).apply()
            modeMsg = "이 폰은 실시간 전달이 안 돼요 → 기본 방식으로 바꿨어요"
        }
        liveFin?.invoke(); liveFin = null; liveId = -1
        updateStatus()
    }

    // ---------- Shizuku: 터치 직접 읽기 ----------
    private fun startShizuku() {
        @Suppress("DEPRECATION")
        val disp = wm.defaultDisplay
        sh = ShizukuTouch(
            map = { nx, ny ->
                val s = screenSize(); val w = s.x.toFloat(); val h = s.y.toFloat()
                when (disp.rotation) {
                    android.view.Surface.ROTATION_90 -> ny * w to (1 - nx) * h
                    android.view.Surface.ROTATION_180 -> (1 - nx) * w to (1 - ny) * h
                    android.view.Surface.ROTATION_270 -> (1 - ny) * w to nx * h
                    else -> nx * w to ny * h
                }
            },
            ev = { type, id, x, y -> ui.post { onShizuku(type, id, x, y) } },
            err = { m -> ui.post { shErr = m; updateStatus() } }
        ).also { it.start() }
    }

    private fun inPanel(x: Float, y: Float): Boolean {
        val p = panel ?: return false
        val loc = IntArray(2); p.getLocationOnScreen(loc)
        return x >= loc[0] && x <= loc[0] + p.width && y >= loc[1] && y <= loc[1] + p.height
    }

    private fun onShizuku(type: Int, id: Int, x: Float, y: Float) {
        val t = now()
        when (type) {
            0 -> {
                // 패널을 누른 건 기록하지 않음
                if (!running || inPanel(x, y)) { shIgnored.add(id); return }
                shIgnored.remove(id); ptrDown(id, x, y, t)
            }
            1 -> if (id !in shIgnored) ptrMove(id, x, y)
            else -> {
                if (shIgnored.remove(id)) return
                ptrUp(id, x, y, t)
                if (active.isEmpty()) finishGesture(false)   // 게임은 이미 직접 받았으니 다시 안 보냄
            }
        }
    }

    private fun isDrag(p: Ptr) = hypot(p.pts.last().first - p.pts[0].first, p.pts.last().second - p.pts[0].second) > dp(24f)
    private fun cell(pt: Pair<Float, Float>) = cellOf(pt.first / scrW, pt.second / scrH)

    /** 손가락을 다 떼면: 장면 저장 + (send면) 누른 그대로 게임에 보내기 */
    private fun finishGesture(send: Boolean) {
        val list = finished.sortedBy { it.t0 }
        val lid = liveId; liveId = -1
        touching = false; lastTouchEnd = now()
        active.clear(); finished.clear()
        if (list.isEmpty()) return
        val frame = downFrame
        if (running && frame != null && scrW > 0) record(frame, list)
        if (send) {
            // 실시간으로 이미 보낸 손가락은 빼고 나머지만
            val strokes = list.filter { it.id != lid }.map { p ->
                Stroke(if (isDrag(p)) ArrayList(p.pts) else listOf(p.pts[0]), p.t0 - downT, (p.t1 - p.t0).coerceAtLeast(1))
            }
            if (strokes.isNotEmpty()) passThrough(strokes)
        }
        updateStatus()
    }

    private fun record(frame: ByteArray, list: List<Ptr>) {
        val a = list[0]
        val b = list.getOrNull(1)
        // 두 손가락이 겹친 시간이 있고 둘 다 탭이면 동시 탭
        if (b != null && b.t0 < a.t1 && !isDrag(a) && !isDrag(b)) {
            val c1 = cell(a.pts[0]); val c2 = cell(b.pts[0])
            val dur = durBin(maxOf(a.t1, b.t1) - a.t0)
            Data.add(this, Sample(frame, 3, minOf(c1, c2), maxOf(c1, c2), dur)); recMulti++
            return
        }
        val dur = durBin(a.t1 - a.t0)
        if (!isDrag(a)) { Data.add(this, Sample(frame, 1, cell(a.pts[0]), 0, dur)); recTaps++ }
        else if (prefs.getBoolean("drag", false)) {
            Data.add(this, Sample(frame, 2, cell(a.pts[0]), cell(a.pts.last()), dur)); recDrags++
        }
    }

    /** 막을 잠깐 통과시키고 같은 터치를 게임에 보냄 (동시 터치·꾹 누르기 그대로) */
    private fun passThrough(strokes: List<Stroke>) {
        val ts = TouchService.inst
        if (ts == null) { updateStatus(); return }
        val total = strokes.maxOf { it.start + it.dur }
        outStart()
        val fin = once { outDone() }
        ui.postDelayed({ fin() }, total + 1500)   // 혹시 끝 알림이 안 와도 다시 켜기
        ui.postDelayed({ ts.strokes(strokes) { ui.postDelayed({ fin() }, 30) } }, 30)
    }

    // ---------- 패널 ----------
    private fun label(t: String, size: Float, color: Int, bold: Boolean = false, mono: Boolean = false) = TextView(this).apply {
        text = t; textSize = size; setTextColor(color)
        typeface = if (mono) MONO else if (bold) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
    }
    private fun round(color: Int, r: Float, stroke: Int = INK, sw: Int = 1) = GradientDrawable().apply {
        setColor(color); cornerRadius = dp(r); setStroke(dpi(sw), stroke)
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun showPanel() {
        panelLp = WindowManager.LayoutParams(dpi(220), WindowManager.LayoutParams.WRAP_CONTENT, ovType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE, PixelFormat.TRANSLUCENT
        ).apply { gravity = Gravity.TOP or Gravity.START; x = dpi(16); y = dpi(16) }
        val p = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = round(Color.WHITE, 4f, INK, 2)
            setPadding(dpi(2), dpi(2), dpi(2), dpi(2))
        }
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(dpi(10), dpi(6), dpi(6), dpi(6))
        }
        stateText = label("멈춤", 13f, INK, true)
        header.addView(stateText)
        header.addView(View(this).apply { layoutParams = LinearLayout.LayoutParams(0, 1, 1f) })
        fun sq(t: String, desc: String, f: () -> Unit) = label(t, 14f, INK, true).apply {
            gravity = Gravity.CENTER; contentDescription = desc; background = round(Color.WHITE, 2f)
            layoutParams = LinearLayout.LayoutParams(dpi(30), dpi(30)).apply { leftMargin = dpi(6) }
            setOnClickListener { f() }
        }
        header.addView(sq("–", "접기") { body?.let { it.visibility = if (it.visibility == View.VISIBLE) View.GONE else View.VISIBLE } })
        header.addView(sq("×", "종료") { stopSelf() })
        p.addView(header)
        p.addView(View(this).apply { setBackgroundColor(INK); layoutParams = LinearLayout.LayoutParams(-1, dpi(2)) })

        val b = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dpi(8), dpi(8), dpi(8), dpi(8)) }
        infoText = label("", 12f, INK, mono = true).apply { setPadding(dpi(2), 0, 0, dpi(8)); setLineSpacing(0f, 1.25f) }
        b.addView(infoText)
        startBtn = label("시작", 15f, INK, true).apply {
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(-1, dpi(44))
            setOnClickListener { toggleRun() }
        }
        b.addView(startBtn)
        if (mode == 2 && rlhf) {
            val fr = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(-1, dpi(44)).apply { topMargin = dpi(6) }
            }
            fun fbBtn(t: String, good: Boolean, left: Int) = label(t, 13f, INK, true).apply {
                gravity = Gravity.CENTER; background = round(Color.WHITE, 2f)
                layoutParams = LinearLayout.LayoutParams(0, -1, 1f).apply { leftMargin = left }
                setOnClickListener { feedback(good) }
            }
            fr.addView(fbBtn("좋아요", true, 0)); fr.addView(fbBtn("싫어요", false, dpi(6)))
            b.addView(fr)
        }
        p.addView(b); body = b

        var sx = 0f; var sy = 0f; var ox = 0; var oy = 0
        header.setOnTouchListener { _, e ->
            when (e.action) {
                MotionEvent.ACTION_DOWN -> { sx = e.rawX; sy = e.rawY; ox = panelLp.x; oy = panelLp.y }
                MotionEvent.ACTION_MOVE -> { panelLp.x = ox + (e.rawX - sx).toInt(); panelLp.y = oy + (e.rawY - sy).toInt(); wm.updateViewLayout(p, panelLp) }
            }
            true
        }
        wm.addView(p, panelLp)   // 투명 막보다 나중에 붙여서 패널이 위에 있음
        panel = p
    }

    private fun toggleRun() {
        if (mode == 2 && net == null) { updateStatus(); return }
        running = !running
        if (mode == 0 && recMode != 2) setTouchable(running)
        modeMsg = ""
        updateStatus()
    }

    private fun updateStatus() {
        val name = if (mode == 0) "녹화" else "실행"
        val how = if (mode == 0) when (recMode) { 1 -> " · 실시간"; 2 -> " · Shizuku"; else -> "" } else ""
        stateText?.text = (if (running) "$name 중" else "$name 멈춤") + how
        val warn = when {
            mode == 0 && recMode == 2 && shErr.isNotEmpty() -> shErr
            TouchService.inst == null && !(mode == 0 && recMode == 2) -> "접근성 서비스가 꺼져 있어요"
            mode == 2 && net == null -> "먼저 앱에서 학습하세요"
            else -> null
        }
        infoText?.apply {
            if (warn != null) { text = warn; setTextColor(WARN) }
            else {
                setTextColor(INK)
                text = if (mode == 0) "모은 데이터 ${Data.count(this@ImitService)}\n탭 +$recTaps · 드래그 +$recDrags · 동시 +$recMulti · 가만히 +$recNones" +
                    if (modeMsg.isNotEmpty()) "\n$modeMsg" else ""
                else "판단 $judge\n누른 수 $actions" +
                    if (rlhf) "\n좋아요 $likes · 싫어요 $dislikes" + (if (fbMsg.isNotEmpty()) " · $fbMsg" else "") else ""
            }
        }
        startBtn?.apply {
            text = if (running) "정지" else "시작"
            background = if (running) round(INK, 2f, INK, 2) else round(YEL, 2f, INK, 2)
            setTextColor(if (running) Color.WHITE else INK)
        }
    }

    override fun onDestroy() {
        alive = false; running = false
        bg.removeCallbacks(ticker)
        try { panel?.let { wm.removeView(it) } } catch (_: Exception) {}
        try { layer?.let { wm.removeView(it) } } catch (_: Exception) {}
        sh?.stop()
        vd?.release(); reader?.close(); proj?.stop()
        bg.looper.quitSafely()
        super.onDestroy()
    }
}
