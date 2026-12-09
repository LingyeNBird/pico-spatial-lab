package com.pico.spike.draw.recognizer

import com.pico.spike.draw.recognizer.StrokeRecognizer.P3
import com.pico.spike.draw.recognizer.StrokeRecognizer.Shape
import kotlin.math.cos
import kotlin.math.sin
import kotlin.random.Random

/**
 * Generates synthetic "hand drawn" strokes in metres (x right, y up, z towards viewer).
 * Used by unit tests and by the in-app stress test button. The same shapes (in normalised
 * viewport coordinates) are produced by replay/make-path.sh for pico-cli drag replay.
 */
object SyntheticStrokes {

    /** Unit-size outline (roughly -1..1), drawing order as a person would write it. */
    fun outline(shape: Shape): List<Pair<Float, Float>> =
        when (shape) {
            Shape.HENG -> listOf(-1f to 0f, 1f to 0f)
            Shape.SHU -> listOf(0f to 1f, 0f to -1f)
            Shape.TRIANGLE -> listOf(0f to 1f, -0.87f to -0.5f, 0.87f to -0.5f, 0f to 1f)
            Shape.Z -> listOf(-1f to 1f, 1f to 1f, -1f to -1f, 1f to -1f)
            Shape.CIRCLE ->
                (0..48).map {
                    // start at the top, counter-clockwise, like writing an "O"
                    val a = Math.PI / 2 + it / 48.0 * 2 * Math.PI
                    cos(a).toFloat() to sin(a).toFloat()
                }
        }

    /** Densify a polyline so every segment has ~[perSegment] samples. */
    fun densify(poly: List<Pair<Float, Float>>, perSegment: Int = 20): List<Pair<Float, Float>> {
        if (poly.size < 2) return poly
        val out = ArrayList<Pair<Float, Float>>()
        for (i in 1 until poly.size) {
            val (ax, ay) = poly[i - 1]
            val (bx, by) = poly[i]
            for (k in 0 until perSegment) {
                val t = k.toFloat() / perSegment
                out.add((ax + (bx - ax) * t) to (ay + (by - ay) * t))
            }
        }
        out.add(poly.last())
        return out
    }

    fun stroke(
        shape: Shape,
        center: P3 = P3(0f, 0f, 0f),
        halfSize: Float = 0.08f,
        rotationDeg: Float = 0f,
        noise: Float = 0.002f,
        depthWobble: Float = 0.01f,
        reversed: Boolean = false,
        random: Random = Random(1),
    ): List<P3> {
        val base = densify(outline(shape), if (shape == Shape.CIRCLE) 2 else 20)
        val r = Math.toRadians(rotationDeg.toDouble())
        val c = cos(r).toFloat()
        val s = sin(r).toFloat()
        val pts =
            base.mapIndexed { i, (x, y) ->
                val rx = x * c - y * s
                val ry = x * s + y * c
                val t = i.toFloat() / base.size
                P3(
                    center.x + rx * halfSize + (random.nextFloat() - 0.5f) * 2 * noise,
                    center.y + ry * halfSize + (random.nextFloat() - 0.5f) * 2 * noise,
                    center.z + sin(t * Math.PI.toFloat()) * depthWobble,
                )
            }
        return if (reversed) pts.reversed() else pts
    }
}
