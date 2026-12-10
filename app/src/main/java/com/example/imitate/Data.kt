package com.example.imitate

import android.content.Context
import java.io.File
import java.io.RandomAccessFile

/** 모은 장면 저장소: 한 장면 = [행동 1바이트][시작 칸][끝 칸][화면 96×96] */
object Data {
    private const val REC = 3 + S * S
    const val MAX = 4000

    fun file(c: Context) = File(c.filesDir, "samples.bin")
    fun modelFile(c: Context) = File(c.filesDir, "model.bin")

    @Synchronized fun count(c: Context) = (file(c).length() / REC).toInt()

    @Synchronized fun counts(c: Context): IntArray {
        val r = IntArray(ACTS)
        val f = file(c); if (!f.exists()) return r
        RandomAccessFile(f, "r").use { raf ->
            val n = (raf.length() / REC).toInt()
            for (i in 0 until n) { raf.seek(i.toLong() * REC); r[(raf.read() and 15).coerceIn(0, ACTS - 1)]++ }
        }
        return r
    }

    @Synchronized fun add(c: Context, s: Sample) {
        if (count(c) >= MAX) return
        file(c).appendBytes(byteArrayOf(head(s), s.pos.toByte(), s.end.toByte()) + s.px)
    }

    @Synchronized fun loadAll(c: Context): List<Sample> {
        val f = file(c); if (!f.exists()) return emptyList()
        val b = f.readBytes()
        return (0 until b.size / REC).map { i ->
            val o = i * REC
            Sample(b.copyOfRange(o + 3, o + REC), b[o].toInt() and 15, b[o + 1].toInt() and 255, b[o + 2].toInt() and 255, (b[o].toInt() shr 4) and 3)
        }
    }

    @Synchronized fun clear(c: Context) { file(c).delete() }

    /** 첫 바이트: 아래 4비트 = 행동, 위 비트 = 누르는 시간 단계 (예전 데이터는 0 = 짧게) */
    private fun head(s: Sample) = (s.act or (s.dur shl 4)).toByte()

    // ---------- 피드백 (RLHF): [행동][시작 칸][끝 칸][좋아요=1 / 싫어요=0][화면] ----------
    private const val FREC = 4 + S * S
    fun fbFile(c: Context) = File(c.filesDir, "feedback.bin")

    @Synchronized fun addFb(c: Context, s: Sample, good: Boolean) {
        if (fbFile(c).length() / FREC >= MAX) return
        fbFile(c).appendBytes(byteArrayOf(head(s), s.pos.toByte(), s.end.toByte(), if (good) 1 else 0) + s.px)
    }

    /** [좋아요 수, 싫어요 수] */
    @Synchronized fun fbCounts(c: Context): IntArray {
        val r = IntArray(2)
        val f = fbFile(c); if (!f.exists()) return r
        RandomAccessFile(f, "r").use { raf ->
            val n = (raf.length() / FREC).toInt()
            for (i in 0 until n) { raf.seek(i.toLong() * FREC + 3); if (raf.read() == 1) r[0]++ else r[1]++ }
        }
        return r
    }

    @Synchronized fun loadFb(c: Context): List<Feedback> {
        val f = fbFile(c); if (!f.exists()) return emptyList()
        val b = f.readBytes()
        return (0 until b.size / FREC).map { i ->
            val o = i * FREC
            Feedback(Sample(b.copyOfRange(o + 4, o + FREC), b[o].toInt() and 15, b[o + 1].toInt() and 255, b[o + 2].toInt() and 255, (b[o].toInt() shr 4) and 3), b[o + 3].toInt() == 1)
        }
    }

    @Synchronized fun clearFb(c: Context) { fbFile(c).delete() }
}
