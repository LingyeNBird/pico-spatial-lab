package com.pico.spike.splat

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random

/**
 * Pure-Kotlin 3DGS data: procedural generators + writers/readers for the two formats that are
 * simple enough to produce by hand:
 *  - PLY (binary_little_endian, standard INRIA property names; SH0 or SH3).
 *  - SPZ v2 (Niantic, gzip'd struct-of-arrays; see github.com/nianticlabs/spz, MIT).
 * SOG (PlayCanvas, WebP textures + meta.json in a zip) and SPZ4 are NOT generated here.
 *
 * No SDK types in this file, so the same code could run in a JVM unit test.
 */
class SplatCloud(val n: Int) {
    /** Center, meters. */
    val pos = FloatArray(n * 3)
    /** Linear-ish display color 0..1 (what a viewer shows: 0.5 + SH_C0 * f_dc). */
    val color = FloatArray(n * 3)
    /** 0..1 opacity (sigmoid of the PLY value). */
    val alpha = FloatArray(n)
    /** Standard deviation per axis, meters (exp of the PLY value). */
    val scale = FloatArray(n * 3)
    /** Unit quaternion, order w, x, y, z (PLY rot_0..rot_3). */
    val rot = FloatArray(n * 4)
}

object SplatFormats {
    const val SH_C0 = 0.28209479f
    private const val SPZ_MAGIC = 0x5053474e // "NGSP"

    // ================================================================ procedural generators

    /**
     * A 3-armed spiral galaxy in the XY plane (faces +Z, i.e. faces a viewer standing at +Z),
     * radius ≈ [radius] m, plus three AXIS MARKER blobs so the tester can report the SDK's
     * coordinate convention: RED at +X, GREEN at +Y, BLUE at +Z (each [radius]*0.75 from center).
     */
    fun galaxy(n: Int, radius: Float = 0.9f, seed: Int = 1): SplatCloud {
        val rnd = Random(seed)
        val markerEach = min(150, max(30, n / 60))
        val c = SplatCloud(n)
        val core = (n - 3 * markerEach) / 5
        for (i in 0 until n) {
            var x: Float
            var y: Float
            var z: Float
            var r: Float
            var g: Float
            var b: Float
            var sx: Float
            var sy: Float
            var sz: Float
            var a: Float
            var angle = 0f // in-plane orientation of the elongated splat
            val m = i - (n - 3 * markerEach)
            if (m >= 0) {
                // axis markers
                val axis = m / markerEach
                val d = radius * 0.75f
                val j = gauss(rnd) * 0.03f
                x = if (axis == 0) d else 0f
                y = if (axis == 1) d else 0f
                z = if (axis == 2) d else 0f
                x += gauss(rnd) * 0.025f + j
                y += gauss(rnd) * 0.025f
                z += gauss(rnd) * 0.025f
                r = if (axis == 0) 1f else 0.08f
                g = if (axis == 1) 1f else 0.08f
                b = if (axis == 2) 1f else 0.08f
                sx = 0.012f; sy = 0.012f; sz = 0.012f
                a = 0.95f
            } else if (i < core) {
                // bulge: warm, dense, slightly flattened
                val rr = abs(gauss(rnd)) * radius * 0.16f
                val th = rnd.nextFloat() * 2f * PI.toFloat()
                val ph = (rnd.nextFloat() * 2f - 1f)
                val s = sqrt(1f - ph * ph)
                x = rr * s * cos(th)
                y = rr * s * sin(th)
                z = rr * ph * 0.45f
                val t = rnd.nextFloat()
                r = 1f; g = 0.82f + 0.15f * t; b = 0.55f + 0.3f * t
                val sc = 0.010f + 0.02f * rnd.nextFloat()
                sx = sc; sy = sc; sz = sc * 0.6f
                a = 0.35f + 0.4f * rnd.nextFloat()
            } else {
                // arms: logarithmic spiral, 3 arms, scatter grows outward
                val arm = rnd.nextInt(3)
                val t = sqrt(rnd.nextFloat())
                val rr = radius * (0.12f + 0.88f * t)
                val base = arm * 2f * PI.toFloat() / 3f
                val th = base + 2.4f * ln(rr / (radius * 0.12f) + 1f) * 1.6f
                val spread = 0.06f + 0.10f * t
                x = rr * cos(th) + gauss(rnd) * spread * radius * 0.5f
                y = rr * sin(th) + gauss(rnd) * spread * radius * 0.5f
                z = gauss(rnd) * 0.03f * (1.2f - t)
                angle = th + PI.toFloat() / 2f // tangent to the arm
                val hot = rnd.nextFloat()
                when {
                    hot < 0.06f -> { r = 1f; g = 0.35f; b = 0.65f } // pink HII regions
                    hot < 0.55f -> { r = 0.55f; g = 0.7f; b = 1f } // young blue stars
                    else -> { r = 0.92f; g = 0.92f; b = 1f }
                }
                sx = 0.012f + 0.03f * rnd.nextFloat() // elongated along the arm → tests rotations
                sy = sx * 0.35f
                sz = sy * 0.6f
                a = 0.25f + 0.6f * rnd.nextFloat()
            }
            set(c, i, x, y, z, r, g, b, a, sx, sy, sz, angle)
        }
        return c
    }

    /**
     * "Test card": a 0.5 m checkerboard sphere shell (8×6 cells, alternating colors) with a
     * white equator ring. Sharp cell edges make misalignment easy to spot.
     */
    fun checkerSphere(n: Int, radius: Float = 0.5f, seed: Int = 2): SplatCloud {
        val rnd = Random(seed)
        val c = SplatCloud(n)
        val palette = arrayOf(
            floatArrayOf(0.95f, 0.3f, 0.25f), floatArrayOf(0.98f, 0.85f, 0.3f),
            floatArrayOf(0.3f, 0.75f, 0.45f), floatArrayOf(0.3f, 0.5f, 0.95f),
        )
        for (i in 0 until n) {
            val u = rnd.nextFloat() * 2f - 1f
            val th = rnd.nextFloat() * 2f * PI.toFloat()
            val s = sqrt(1f - u * u)
            val x = radius * s * cos(th)
            val y = radius * u
            val z = radius * s * sin(th)
            val lon = ((th / (2f * PI.toFloat())) * 8f).toInt()
            val lat = (((u + 1f) / 2f) * 6f).toInt().coerceAtMost(5)
            val ring = abs(u) < 0.035f
            val col = if (ring) floatArrayOf(1f, 1f, 1f) else palette[(lon + lat) % 2 * 2 + (lat / 3)]
            set(c, i, x, y, z, col[0], col[1], col[2], 0.9f, 0.018f, 0.018f, 0.004f, 0f,
                normal = floatArrayOf(x / radius, y / radius, z / radius))
        }
        return c
    }

    private fun gauss(rnd: Random): Float {
        val u1 = max(1e-7f, rnd.nextFloat())
        val u2 = rnd.nextFloat()
        return sqrt(-2f * ln(u1)) * cos(2f * PI.toFloat() * u2)
    }

    /**
     * Writes one splat. Orientation: either rotate around Z by [angleZ] (flat galaxy splats), or
     * align the thin axis (local z) with [normal] (shell splats).
     */
    private fun set(
        c: SplatCloud, i: Int, x: Float, y: Float, z: Float, r: Float, g: Float, b: Float,
        a: Float, sx: Float, sy: Float, sz: Float, angleZ: Float, normal: FloatArray? = null,
    ) {
        c.pos[i * 3] = x; c.pos[i * 3 + 1] = y; c.pos[i * 3 + 2] = z
        c.color[i * 3] = r; c.color[i * 3 + 1] = g; c.color[i * 3 + 2] = b
        c.alpha[i] = a
        c.scale[i * 3] = sx; c.scale[i * 3 + 1] = sy; c.scale[i * 3 + 2] = sz
        val q =
            if (normal == null) floatArrayOf(cos(angleZ / 2f), 0f, 0f, sin(angleZ / 2f))
            else quatFromTo(0f, 0f, 1f, normal[0], normal[1], normal[2])
        System.arraycopy(q, 0, c.rot, i * 4, 4)
    }

    /** Shortest-arc quaternion (w,x,y,z) rotating unit a onto unit b. */
    private fun quatFromTo(ax: Float, ay: Float, az: Float, bx: Float, by: Float, bz: Float): FloatArray {
        val d = ax * bx + ay * by + az * bz
        if (d < -0.9999f) return floatArrayOf(0f, 1f, 0f, 0f)
        val cx = ay * bz - az * by
        val cy = az * bx - ax * bz
        val cz = ax * by - ay * bx
        val w = 1f + d
        val l = sqrt(w * w + cx * cx + cy * cy + cz * cz)
        return floatArrayOf(w / l, cx / l, cy / l, cz / l)
    }

    // ================================================================ PLY

    private val PLY_BASE = listOf(
        "x", "y", "z", "nx", "ny", "nz", "f_dc_0", "f_dc_1", "f_dc_2",
    )
    private val PLY_TAIL = listOf(
        "opacity", "scale_0", "scale_1", "scale_2", "rot_0", "rot_1", "rot_2", "rot_3",
    )

    /** Standard 3DGS PLY. [sh3] = also write 45 zero f_rest_* (what most trainers export). */
    fun writePly(c: SplatCloud, sh3: Boolean = false): ByteArray {
        val props = PLY_BASE + (if (sh3) (0 until 45).map { "f_rest_$it" } else emptyList()) + PLY_TAIL
        val header = buildString {
            append("ply\nformat binary_little_endian 1.0\n")
            append("comment generated by spike-splat (procedural, CC0)\n")
            append("element vertex ${c.n}\n")
            props.forEach { append("property float $it\n") }
            append("end_header\n")
        }.toByteArray(Charsets.US_ASCII)
        val stride = props.size * 4
        val bb = ByteBuffer.allocate(header.size + c.n * stride).order(ByteOrder.LITTLE_ENDIAN)
        bb.put(header)
        for (i in 0 until c.n) {
            bb.putFloat(c.pos[i * 3]); bb.putFloat(c.pos[i * 3 + 1]); bb.putFloat(c.pos[i * 3 + 2])
            bb.putFloat(0f); bb.putFloat(0f); bb.putFloat(0f)
            for (k in 0..2) bb.putFloat((c.color[i * 3 + k] - 0.5f) / SH_C0)
            if (sh3) repeat(45) { bb.putFloat(0f) }
            val a = c.alpha[i].coerceIn(0.001f, 0.999f)
            bb.putFloat(ln(a / (1f - a)))
            for (k in 0..2) bb.putFloat(ln(max(1e-6f, c.scale[i * 3 + k])))
            for (k in 0..3) bb.putFloat(c.rot[i * 4 + k])
        }
        return bb.array()
    }

    class PlyLayout(val headerBytes: Int, val count: Int, val stride: Int, val props: List<String>) {
        fun offsetOf(name: String) = props.indexOf(name).takeIf { it >= 0 }?.times(4)
    }

    /** Parses a binary_little_endian PLY header with float-only vertex properties. */
    fun parsePlyHeader(head: ByteArray): PlyLayout? {
        val text = String(head, 0, min(head.size, 64 * 1024), Charsets.ISO_8859_1)
        val end = text.indexOf("end_header\n")
        if (!text.startsWith("ply") || end < 0) return null
        var count = -1
        val props = ArrayList<String>()
        var inVertex = false
        var allFloat = true
        var little = false
        for (line in text.substring(0, end).lines()) {
            val t = line.trim().split(Regex("\\s+"))
            when (t.firstOrNull()) {
                "format" -> little = t.getOrNull(1) == "binary_little_endian"
                "element" -> {
                    inVertex = t.getOrNull(1) == "vertex"
                    if (inVertex) count = t.getOrNull(2)?.toIntOrNull() ?: -1
                }
                "property" -> if (inVertex) {
                    if (t.getOrNull(1) != "float" && t.getOrNull(1) != "float32") allFloat = false
                    props += t.last()
                }
            }
        }
        if (!little || !allFloat || count <= 0) return null
        return PlyLayout(end + "end_header\n".length, count, props.size * 4, props)
    }

    // ================================================================ SPZ (v2 writer, v2/v3 reader)

    class SpzHeader(val version: Int, val count: Int, val shDegree: Int, val fracBits: Int, val flags: Int)

    fun writeSpz(c: SplatCloud, fracBits: Int = 12): ByteArray {
        val n = c.n
        val raw = ByteBuffer.allocate(16 + n * (9 + 1 + 3 + 3 + 3)).order(ByteOrder.LITTLE_ENDIAN)
        raw.putInt(SPZ_MAGIC); raw.putInt(2); raw.putInt(n)
        raw.put(0) /*shDegree*/; raw.put(fracBits.toByte()); raw.put(0) /*flags*/; raw.put(0)
        val scaleF = (1 shl fracBits).toFloat()
        for (i in 0 until n * 3) {
            val v = (c.pos[i] * scaleF).roundToInt()
            raw.put((v and 0xff).toByte()); raw.put(((v shr 8) and 0xff).toByte()); raw.put(((v shr 16) and 0xff).toByte())
        }
        for (i in 0 until n) raw.put(u8(c.alpha[i] * 255f))
        for (i in 0 until n * 3) raw.put(u8(((c.color[i] - 0.5f) / SH_C0) * 0.15f * 255f + 127.5f))
        for (i in 0 until n * 3) raw.put(u8((ln(max(1e-6f, c.scale[i])) + 10f) * 16f))
        for (i in 0 until n) {
            var w = c.rot[i * 4]; var x = c.rot[i * 4 + 1]; var y = c.rot[i * 4 + 2]; var z = c.rot[i * 4 + 3]
            val l = sqrt(w * w + x * x + y * y + z * z)
            val sgn = if (w < 0) -1f else 1f
            w *= sgn / l; x *= sgn / l; y *= sgn / l; z *= sgn / l
            raw.put(u8(x * 127.5f + 127.5f)); raw.put(u8(y * 127.5f + 127.5f)); raw.put(u8(z * 127.5f + 127.5f))
        }
        return gzip(raw.array())
    }

    private fun u8(v: Float): Byte = v.roundToInt().coerceIn(0, 255).toByte()

    fun gzip(b: ByteArray): ByteArray {
        val bos = ByteArrayOutputStream(b.size / 2)
        GZIPOutputStream(bos).use { it.write(b) }
        return bos.toByteArray()
    }

    fun gunzip(b: ByteArray): ByteArray = GZIPInputStream(ByteArrayInputStream(b)).use { it.readBytes() }

    fun parseSpzHeader(raw: ByteArray): SpzHeader? {
        if (raw.size < 16) return null
        val bb = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN)
        if (bb.getInt(0) != SPZ_MAGIC) return null
        return SpzHeader(bb.getInt(4), bb.getInt(8), raw[12].toInt() and 0xff, raw[13].toInt() and 0xff, raw[14].toInt() and 0xff)
    }

    private fun shCoeffs(deg: Int) = when (deg) { 0 -> 0; 1 -> 3; 2 -> 8; 3 -> 15; else -> 24 }

    // ================================================================ counting without loading

    /** Splat count from the file header (PLY / SPZ only); null = unknown format. */
    fun countInFile(f: File): Int? = runCatching {
        when (f.extension.lowercase()) {
            "ply" -> f.inputStream().use { parsePlyHeader(readUpTo(it, 64 * 1024))?.count }
            "spz" -> GZIPInputStream(f.inputStream()).use { parseSpzHeader(readUpTo(it, 16))?.count }
            else -> null
        }
    }.getOrNull()

    fun countInBytes(b: ByteArray, ext: String): Int? = runCatching {
        when (ext) {
            "ply" -> parsePlyHeader(b.copyOf(min(b.size, 64 * 1024)))?.count
            "spz" -> GZIPInputStream(ByteArrayInputStream(b)).use { parseSpzHeader(readUpTo(it, 16))?.count }
            else -> null
        }
    }.getOrNull()

    private fun readUpTo(s: InputStream, n: Int): ByteArray {
        val out = ByteArray(n)
        var got = 0
        while (got < n) {
            val r = s.read(out, got, n - got)
            if (r <= 0) break
            got += r
        }
        return out.copyOf(got)
    }

    // ================================================================ slicing (viewpoint puzzle)

    /** Splat positions (meters, file coordinates) + a function that rebuilds a file from a subset. */
    class Sliceable(val ext: String, val count: Int, val xyz: FloatArray, val build: (IntArray) -> ByteArray)

    /** Decodes positions of a PLY (float, LE) or SPZ v2/v3; null if unsupported. */
    fun sliceable(bytes: ByteArray, ext: String): Sliceable? = when (ext) {
        "ply" -> plySliceable(bytes)
        "spz" -> spzSliceable(bytes)
        else -> null
    }

    private fun plySliceable(bytes: ByteArray): Sliceable? {
        val lay = parsePlyHeader(bytes.copyOf(min(bytes.size, 64 * 1024))) ?: return null
        val ox = lay.offsetOf("x") ?: return null
        val oy = lay.offsetOf("y") ?: return null
        val oz = lay.offsetOf("z") ?: return null
        if (bytes.size < lay.headerBytes + lay.count.toLong() * lay.stride) return null
        val bb = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        val xyz = FloatArray(lay.count * 3)
        for (i in 0 until lay.count) {
            val o = lay.headerBytes + i * lay.stride
            xyz[i * 3] = bb.getFloat(o + ox); xyz[i * 3 + 1] = bb.getFloat(o + oy); xyz[i * 3 + 2] = bb.getFloat(o + oz)
        }
        val headerText = String(bytes, 0, lay.headerBytes, Charsets.ISO_8859_1)
        return Sliceable("ply", lay.count, xyz) { idx ->
            val h = headerText.replace(Regex("element vertex \\d+"), "element vertex ${idx.size}")
                .toByteArray(Charsets.ISO_8859_1)
            val out = ByteArray(h.size + idx.size * lay.stride)
            System.arraycopy(h, 0, out, 0, h.size)
            var w = h.size
            for (i in idx) {
                System.arraycopy(bytes, lay.headerBytes + i * lay.stride, out, w, lay.stride)
                w += lay.stride
            }
            out
        }
    }

    private fun spzSliceable(gz: ByteArray): Sliceable? {
        val raw = gunzip(gz)
        val h = parseSpzHeader(raw) ?: return null
        if (h.version != 2 && h.version != 3) return null
        val n = h.count
        val rotB = if (h.version == 3) 4 else 3
        val shB = shCoeffs(h.shDegree) * 3
        // struct-of-arrays: (bytes per point) for each block, in file order
        val blocks = intArrayOf(9, 1, 3, 3, rotB, shB)
        val expected = 16L + n.toLong() * blocks.sum()
        if (raw.size < expected) return null
        val xyz = FloatArray(n * 3)
        val f = (1 shl h.fracBits).toFloat()
        for (i in 0 until n * 3) {
            val o = 16 + i * 3
            var v = (raw[o].toInt() and 0xff) or ((raw[o + 1].toInt() and 0xff) shl 8) or ((raw[o + 2].toInt() and 0xff) shl 16)
            if (v and 0x800000 != 0) v = v or -0x1000000
            xyz[i] = v / f
        }
        return Sliceable("spz", n, xyz) { idx ->
            val m = idx.size
            val out = ByteArray(16 + m * blocks.sum())
            System.arraycopy(raw, 0, out, 0, 16)
            ByteBuffer.wrap(out).order(ByteOrder.LITTLE_ENDIAN).putInt(8, m)
            var srcBase = 16
            var dstBase = 16
            for (bs in blocks) {
                if (bs > 0) for ((j, i) in idx.withIndex()) System.arraycopy(raw, srcBase + i * bs, out, dstBase + j * bs, bs)
                srcBase += n * bs
                dstBase += m * bs
            }
            gzip(out)
        }
    }

    // ================================================================ robust bounds

    /** 2%–98% percentile box (ignores floaters). Returns [minX,minY,minZ,maxX,maxY,maxZ]. */
    fun robustBounds(xyz: FloatArray): FloatArray {
        val n = xyz.size / 3
        val out = FloatArray(6)
        val step = max(1, n / 20000)
        for (k in 0..2) {
            val v = FloatArray((n + step - 1) / step) { xyz[(it * step) * 3 + k] }
            v.sort()
            out[k] = v[(v.size * 0.02f).toInt().coerceIn(0, v.size - 1)]
            out[k + 3] = v[(v.size * 0.98f).toInt().coerceIn(0, v.size - 1)]
        }
        return out
    }
}
