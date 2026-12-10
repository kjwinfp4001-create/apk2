package com.example.imitate

import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.sqrt

/** 화면 크기(96×96 흑백), 위치 칸(12×12) */
const val S = 96
const val G = 12
const val CELLS = G * G

/** 행동 종류 수: 0=가만히, 1=탭, 2=드래그, 3=동시 탭 */
const val ACTS = 4
/** 누르는 시간 단계: 0=짧게, 1=0.6초, 2=1.5초, 3=3초 */
const val DURS = 4
fun durBin(ms: Long) = when { ms < 300 -> 0; ms < 1000 -> 1; ms < 2200 -> 2; else -> 3 }
fun durMs(bin: Int) = longArrayOf(80, 600, 1500, 3000)[bin.coerceIn(0, 3)]

/**
 * 저장된 한 장면: 화면 + 행동 + 시작 칸 + 끝 칸 + 누르는 시간 단계
 * 드래그: pos→end, 동시 탭: pos와 end 두 군데 (칸 번호 작은 쪽이 pos)
 */
class Sample(val px: ByteArray, val act: Int, val pos: Int, val end: Int, val dur: Int = 0)

/** 사용자 피드백 (RLHF): AI가 한 행동 + 좋아요/싫어요 */
class Feedback(val s: Sample, val good: Boolean)

fun cellOf(nx: Float, ny: Float): Int {
    val cx = (nx * G).toInt().coerceIn(0, G - 1)
    val cy = (ny * G).toInt().coerceIn(0, G - 1)
    return cy * G + cx
}
fun cellX(c: Int) = ((c % G) + 0.5f) / G
fun cellY(c: Int) = ((c / G) + 0.5f) / G
private fun cheb(a: Int, b: Int) = max(kotlin.math.abs(a % G - b % G), kotlin.math.abs(a / G - b / G))

/** 학습되는 값 하나 묶음 (Adam) */
class Param(n: Int) {
    val w = FloatArray(n); val g = FloatArray(n)
    val m = FloatArray(n); val v = FloatArray(n)
}

/** 합성곱 층 (ReLU 포함) */
class Conv(val inC: Int, val outC: Int, val k: Int, val s: Int, val inW: Int, rnd: java.util.Random) {
    val outW = (inW - k) / s + 1
    val w = Param(outC * inC * k * k); val b = Param(outC)
    val y = FloatArray(outC * outW * outW)
    init { val sd = sqrt(2.0 / (inC * k * k)); for (i in w.w.indices) w.w[i] = (rnd.nextGaussian() * sd).toFloat() }

    fun forward(x: FloatArray): FloatArray {
        val W = w.w
        for (o in 0 until outC) for (oy in 0 until outW) for (ox in 0 until outW) {
            var sum = b.w[o]
            for (i in 0 until inC) {
                val wb = (o * inC + i) * k * k
                for (ky in 0 until k) {
                    val xb = (i * inW + oy * s + ky) * inW + ox * s
                    val wr = wb + ky * k
                    for (kx in 0 until k) sum += W[wr + kx] * x[xb + kx]
                }
            }
            y[(o * outW + oy) * outW + ox] = if (sum > 0f) sum else 0f
        }
        return y
    }

    /** dy: 출력 쪽 기울기 (ReLU 전), dx가 필요 없으면 null */
    fun backward(x: FloatArray, dy: FloatArray, dx: FloatArray?) {
        dx?.fill(0f)
        val W = w.w; val GW = w.g
        for (o in 0 until outC) for (oy in 0 until outW) for (ox in 0 until outW) {
            val idx = (o * outW + oy) * outW + ox
            if (y[idx] <= 0f) continue
            val gr = dy[idx]
            if (gr == 0f) continue
            b.g[o] += gr
            for (i in 0 until inC) {
                val wb = (o * inC + i) * k * k
                for (ky in 0 until k) {
                    val xb = (i * inW + oy * s + ky) * inW + ox * s
                    val wr = wb + ky * k
                    for (kx in 0 until k) {
                        GW[wr + kx] += gr * x[xb + kx]
                        if (dx != null) dx[xb + kx] += gr * W[wr + kx]
                    }
                }
            }
        }
    }
}

/** 완전 연결 층 */
class Dense(val inN: Int, val outN: Int, val relu: Boolean, rnd: java.util.Random) {
    val w = Param(inN * outN); val b = Param(outN)
    val y = FloatArray(outN)
    init { val sd = sqrt((if (relu) 2.0 else 1.0) / inN); for (i in w.w.indices) w.w[i] = (rnd.nextGaussian() * sd).toFloat() }

    fun forward(x: FloatArray): FloatArray {
        for (o in 0 until outN) {
            var sum = b.w[o]; val base = o * inN
            for (i in 0 until inN) sum += w.w[base + i] * x[i]
            y[o] = if (relu && sum < 0f) 0f else sum
        }
        return y
    }

    /** dx에 더해 줌 (dx는 미리 0으로) */
    fun backward(x: FloatArray, dy: FloatArray, dx: FloatArray?) {
        for (o in 0 until outN) {
            if (relu && y[o] <= 0f) continue
            val gr = dy[o]
            if (gr == 0f) continue
            b.g[o] += gr; val base = o * inN
            for (i in 0 until inN) {
                w.g[base + i] += gr * x[i]
                if (dx != null) dx[i] += gr * w.w[base + i]
            }
        }
    }
}

class Out(val act: FloatArray, val pos: FloatArray, val end: FloatArray, val dur: FloatArray) {
    val bestDur get() = dur.indices.maxBy { dur[it] }
    val bestAct get() = act.indices.maxBy { act[it] }
    val bestPos get() = pos.indices.maxBy { pos[it] }
    val bestEnd get() = end.indices.maxBy { end[it] }
}

/** 화면을 보고 (가만히/탭/드래그, 시작 칸, 끝 칸)을 고르는 작은 CNN */
class Net(seed: Long = 1) {
    private val rnd = java.util.Random(seed)
    val c1 = Conv(1, 8, 5, 2, S, rnd)            // 96 → 46
    val c2 = Conv(8, 16, 3, 2, c1.outW, rnd)     // 46 → 22
    val c3 = Conv(16, 32, 3, 2, c2.outW, rnd)    // 22 → 10
    private val flat = 32 * c3.outW * c3.outW
    val f1 = Dense(flat, 64, true, rnd)
    val hAct = Dense(64, ACTS, false, rnd)
    val hDur = Dense(64, DURS, false, rnd)
    val hPos = Dense(64, CELLS, false, rnd)
    val hEnd = Dense(64, CELLS, false, rnd)
    private val params = listOf(c1.w, c1.b, c2.w, c2.b, c3.w, c3.b, f1.w, f1.b, hAct.w, hAct.b, hPos.w, hPos.b, hEnd.w, hEnd.b, hDur.w, hDur.b)

    private val x0 = FloatArray(S * S)
    private val d1 = FloatArray(c1.y.size); private val d2 = FloatArray(c2.y.size); private val d3 = FloatArray(c3.y.size)
    private val dh = FloatArray(64)
    private var t = 0

    private fun softmax(a: FloatArray): FloatArray {
        val mx = a.max(); var sum = 0f
        val r = FloatArray(a.size) { exp((a[it] - mx).toDouble()).toFloat().also { e -> sum += e } }
        for (i in r.indices) r[i] /= sum
        return r
    }

    private fun load(px: ByteArray) { for (i in 0 until S * S) x0[i] = (px[i].toInt() and 255) / 255f }

    fun predict(px: ByteArray): Out {
        load(px)
        val h = f1.forward(c3.forward(c2.forward(c1.forward(x0))))
        return Out(softmax(hAct.forward(h)), softmax(hPos.forward(h)), softmax(hEnd.forward(h)), softmax(hDur.forward(h)))
    }

    /**
     * 출력 칸 k에 대한 기울기.
     * 좋은 행동(neg=false): k가 더 잘 나오게 (-log p)
     * 싫어요 받은 행동(neg=true): k가 덜 나오게 (-log(1-p), 너무 세지 않게 10배까지만)
     */
    private fun headGrad(p: FloatArray, k: Int, neg: Boolean, w: Float): FloatArray {
        val g = FloatArray(p.size)
        if (!neg) { for (i in p.indices) g[i] = p[i] * w; g[k] -= w }
        else {
            val f = minOf(p[k] / max(1f - p[k], 1e-4f), 10f) * w
            for (i in p.indices) g[i] = -p[i] * f; g[k] += f
        }
        return g
    }

    /** 한 장면 학습 (기울기만 쌓음), 손실 반환. neg=true면 이 행동을 덜 하게 */
    fun accumulate(s: Sample, neg: Boolean = false, w: Float = 1f): Double {
        val o = predict(s.px)
        var loss = -kotlin.math.ln(max(o.act[s.act], 1e-7f).toDouble())
        dh.fill(0f)
        hAct.backward(f1.y, headGrad(o.act, s.act, neg, w), dh)
        if (s.act != 0) {
            loss -= kotlin.math.ln(max(o.pos[s.pos], 1e-7f).toDouble())
            hPos.backward(f1.y, headGrad(o.pos, s.pos, neg, w), dh)
            loss -= kotlin.math.ln(max(o.dur[s.dur], 1e-7f).toDouble())
            hDur.backward(f1.y, headGrad(o.dur, s.dur, neg, w), dh)
        }
        if (s.act == 2 || s.act == 3) {
            loss -= kotlin.math.ln(max(o.end[s.end], 1e-7f).toDouble())
            hEnd.backward(f1.y, headGrad(o.end, s.end, neg, w), dh)
        }
        d3.fill(0f)
        f1.backward(c3.y, dh, d3)
        c3.backward(c2.y, d3, d2)
        c2.backward(c1.y, d2, d1)
        c1.backward(x0, d1, null)
        return loss
    }

    /** 쌓인 기울기로 한 번 고치기 (Adam) */
    fun step(batch: Int, lr: Float = 1e-3f) {
        t++
        val b1 = 0.9f; val b2 = 0.999f
        val c1f = 1f - Math.pow(b1.toDouble(), t.toDouble()).toFloat()
        val c2f = 1f - Math.pow(b2.toDouble(), t.toDouble()).toFloat()
        for (p in params) for (i in p.w.indices) {
            val g = p.g[i] / batch
            p.m[i] = b1 * p.m[i] + (1 - b1) * g
            p.v[i] = b2 * p.v[i] + (1 - b2) * g * g
            p.w[i] -= lr * (p.m[i] / c1f) / (sqrt(p.v[i] / c2f) + 1e-8f)
            p.g[i] = 0f
        }
    }

    fun save(f: File) {
        val tmp = File(f.path + ".tmp")
        DataOutputStream(tmp.outputStream().buffered()).use { o ->
            o.writeInt(VERSION)
            for (p in params) { o.writeInt(p.w.size); for (v in p.w) o.writeFloat(v) }
        }
        tmp.renameTo(f)
    }

    fun loadFrom(f: File): Boolean = try {
        DataInputStream(f.inputStream().buffered()).use { inp ->
            if (inp.readInt() != VERSION) return false
            for (p in params) {
                if (inp.readInt() != p.w.size) return false
                for (i in p.w.indices) p.w[i] = inp.readFloat()
            }
        }
        true
    } catch (e: Exception) { false }

    companion object {
        const val VERSION = 2
        /** 지금 형식의 AI 파일인지 */
        fun fileOk(f: File): Boolean = try {
            f.exists() && DataInputStream(f.inputStream()).use { it.readInt() == VERSION }
        } catch (e: Exception) { false }
    }
}

/** 학습: 진행률(0~1)을 알려 주고, 맞춘 비율(0~1)을 돌려줌 */
object Trainer {
    fun correct(o: Out, s: Sample): Boolean {
        if (o.bestAct != s.act) return false
        if (s.act != 0 && cheb(o.bestPos, s.pos) > 1) return false
        if ((s.act == 2 || s.act == 3) && cheb(o.bestEnd, s.end) > 1) return false
        return true
    }

    fun accuracy(net: Net, list: List<Sample>): Double =
        if (list.isEmpty()) 0.0 else list.count { correct(net.predict(it.px), it) }.toDouble() / list.size

    private class Item(val s: Sample, val neg: Boolean, val w: Float)

    /** fb: 피드백 (RLHF). 좋아요는 2배로 따라 하고, 싫어요는 덜 하게 */
    fun train(net: Net, all: List<Sample>, epochs: Int, onProgress: (Double) -> Unit, stop: () -> Boolean,
              fb: List<Feedback> = emptyList()): Double {
        val rnd = java.util.Random(7)
        val shuffled = all.shuffled(rnd)
        val nVal = if (all.size >= 30) all.size / 10 else 0
        val valSet = shuffled.take(nVal)
        val trainSet = shuffled.drop(nVal)
        val acts = trainSet.filter { it.act != 0 }.map { Item(it, false, 1f) }
        val nones = trainSet.filter { it.act == 0 }.map { Item(it, false, 1f) }
        val fbItems = fb.map { if (it.good) Item(it.s, false, 2f) else Item(it.s, true, 1f) }
        val batch = 16
        val perEpoch = acts.size + minOf(nones.size, max(acts.size, 10)) + fbItems.size
        val total = (perEpoch * epochs).coerceAtLeast(1)
        var done = 0
        for (e in 0 until epochs) {
            // 가만히 장면이 너무 많으면 행동 장면 수만큼만 섞어서 씀
            val ep = (acts + nones.shuffled(rnd).take(max(acts.size, 10)) + fbItems).shuffled(rnd)
            var inBatch = 0
            for (it in ep) {
                if (stop()) return accuracy(net, valSet.ifEmpty { trainSet })
                net.accumulate(it.s, it.neg, it.w); inBatch++; done++
                if (inBatch == batch) { net.step(batch); inBatch = 0 }
                if (done % 8 == 0) onProgress(done.toDouble() / total)
            }
            if (inBatch > 0) net.step(inBatch)
        }
        onProgress(1.0)
        return accuracy(net, valSet.ifEmpty { trainSet })
    }
}
