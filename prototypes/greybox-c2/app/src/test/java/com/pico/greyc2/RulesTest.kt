package com.pico.greyc2

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 关卡机器人：几何、1-1 搓日、1-2 默认无解 / 改布局可解、4-2 鹊桥。打印的表格就是报告用的数字。 */
class RulesTest {
    @Test
    fun levelRobot() {
        val r = Robot.selfTest(full = true)
        r.lines.forEach { println(it) }
        r.headline.forEach { println("== $it") }
        assertTrue("自检未通过", r.ok)
    }

    @Test
    fun hysteresis() {
        // 上行要越过 15° + 1°，下行要低于 15° − 1°
        assertEquals(Band.DUSK, bandOf(15.5, Band.DUSK))
        assertEquals(Band.DAY, bandOf(16.1, Band.DUSK))
        assertEquals(Band.DAY, bandOf(14.5, Band.DAY))
        assertEquals(Band.DUSK, bandOf(13.9, Band.DAY))
        assertEquals(Band.NIGHT, bandOf(-30.0, Band.NOON))
        assertEquals(Dist.MID, distOf(0.425, Dist.MID))
        assertEquals(Dist.NEAR, distOf(0.409, Dist.MID))
        assertEquals(Dist.OUT, distOf(1.2, null))
    }

    @Test
    fun skyAndShadow() {
        val t = SkyTracker()
        val s = t.update(Vec3(0.25, 0.25, 0.0))
        assertEquals(45.0, s.e, 1e-6)
        assertEquals(90.0, s.az, 1e-6)
        assertEquals(Band.NOON, s.band)
        assertEquals(Dist.NEAR, s.dist)
        assertTrue(s.scorch && s.bask)
        assertEquals(Band.NIGHT, t.update(null).band)
        assertEquals(0.09, shadowLen(0.05, 5.0), 1e-9)
        assertEquals(0.0, shadowLen(0.05, -3.0), 1e-9)
    }

    @Test
    fun level12RewindKeepsNothing() {
        val lv = Level12()
        val hot = SkyTracker().update(Vec3(0.2, 0.3, 0.0)) // A 烈
        val baskB = SkyTracker().update(Vec3(-0.5, 0.35, 0.0)) // B 晒
        var broke = false
        var t = 0.0
        while (t < 3.0) {
            for (e in lv.step(hot, baskB, 1.0 / 60)) if (e.k == K.BROKEN) broke = true
            t += 1.0 / 60
        }
        assertTrue("晒 0.8 s 应该坏", broke)
        assertTrue(lv.phase != Level12.Phase.WON)
    }
}
