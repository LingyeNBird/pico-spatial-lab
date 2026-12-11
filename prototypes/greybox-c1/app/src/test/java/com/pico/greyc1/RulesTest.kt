package com.pico.greyc1

import org.junit.Assert.assertTrue
import org.junit.Test

/** Level checker: for every shot, the default layout must NG, a solution must exist, everything stays in the Volume. */
class RulesTest {
    @Test
    fun allShots() {
        val r = Rules.selfTest(step = 0.001)
        r.lines.forEach { println(it) }
        assertTrue("自检未通过", r.ok)
    }
}
