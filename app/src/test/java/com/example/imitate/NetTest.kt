package com.example.imitate

import org.junit.Assert.assertTrue
import org.junit.Test

/** 가짜 게임: 흰 네모가 나오면 그 위를 탭, 가로 막대가 나오면 왼쪽→오른쪽 드래그, 아무것도 없으면 가만히 */
class NetTest {
    private fun scene(rnd: java.util.Random): Sample {
        val px = ByteArray(S * S) { (rnd.nextInt(30) + 20).toByte() }
        return when (rnd.nextInt(3)) {
            0 -> Sample(px, 0, 0, 0)
            1 -> {
                val x = rnd.nextInt(S - 12); val y = rnd.nextInt(S - 12)
                for (yy in y until y + 12) for (xx in x until x + 12) px[yy * S + xx] = 230.toByte()
                Sample(px, 1, cellOf((x + 6f) / S, (y + 6f) / S), 0)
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
        val data = List(900) { scene(rnd) }
        val test = List(200) { scene(rnd) }
        val net = Net()
        val t0 = System.currentTimeMillis()
        Trainer.train(net, data, 8, {}, { false })
        val acc = Trainer.accuracy(net, test)
        println("학습 시간 ${System.currentTimeMillis() - t0}ms, 맞춘 비율 ${(acc * 100).toInt()}%")
        assertTrue("맞춘 비율이 너무 낮음: $acc", acc > 0.6)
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
        val tap = data.first { it.act == 1 }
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
