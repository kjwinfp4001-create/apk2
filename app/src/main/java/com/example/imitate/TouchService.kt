package com.example.imitate

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.os.Handler
import android.os.Looper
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
}
