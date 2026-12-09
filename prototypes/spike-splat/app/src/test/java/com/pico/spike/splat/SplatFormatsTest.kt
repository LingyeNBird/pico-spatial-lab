package com.pico.spike.splat

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Round-trip checks for the procedural PLY / SPZ writers and the slicer. Also writes the test
 * files to app/build/splat-out/ so they can be `adb push`ed (see README).
 */
class SplatFormatsTest {
    private val out = File("build/splat-out").apply { mkdirs() }

    @Test
    fun plyRoundTripAndSlice() {
        val c = SplatFormats.galaxy(6000)
        val ply = SplatFormats.writePly(c)
        val lay = SplatFormats.parsePlyHeader(ply)
        assertNotNull(lay)
        assertEquals(6000, lay!!.count)
        assertEquals(17 * 4, lay.stride)
        assertEquals(ply.size, lay.headerBytes + 6000 * lay.stride)
        val sl = SplatFormats.sliceable(ply, "ply")!!
        assertEquals(c.pos[3 * 123 + 1], sl.xyz[3 * 123 + 1], 0f)
        val idx = (0 until 6000 step 3).toList().toIntArray()
        val sub = sl.build(idx)
        assertEquals(idx.size, SplatFormats.parsePlyHeader(sub)!!.count)
        File(out, "galaxy-6k.ply").writeBytes(ply)
        File(out, "galaxy-6k-sh3.ply").writeBytes(SplatFormats.writePly(c, sh3 = true))
        File(out, "checker-8k.ply").writeBytes(SplatFormats.writePly(SplatFormats.checkerSphere(8000)))
    }

    @Test
    fun spzRoundTripAndSlice() {
        val c = SplatFormats.galaxy(6000)
        val spz = SplatFormats.writeSpz(c)
        val raw = SplatFormats.gunzip(spz)
        val h = SplatFormats.parseSpzHeader(raw)!!
        assertEquals(2, h.version)
        assertEquals(6000, h.count)
        assertEquals(16 + 6000 * 19, raw.size)
        val sl = SplatFormats.sliceable(spz, "spz")!!
        for (i in listOf(0, 1, 777, 5999)) for (k in 0..2) {
            assertEquals(c.pos[i * 3 + k], sl.xyz[i * 3 + k], 1f / 4096f)
        }
        val idx = intArrayOf(5, 6, 7, 4000)
        val sub = SplatFormats.sliceable(sl.build(idx), "spz")!!
        assertEquals(4, sub.count)
        assertEquals(sl.xyz[4000 * 3], sub.xyz[3 * 3], 0f)
        assertEquals(6000, SplatFormats.countInBytes(spz, "spz"))
        File(out, "galaxy-6k.spz").writeBytes(spz)
    }

    @Test
    fun stressFiles() {
        val big = SplatFormats.galaxy(200_000, radius = 1.5f, seed = 9)
        val spz = SplatFormats.writeSpz(big)
        File(out, "galaxy-200k.spz").writeBytes(spz)
        File(out, "galaxy-200k.ply").writeBytes(SplatFormats.writePly(big))
        assertTrue(spz.size < 200_000 * 19)
    }
}
