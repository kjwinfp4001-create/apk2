package com.example.imitate

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.accessibility.AccessibilityEvent

/** 한 손가락: 경로(점 하나면 그 자리 누르기), 시작 시각, 누른 시간 (ms) */
class Stroke(val pts: List<Pair<Float, Float>>, val start: Long, val dur: Long)

/** 접근성 제스처로 탭·드래그·꾹 누르기·동시 터치 보내기 */
class TouchService : AccessibilityService() {
    companion object { @Volatile var inst: TouchService? = null }
    private val main = Handler(Looper.getMainLooper())

    override fun onServiceConnected() { inst = this }
    override fun onUnbind(intent: android.content.Intent?): Boolean { inst = null; return super.onUnbind(intent) }
    override fun onAccessibilityEvent(e: AccessibilityEvent?) {}
    override fun onInterrupt() {}

    /** 한 손가락 */
    fun gesture(pts: List<Pair<Float, Float>>, ms: Long, done: (() -> Unit)? = null) = strokes(listOf(Stroke(pts, 0, ms)), done)

    /** 여러 손가락을 각자 시작 시각·누른 시간대로 동시에 (최대 10개, 총 59초) */
    fun strokes(list: List<Stroke>, done: (() -> Unit)? = null) = main.post {
        val b = GestureDescription.Builder()
        var n = 0
        for (s in list.take(GestureDescription.getMaxStrokeCount())) {
            val start = s.start.coerceIn(0, 58_000)
            val dur = s.dur.coerceIn(1, 59_000 - start)
            val p = Path()
            p.moveTo(s.pts[0].first.coerceAtLeast(0f), s.pts[0].second.coerceAtLeast(0f))
            for (i in 1 until s.pts.size) p.lineTo(s.pts[i].first.coerceAtLeast(0f), s.pts[i].second.coerceAtLeast(0f))
            b.addStroke(GestureDescription.StrokeDescription(p, start, dur)); n++
        }
        if (n == 0) { done?.invoke(); return@post }
        val cb = object : GestureResultCallback() {
            override fun onCompleted(g: GestureDescription?) { done?.invoke() }
            override fun onCancelled(g: GestureDescription?) { done?.invoke() }
        }
        val ok = try { dispatchGesture(b.build(), cb, null) } catch (e: Exception) { false }
        if (!ok) done?.invoke()
    }

    // ---------- 실시간 전달: 손가락이 움직이는 대로 이어서 보내기 (willContinue) ----------
    private var liveSeg: GestureDescription.StrokeDescription? = null
    private var liveAt: Pair<Float, Float>? = null       // 마지막으로 보낸 위치
    private var liveTarget: Pair<Float, Float>? = null   // 손가락의 지금 위치
    private var liveUpReq = false
    private var liveBusy = false
    private var liveActive = false
    private var liveT = 0L
    private var liveDownT = 0L
    private var liveFail: (() -> Unit)? = null
    private var liveDone: (() -> Unit)? = null

    fun liveDown(x: Float, y: Float, onFail: () -> Unit, onDone: () -> Unit) = main.post {
        if (liveActive) finishLive(true)
        liveActive = true; liveUpReq = false; liveBusy = false
        liveFail = onFail; liveDone = onDone
        liveAt = null; liveSeg = null; liveTarget = x.coerceAtLeast(0f) to y.coerceAtLeast(0f)
        liveDownT = SystemClock.uptimeMillis()
        pump()
    }
    fun liveMove(x: Float, y: Float) = main.post { if (liveActive) liveTarget = x.coerceAtLeast(0f) to y.coerceAtLeast(0f) }
    fun liveUp(x: Float, y: Float) = main.post {
        if (!liveActive) return@post
        liveTarget = x.coerceAtLeast(0f) to y.coerceAtLeast(0f); liveUpReq = true; pump()
    }

    private fun finishLive(ok: Boolean) {
        if (!liveActive) return
        liveActive = false
        if (ok) liveDone?.invoke() else liveFail?.invoke()
    }

    /** 앞 조각이 끝나면 바로 다음 조각(30~300ms)을 이어 붙임 → 누르고 있는 동안 계속 눌린 상태 */
    private fun pump() {
        if (!liveActive || liveBusy) return
        val to = liveTarget ?: return
        val from = liveAt
        val t = SystemClock.uptimeMillis()
        val last = liveUpReq
        val p = Path()
        val seg = try {
            if (from == null) {
                p.moveTo(to.first, to.second)
                GestureDescription.StrokeDescription(p, 0, if (last) (t - liveDownT).coerceIn(40, 1000) else 1, !last)
            } else {
                p.moveTo(from.first, from.second); p.lineTo(to.first, to.second)
                liveSeg!!.continueStroke(p, 0, (t - liveT).coerceIn(30, 300), !last)
            }
        } catch (e: Exception) { finishLive(false); return }
        liveSeg = seg; liveAt = to; liveT = t; liveBusy = true
        val cb = object : GestureResultCallback() {
            override fun onCompleted(g: GestureDescription?) { liveBusy = false; if (last) finishLive(true) else pump() }
            override fun onCancelled(g: GestureDescription?) { liveBusy = false; finishLive(false) }
        }
        val ok = try { dispatchGesture(GestureDescription.Builder().addStroke(seg).build(), cb, null) } catch (e: Exception) { false }
        if (!ok) { liveBusy = false; finishLive(false) }
    }
}
