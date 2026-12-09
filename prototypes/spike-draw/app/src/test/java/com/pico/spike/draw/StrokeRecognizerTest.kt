package com.pico.spike.draw

import com.pico.spike.draw.recognizer.StrokeRecognizer
import com.pico.spike.draw.recognizer.StrokeRecognizer.P3
import com.pico.spike.draw.recognizer.StrokeRecognizer.Shape
import com.pico.spike.draw.recognizer.SyntheticStrokes
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class StrokeRecognizerTest {

    private fun describe(r: StrokeRecognizer.Result) =
        "${r.shape} conf=${"%.2f".format(r.confidence)} reason=${r.reason} f=${r.features} " +
            "P=" + r.pDistances.entries.joinToString { "${it.key}=${"%.1f".format(it.value)}" }

    @Test
    fun recognizesAllShapesUnderVariation() {
        var total = 0
        var fails = 0
        val rnd = Random(42)
        for (shape in Shape.values()) {
            for (rot in listOf(-12f, 0f, 12f)) {
                for (size in listOf(0.04f, 0.08f, 0.2f)) {
                    for (rev in listOf(false, true)) {
                        for (noise in listOf(0.001f, 0.004f)) {
                            total++
                            val pts =
                                SyntheticStrokes.stroke(
                                    shape,
                                    center = P3(0.1f, -0.05f, 0.02f),
                                    halfSize = size,
                                    rotationDeg = rot,
                                    noise = noise * size / 0.08f,
                                    reversed = rev,
                                    random = rnd,
                                )
                            val r = StrokeRecognizer.recognize(pts)
                            if (r.shape != shape) {
                                fails++
                                println("FAIL $shape rot=$rot size=$size rev=$rev noise=$noise -> ${describe(r)}")
                            }
                        }
                    }
                }
            }
        }
        println("synthetic accuracy: ${total - fails}/$total")
        assertEquals("all synthetic variants should be recognised", 0, fails)
    }

    @Test
    fun printsTypicalScores() {
        for (shape in Shape.values()) {
            println("$shape -> ${describe(StrokeRecognizer.recognize(SyntheticStrokes.stroke(shape)))}")
        }
    }

    /** Replay paths in normalized viewport coords may be stretched if the viewport is not square. */
    @Test
    fun toleratesAspectDistortion() {
        for (sx in listOf(0.6f, 1.6f)) {
            for (shape in Shape.values()) {
                val pts = SyntheticStrokes.stroke(shape).map { P3(it.x * sx, it.y, it.z) }
                val r = StrokeRecognizer.recognize(pts)
                assertEquals("sx=$sx ${describe(r)}", shape, r.shape)
            }
        }
    }

    @Test
    fun rejectsDiagonalAndTiny() {
        val diag = SyntheticStrokes.stroke(Shape.HENG, rotationDeg = 45f)
        assertNull(StrokeRecognizer.recognize(diag).shape)
        val tiny = SyntheticStrokes.stroke(Shape.CIRCLE, halfSize = 0.005f)
        assertNull(StrokeRecognizer.recognize(tiny).shape)
    }
}
