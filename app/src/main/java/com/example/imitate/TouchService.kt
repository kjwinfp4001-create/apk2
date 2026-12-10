package com.example.imitate

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.os.Handler
import android.os.Looper
import android.view.accessibility.AccessibilityEvent

/** 접근성 제스처로 탭·드래그 보내기 */
class TouchService : AccessibilityService() {
    companion object { @Volatile var inst: TouchService? = null }
    private val main = Handler(Looper.getMainLooper())

    override fun onServiceConnected() { inst = this }
    override fun onUnbind(intent: android.content.Intent?): Boolean { inst = null; return super.onUnbind(intent) }
    override fun onAccessibilityEvent(e: AccessibilityEvent?) {}
    override fun onInterrupt() {}

    /** 경로(점 목록)를 ms 동안 따라가기. 점이 하나면 탭. 끝나면 done 호출 */
    fun gesture(pts: List<Pair<Float, Float>>, ms: Long, done: (() -> Unit)? = null) = main.post {
        val p = Path()
        p.moveTo(pts[0].first.coerceAtLeast(0f), pts[0].second.coerceAtLeast(0f))
        for (i in 1 until pts.size) p.lineTo(pts[i].first.coerceAtLeast(0f), pts[i].second.coerceAtLeast(0f))
        val s = GestureDescription.StrokeDescription(p, 0, ms.coerceIn(1, 59_000))
        val cb = object : GestureResultCallback() {
            override fun onCompleted(g: GestureDescription?) { done?.invoke() }
            override fun onCancelled(g: GestureDescription?) { done?.invoke() }
        }
        if (!dispatchGesture(GestureDescription.Builder().addStroke(s).build(), cb, null)) done?.invoke()
    }
}
