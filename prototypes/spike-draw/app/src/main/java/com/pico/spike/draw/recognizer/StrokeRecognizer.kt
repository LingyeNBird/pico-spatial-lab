package com.pico.spike.draw.recognizer

import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Minimal single-stroke classifier, pure Kotlin, no SDK / Android dependency (unit-testable on JVM).
 *
 * Pipeline:
 *  1. Project the 3D stroke onto the view plane (x right, y up; z = depth is ignored).
 *  2. Resample to N equidistant points.
 *  3. Geometric features: straightness, closure gap, corner count, chord angle.
 *  4. Template matching with the $P point-cloud recognizer (Vatavu et al. 2012), without
 *     rotation normalisation (so 横 and 竖 stay distinct) and with uniform scaling.
 *  5. Rules pick the family (line / closed / open polyline); $P provides a confidence check.
 */
object StrokeRecognizer {

    enum class Shape(val label: String) {
        HENG("横"),
        SHU("竖"),
        CIRCLE("圆"),
        TRIANGLE("三角"),
        Z("Z字"),
    }

    data class P2(val x: Float, val y: Float)

    data class P3(val x: Float, val y: Float, val z: Float)

    data class Features(
        val pathLength: Float,
        val chord: Float,
        val straightness: Float,
        val closureGap: Float, // |end-start| / bbox diagonal
        val corners: Int,
        val chordAngleDeg: Float, // 0 = right, 90 = up, -90 = down
        val bboxW: Float,
        val bboxH: Float,
        val depthRange: Float, // z extent (m) - how "3D" the stroke was
    )

    data class Result(
        val shape: Shape?,
        val confidence: Float,
        val reason: String,
        val features: Features?,
        /** $P distance per template shape (smaller = better). */
        val pDistances: Map<Shape, Float>,
    ) {
        val ok: Boolean
            get() = shape != null
    }

    private const val N = 32
    private const val MIN_PATH_M = 0.03f // 3 cm
    private const val STRAIGHT = 0.90f
    private const val CLOSED_GAP = 0.30f
    private const val CORNER_DEG = 55f
    /** $P distance above which a template match is considered "not that shape". */
    const val P_ACCEPT = 9.0f

    /** shape -> (uniformly normalised variants, per-axis normalised variants) */
    private val templates: Map<Shape, Pair<List<List<P2>>, List<List<P2>>>> by lazy { buildTemplates() }

    fun recognize(points3: List<P3>): Result {
        if (points3.size < 4) return Result(null, 0f, "点数过少(${points3.size})", null, emptyMap())
        val pts = points3.map { P2(it.x, it.y) }
        val zMin = points3.minOf { it.z }
        val zMax = points3.maxOf { it.z }
        val path = pathLength(pts)
        if (path < MIN_PATH_M) {
            return Result(null, 0f, "笔画太短(%.1fcm)".format(path * 100), null, emptyMap())
        }
        // smoothing removes hand / tracking jitter so straightness and corners are stable
        val rs = smooth(resample(pts, 64), 2)
        val f = features(rs, pathLength(rs), zMax - zMin)
        // Lines are compared with uniform scaling (keeps 横/竖 thin). 2D shapes (圆/三角/Z) are
        // compared with per-axis scaling so ovals / squashed triangles still match, unless the
        // stroke itself is thin (per-axis scaling would blow up its jitter).
        val rsN = resample(pts, N)
        val uniformCloud = normalize(rsN, perAxis = false)
        val thinStroke = min(f.bboxW, f.bboxH) / max(1e-6f, max(f.bboxW, f.bboxH)) < 0.25f
        val shapeCloud = if (thinStroke) uniformCloud else normalize(rsN, perAxis = true)
        val dist =
            templates.mapValues { (shape, variants) ->
                val lineShape = shape == Shape.HENG || shape == Shape.SHU
                val cloud = if (lineShape) uniformCloud else shapeCloud
                val tv = if (lineShape || thinStroke) variants.first else variants.second
                tv.minOf { greedyCloudMatch(cloud, it) }
            }

        fun conf(s: Shape) = (1f - dist.getValue(s) / (P_ACCEPT * 1.6f)).coerceIn(0f, 1f)

        // 1. straight line: by straightness, or a thin stroke whose best $P match is a line
        val thin = min(f.bboxW, f.bboxH) / max(1e-6f, max(f.bboxW, f.bboxH)) < 0.25f
        val bestP = dist.minByOrNull { it.value }!!
        val lineByP = thin && (bestP.key == Shape.HENG || bestP.key == Shape.SHU) && bestP.value <= P_ACCEPT
        if (f.straightness >= STRAIGHT || lineByP) {
            val a = abs(f.chordAngleDeg)
            val fromHoriz = min(a, 180f - a)
            return when {
                fromHoriz <= 30f ->
                    Result(Shape.HENG, f.straightness, "直线, 偏离水平%.0f°".format(fromHoriz), f, dist)
                fromHoriz >= 60f ->
                    Result(Shape.SHU, f.straightness, "直线, 偏离水平%.0f°".format(fromHoriz), f, dist)
                else -> Result(null, 0f, "斜线(%.0f°), 不是横也不是竖".format(fromHoriz), f, dist)
            }
        }
        // 2. closed shape: circle vs triangle
        if (f.closureGap <= CLOSED_GAP) {
            val byRule =
                when {
                    f.corners in 2..4 -> Shape.TRIANGLE
                    f.corners <= 1 -> Shape.CIRCLE
                    else -> null
                }
            val byP = if (dist.getValue(Shape.CIRCLE) <= dist.getValue(Shape.TRIANGLE)) Shape.CIRCLE else Shape.TRIANGLE
            val pick = byRule ?: byP
            val d = dist.getValue(pick)
            return if (d <= P_ACCEPT) {
                Result(pick, conf(pick), "闭合, 拐角=${f.corners}, 规则=${byRule?.label ?: "-"}, \$P=${byP.label}", f, dist)
            } else {
                Result(null, 0f, "闭合但与${pick.label}模板差异过大(\$P=%.1f)".format(d), f, dist)
            }
        }
        // 3. open polyline: Z
        val dz = dist.getValue(Shape.Z)
        if (f.corners in 2..3 && dz <= P_ACCEPT) {
            return Result(Shape.Z, conf(Shape.Z), "开放折线, 拐角=${f.corners}", f, dist)
        }
        // 4. fallback: best $P among all, but only if clearly good
        val best = bestP
        return if (best.value <= P_ACCEPT * 0.6f && best.key != Shape.HENG && best.key != Shape.SHU) {
            Result(best.key, conf(best.key), "\$P 兜底匹配, 拐角=${f.corners}", f, dist)
        } else {
            Result(null, 0f, "未识别: 直度%.2f, 闭合间隙%.2f, 拐角%d".format(f.straightness, f.closureGap, f.corners), f, dist)
        }
    }

    // ---------------------------------------------------------------- features

    private fun features(rs: List<P2>, path: Float, depth: Float): Features {
        val first = rs.first()
        val last = rs.last()
        val chord = d(first, last)
        val minX = rs.minOf { it.x }
        val maxX = rs.maxOf { it.x }
        val minY = rs.minOf { it.y }
        val maxY = rs.maxOf { it.y }
        val diag = max(1e-6f, sqrt((maxX - minX).pow(2) + (maxY - minY).pow(2)))
        val gap = chord / diag
        val closed = gap <= CLOSED_GAP
        val angle = Math.toDegrees(atan2((last.y - first.y).toDouble(), (last.x - first.x).toDouble())).toFloat()
        return Features(
            pathLength = path,
            chord = chord,
            straightness = chord / max(path, 1e-6f),
            closureGap = gap,
            corners = countCorners(rs, closed),
            chordAngleDeg = angle,
            bboxW = maxX - minX,
            bboxH = maxY - minY,
            depthRange = depth,
        )
    }

    /** Count sharp turns (> CORNER_DEG) using a +-k window, with non-maximum suppression. */
    fun countCorners(rs: List<P2>, cyclic: Boolean, k: Int = 4): Int {
        val n = rs.size
        if (n < 2 * k + 1) return 0
        // for closed strokes the end point duplicates the start; drop it so the ring is clean
        val ring = if (cyclic) rs.subList(0, n - 1) else rs
        val m = ring.size
        val turn = FloatArray(m)
        for (i in 0 until m) {
            val ia = i - k
            val ib = i + k
            if (!cyclic && (ia < 0 || ib >= m)) continue
            val a = ring[(ia + m) % m]
            val b = ring[i]
            val c = ring[ib % m]
            turn[i] = angleBetween(b.x - a.x, b.y - a.y, c.x - b.x, c.y - b.y)
        }
        var count = 0
        var i = 0
        while (i < m) {
            if (turn[i] >= CORNER_DEG) {
                // walk the run of above-threshold values, count it once
                var j = i
                while (j + 1 < m && turn[j + 1] >= CORNER_DEG) j++
                count++
                i = j + 1
            } else {
                i++
            }
        }
        // a corner run that wraps around the seam was counted twice
        if (cyclic && count > 1 && turn[0] >= CORNER_DEG && turn[m - 1] >= CORNER_DEG) count--
        return count
    }

    private fun angleBetween(ax: Float, ay: Float, bx: Float, by: Float): Float {
        val la = sqrt(ax * ax + ay * ay)
        val lb = sqrt(bx * bx + by * by)
        if (la < 1e-9f || lb < 1e-9f) return 0f
        val c = ((ax * bx + ay * by) / (la * lb)).coerceIn(-1f, 1f)
        return Math.toDegrees(acos(c).toDouble()).toFloat()
    }

    // ---------------------------------------------------------------- $P

    private fun greedyCloudMatch(points: List<P2>, tmpl: List<P2>): Float {
        val n = points.size
        val step = max(1, floor(n.toDouble().pow(0.5)).toInt())
        var best = Float.MAX_VALUE
        var i = 0
        while (i < n) {
            best = min(best, min(cloudDistance(points, tmpl, i), cloudDistance(tmpl, points, i)))
            i += step
        }
        return best
    }

    private fun cloudDistance(a: List<P2>, b: List<P2>, start: Int): Float {
        val n = a.size
        val matched = BooleanArray(n)
        var sum = 0f
        var i = start
        do {
            var minD = Float.MAX_VALUE
            var index = -1
            for (j in 0 until n) {
                if (!matched[j]) {
                    val dd = d(a[i], b[j])
                    if (dd < minD) {
                        minD = dd
                        index = j
                    }
                }
            }
            matched[index] = true
            val weight = 1f - ((i - start + n) % n).toFloat() / n
            sum += weight * minD
            i = (i + 1) % n
        } while (i != start)
        return sum
    }

    /** Translate to centroid, uniform scale so max(bboxW, bboxH) == 1 (keeps line aspect). */
    private fun normalize(pts: List<P2>, perAxis: Boolean): List<P2> {
        val minX = pts.minOf { it.x }
        val maxX = pts.maxOf { it.x }
        val minY = pts.minOf { it.y }
        val maxY = pts.maxOf { it.y }
        val size = max(1e-6f, max(maxX - minX, maxY - minY))
        val sx = if (perAxis) max(1e-6f, maxX - minX) else size
        val sy = if (perAxis) max(1e-6f, maxY - minY) else size
        val cx = pts.sumOf { it.x.toDouble() }.toFloat() / pts.size
        val cy = pts.sumOf { it.y.toDouble() }.toFloat() / pts.size
        // scale so the template unit size maps to ~ $P's usual coordinate range (the original uses
        // the raw scaled value; we multiply by 10 so distances are human-readable numbers)
        return pts.map { P2((it.x - cx) / sx * 10f, (it.y - cy) / sy * 10f) }
    }

    // ---------------------------------------------------------------- geometry helpers

    fun pathLength(pts: List<P2>): Float {
        var s = 0f
        for (i in 1 until pts.size) s += d(pts[i - 1], pts[i])
        return s
    }

    fun resample(pts: List<P2>, n: Int): List<P2> {
        val total = pathLength(pts)
        if (total <= 0f) return List(n) { pts.first() }
        val interval = total / (n - 1)
        val src = pts.toMutableList()
        val out = ArrayList<P2>(n)
        out.add(src[0])
        var acc = 0f
        var i = 1
        while (i < src.size) {
            val dd = d(src[i - 1], src[i])
            if (acc + dd >= interval && dd > 0f) {
                val t = (interval - acc) / dd
                val q = P2(src[i - 1].x + t * (src[i].x - src[i - 1].x), src[i - 1].y + t * (src[i].y - src[i - 1].y))
                out.add(q)
                src.add(i, q)
                acc = 0f
            } else {
                acc += dd
            }
            i++
        }
        while (out.size < n) out.add(src.last())
        return out.subList(0, n)
    }

    /** Moving average with half-window [w]; end points are kept fixed. */
    fun smooth(pts: List<P2>, w: Int): List<P2> {
        if (pts.size < 2 * w + 1) return pts
        return pts.indices.map { i ->
            if (i == 0 || i == pts.size - 1) {
                pts[i]
            } else {
                val a = max(0, i - w)
                val b = min(pts.size - 1, i + w)
                var sx = 0f
                var sy = 0f
                for (j in a..b) {
                    sx += pts[j].x
                    sy += pts[j].y
                }
                P2(sx / (b - a + 1), sy / (b - a + 1))
            }
        }
    }

    private fun d(a: P2, b: P2): Float {
        val dx = a.x - b.x
        val dy = a.y - b.y
        return sqrt(dx * dx + dy * dy)
    }

    // ---------------------------------------------------------------- templates

    private fun buildTemplates(): Map<Shape, Pair<List<List<P2>>, List<List<P2>>>> {
        fun poly(vararg v: Float): List<P2> = (v.indices step 2).map { P2(v[it], v[it + 1]) }
        fun rot(p: List<P2>, deg: Float): List<P2> {
            val r = Math.toRadians(deg.toDouble())
            val c = cos(r).toFloat()
            val s = sin(r).toFloat()
            return p.map { P2(it.x * c - it.y * s, it.x * s + it.y * c) }
        }
        fun t(p: List<P2>) = resample(p, N)
        val circle = (0..64).map { val a = it / 64.0 * 2 * Math.PI; P2(cos(a).toFloat(), sin(a).toFloat()) }
        val tri = poly(0f, 1f, -0.87f, -0.5f, 0.87f, -0.5f, 0f, 1f)
        val z = poly(-1f, 1f, 1f, 1f, -1f, -1f, 1f, -1f)
        return mapOf(
            Shape.HENG to listOf(t(poly(-1f, 0f, 1f, 0f))),
            Shape.SHU to listOf(t(poly(0f, 1f, 0f, -1f))),
            Shape.CIRCLE to listOf(t(circle)),
            Shape.TRIANGLE to listOf(-12f, 0f, 12f, 180f).map { t(rot(tri, it)) },
            Shape.Z to listOf(-10f, 0f, 10f).map { t(rot(z, it)) },
        ).mapValues { (_, v) -> v.map { normalize(it, false) } to v.map { normalize(it, true) } }
    }
}
