package com.example.imitate

import android.content.pm.PackageManager
import rikka.shizuku.Shizuku

/** Shizuku 상태: 0=꺼짐(앱 실행 필요), 1=권한 필요, 2=준비 완료 */
fun shizukuState(): Int = try {
    if (!Shizuku.pingBinder()) 0
    else if (Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED) 1
    else 2
} catch (e: Throwable) { 0 }

/**
 * Shizuku로 폰의 터치 신호(getevent)를 직접 읽음 → 투명 막 없이 게임은 평소대로 바로 반응.
 * ev(종류, 손가락 번호, 화면 x, 화면 y): 종류 0=누름, 1=움직임, 2=뗌
 * map(가로 0~1, 세로 0~1): 터치 장치 좌표(세로 기준) → 지금 화면 좌표 (회전 반영)
 */
class ShizukuTouch(
    private val map: (Float, Float) -> Pair<Float, Float>,
    private val ev: (Int, Int, Float, Float) -> Unit,
    private val err: (String) -> Unit
) {
    @Volatile private var proc: Process? = null
    @Volatile private var stopped = false

    fun start() { Thread({ run() }, "shizuku-touch").start() }
    fun stop() { stopped = true; try { proc?.destroy() } catch (_: Exception) {} }

    private fun exec(cmd: String): Process {
        val m = Shizuku::class.java.getDeclaredMethod("newProcess",
            Array<String>::class.java, Array<String>::class.java, String::class.java)
        m.isAccessible = true
        return m.invoke(null, arrayOf("sh", "-c", cmd), null, null) as Process
    }

    private fun run() {
        try {
            when (shizukuState()) {
                0 -> { err("Shizuku가 꺼져 있어요. Shizuku 앱에서 시작하세요"); return }
                1 -> { err("Shizuku 권한이 없어요. 앱 준비 단계에서 허용하세요"); return }
            }
            // 1) 터치 화면 장치와 좌표 최대값 찾기
            val info = exec("getevent -lp").inputStream.bufferedReader().readText()
            var dev: String? = null; var mx = 0; var my = 0
            var cur: String? = null; var cx = 0; var cy = 0
            fun take() { if (dev == null && cur != null && cx > 0 && cy > 0) { dev = cur; mx = cx; my = cy } }
            val maxRe = Regex("max (\\d+)")
            for (line in info.lines()) {
                if (line.startsWith("add device")) { take(); cur = line.substringAfter(": ").trim(); cx = 0; cy = 0 }
                val m = maxRe.find(line) ?: continue
                if (line.contains("ABS_MT_POSITION_X")) cx = m.groupValues[1].toInt()
                if (line.contains("ABS_MT_POSITION_Y")) cy = m.groupValues[1].toInt()
            }
            take()
            val d = dev ?: run { err("터치 화면 장치를 못 찾았어요"); return }

            // 2) 터치 신호 계속 읽기 (멀티터치 B 방식: 슬롯별 손가락)
            val p = exec("getevent -l $d"); proc = p
            val sx = IntArray(10); val sy = IntArray(10)
            val tid = IntArray(10) { -1 }; val prev = BooleanArray(10)
            val lx = IntArray(10); val ly = IntArray(10)
            var slot = 0
            val ws = Regex("\\s+")
            p.inputStream.bufferedReader().forEachLine { raw ->
                if (stopped) return@forEachLine
                val tk = raw.trim().split(ws)
                if (tk.size < 3) return@forEachLine
                val code = tk[tk.size - 2]; val v = tk[tk.size - 1]
                fun hex() = v.toLongOrNull(16)?.toInt() ?: 0
                when (code) {
                    "ABS_MT_SLOT" -> slot = hex().coerceIn(0, 9)
                    "ABS_MT_TRACKING_ID" -> tid[slot] = if (v == "ffffffff") -1 else hex()
                    "ABS_MT_POSITION_X" -> sx[slot] = hex()
                    "ABS_MT_POSITION_Y" -> sy[slot] = hex()
                    "SYN_REPORT" -> for (s in 0 until 10) {
                        val down = tid[s] != -1
                        val (x, y) = map(sx[s].toFloat() / mx, sy[s].toFloat() / my)
                        if (down && !prev[s]) { ev(0, s, x, y); lx[s] = sx[s]; ly[s] = sy[s] }
                        else if (down && (sx[s] != lx[s] || sy[s] != ly[s])) { ev(1, s, x, y); lx[s] = sx[s]; ly[s] = sy[s] }
                        else if (!down && prev[s]) ev(2, s, x, y)
                        prev[s] = down
                    }
                }
            }
            if (!stopped) err("Shizuku 터치 읽기가 끊겼어요")
        } catch (e: Throwable) {
            if (!stopped) err("Shizuku 오류: ${e.cause?.message ?: e.message}")
        }
    }
}
