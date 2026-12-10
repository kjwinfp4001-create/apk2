package com.example.imitate

import org.junit.Assert.assertTrue
import org.junit.Test

/** 가짜 게임: 흰 네모가 나오면 그 위를 탭, 가로 막대가 나오면 왼쪽→오른쪽 드래그, 아무것도 없으면 가만히 */
class NetTest {
    private fun scene(rnd: java.util.Random): Sample {
        val px = ByteArray(S * S) { (rnd.nextInt(30) + 20).toByte() }
        return when (rnd.nextInt(4)) {
            0 -> Sample(px, 0, 0, 0)
            1 -> {
                val x = rnd.nextInt(S - 12); val y = rnd.nextInt(S - 12)
                for (yy in y until y + 12) for (xx in x until x + 12) px[yy * S + xx] = 230.toByte()
                Sample(px, 1, cellOf((x + 6f) / S, (y + 6f) / S), 0)
            }
            3 -> {
                // 동시 탭: 흰 네모 두 개, 네모가 크면 꾹 누르기(3초)
                val big = rnd.nextBoolean(); val sz = if (big) 14 else 8
                val xa = rnd.nextInt(S / 2 - sz); val ya = rnd.nextInt(S - sz)
                val xb = S / 2 + rnd.nextInt(S / 2 - sz); val yb = rnd.nextInt(S - sz)
                for ((x, y) in listOf(xa to ya, xb to yb)) for (yy in y until y + sz) for (xx in x until x + sz) px[yy * S + xx] = 230.toByte()
                val c1 = cellOf((xa + sz / 2f) / S, (ya + sz / 2f) / S); val c2 = cellOf((xb + sz / 2f) / S, (yb + sz / 2f) / S)
                Sample(px, 3, minOf(c1, c2), maxOf(c1, c2), if (big) 3 else 0)
            }
            else -> {
                val y = rnd.nextInt(S - 6); val x0 = rnd.nextInt(S / 2 - 10); val x1 = x0 + 30 + rnd.nextInt(S / 2 - 20)
                for (yy in y until y + 4) for (xx in x0..x1) px[yy * S + xx] = 160.toByte()
                Sample(px, 2, cellOf(x0.toFloat() / S, (y + 2f) / S), cellOf(x1.toFloat() / S, (y + 2f) / S))
            }
        }
    }

    @Test fun learnsFakeGame() {
        val rnd = java.util.Random(3)
        val data = List(1200) { scene(rnd) }
        val test = List(200) { scene(rnd) }
        val net = Net()
        val t0 = System.currentTimeMillis()
        Trainer.train(net, data, 10, {}, { false })
        val acc = Trainer.accuracy(net, test)
        println("학습 시간 ${System.currentTimeMillis() - t0}ms, 맞춘 비율 ${(acc * 100).toInt()}%")
        val multi = test.filter { it.act == 3 }
        val durOk = multi.count { net.predict(it.px).bestDur == it.dur }.toDouble() / multi.size
        println("동시 탭 누르는 시간 맞춘 비율 ${(durOk * 100).toInt()}%")
        assertTrue("맞춘 비율이 너무 낮음: $acc", acc > 0.6)
        assertTrue("누르는 시간을 못 배움: $durOk", durOk > 0.7)
    }

    @Test fun saveLoad() {
        val f = java.io.File.createTempFile("net", ".bin")
        val a = Net(5); a.save(f)
        val b = Net(9); assertTrue(b.loadFrom(f))
        val px = ByteArray(S * S) { (it % 251).toByte() }
        assertTrue(a.predict(px).act.contentEquals(b.predict(px).act))
    }

    @Test fun dislikeLowersChoice() {
        val rnd = java.util.Random(4)
        val data = List(300) { scene(rnd) }
        val net = Net()
        Trainer.train(net, data, 4, {}, { false })
        // 실제처럼: AI가 고른 위치에 싫어요
        val scr = data.first { it.act == 1 }
        val choice = net.predict(scr.px).bestPos
        val tap = Sample(scr.px, 1, choice, 0)
        val before = net.predict(tap.px).pos[tap.pos]
        // 같은 행동에 싫어요를 여러 번
        Trainer.train(net, emptyList(), 3, {}, { false }, List(20) { Feedback(tap, false) })
        val after = net.predict(tap.px).pos[tap.pos]
        println("싫어요 전 ${(before * 100).toInt()}% → 후 ${(after * 100).toInt()}%")
        assertTrue("싫어요 뒤에 확률이 안 줄었음: $before → $after", after < before)
    }

    @Test fun likeRaisesChoice() {
        val rnd = java.util.Random(6)
        val net = Net()
        val tap = generateSequence { scene(rnd) }.first { it.act == 1 }
        val before = net.predict(tap.px).pos[tap.pos]
        Trainer.train(net, emptyList(), 3, {}, { false }, List(20) { Feedback(tap, true) })
        val after = net.predict(tap.px).pos[tap.pos]
        assertTrue("좋아요 뒤에 확률이 안 늘었음: $before → $after", after > before)
    }
}
