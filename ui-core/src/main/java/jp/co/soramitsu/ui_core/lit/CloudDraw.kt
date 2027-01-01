package jp.co.soramitsu.ui_core.lit

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Shader
import android.os.Build
import androidx.annotation.ChecksSdkIntAtLeast
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sqrt

/**
 * What a grain looks like: a small ball of pearl, or of dyed shell, under the same lamp as the rings. Each dye has a row
 * of balls whose colours have turned a little further, so a cloud shimmers as the phone moves. Row 0 is plain pearl;
 * the last row holds soft shadows, in white, to be coloured where they are drawn.
 */
internal class CloudSprites(private val inks: IntArray, dark: Boolean) {
    private val rows = inks.size + 2
    val paint: Paint

    init {
        val pixels = IntArray(PHASES * CELL * rows * CELL)
        fun put(row: Int, cell: IntArray) {
            for (y in 0 until CELL) cell.copyInto(pixels, (row * CELL + y) * PHASES * CELL, y * PHASES * CELL, (y + 1) * PHASES * CELL)
        }
        put(0, balls(null, dark))
        inks.forEachIndexed { index, ink -> put(index + 1, balls(ink, dark)) }
        put(rows - 1, SHADOWS)
        val bitmap = Bitmap.createBitmap(pixels, PHASES * CELL, rows * CELL, Bitmap.Config.ARGB_8888)
        bitmap.setHasMipMap(true)
        paint = Paint(Paint.FILTER_BITMAP_FLAG).apply { shader = BitmapShader(bitmap, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP) }
    }

    fun isFor(wanted: IntArray): Boolean = inks.contentEquals(wanted)

    /** The row of soft shadows. */
    val shadowRow: Int get() = rows - 1

    companion object {
        const val PHASES = 8
        const val CELL = 24

        /** A ball's radius in its cell, and with the clear rim that is drawn with it. */
        const val BALL = 10f
        const val RIM = CELL / 2f / BALL

        private val made = HashMap<Long, IntArray>()

        private fun balls(ink: Int?, dark: Boolean): IntArray = synchronized(made) {
            val key = (ink?.toLong()?.and(0xFFFFFFFFL) ?: -1L) * 2 + if (dark) 1 else 0
            if (made.size > 40) made.clear()
            made.getOrPut(key) { bake(ink, dark) }
        }

        private val SHADOWS: IntArray by lazy {
            IntArray(PHASES * CELL * CELL) { at ->
                val phase = at % (PHASES * CELL) / CELL
                val x = (at % CELL + 0.5f - CELL / 2f) / BALL
                val y = (at / (PHASES * CELL) + 0.5f - CELL / 2f) / BALL
                // From a crisp edge to one that is soft from the middle out.
                val blur = 0.2f + 0.8f * phase / (PHASES - 1)
                val a = smooth(1f, 1f - blur * 1.6f, sqrt(x * x + y * y))
                ((a * 255f).toInt() shl 24) or 0xFFFFFF
            }
        }

        /** As `beadFragment` in `CloudShader.swift`. */
        private fun bake(ink: Int?, dark: Boolean): IntArray {
            val lx = -0.44f / LAMP
            val ly = -0.58f / LAMP
            val lz = 0.70f / LAMP
            val hz = lz + 1f
            val half = sqrt(lx * lx + ly * ly + hz * hz)
            val dye = if (ink == null) null else FloatArray(3) { (ink shr (16 - 8 * it) and 0xFF) / 255f }
            val out = IntArray(PHASES * CELL * CELL)
            for (phase in 0 until PHASES) for (py in 0 until CELL) for (px in 0 until CELL) {
                val x = (px + 0.5f - CELL / 2f) / BALL
                val y = (py + 0.5f - CELL / 2f) / BALL
                val d = sqrt(x * x + y * y)
                val cover = smooth(1f + 0.55f / BALL, 1f - 0.55f / BALL, d)
                if (cover <= 0f) continue
                val z = sqrt(max(1f - min(d * d, 1f), 0f))
                val turn = phase.toFloat() / PHASES + 0.35f * x + 0.25f * y
                val lit = smooth(0f, 0.75f, sat(x * lx + y * ly + z * lz))
                val gleam = 0.85f * sat((x * lx + y * ly + z * hz) / half).pow(38f)
                val through = 0.10f * smooth(0.75f, 1f, d) * sat(-(x * lx + y * ly))
                val rim = 0.10f * smooth(0.6f, 1f, d)
                val hue = FloatArray(3) { 0.5f + 0.5f * cos(2f * PI.toFloat() * (turn + SHIFTS[it])) }
                val mean = hue.sum() / 3f
                var argb = (cover * 255f).toInt() shl 24
                for (c in 0..2) {
                    val h = hue[c] - mean
                    val body = if (dye == null) (if (dark) NIGHT[c] else PEARL[c]) + 0.13f * h else dye[c] + 0.10f * h
                    val low = if (dye == null) SHADE[c] else body * 0.55f
                    val color = low * body + (body - low * body) * lit + rim * h + through * body + gleam
                    argb = argb or ((sat(color) * 255f).toInt() shl (16 - 8 * c))
                }
                out[py * PHASES * CELL + phase * CELL + px] = argb
            }
            return out
        }

        private const val LAMP = 1.0099505f
        private val SHIFTS = floatArrayOf(0f, 0.36f, 0.58f)
        private val PEARL = floatArrayOf(0.955f, 0.945f, 0.935f)
        private val NIGHT = floatArrayOf(0.70f, 0.69f, 0.72f)
        private val SHADE = floatArrayOf(0.60f, 0.55f, 0.54f)
    }
}

/** Many small pictures from one [CloudSprites], drawn in one go. */
internal class CloudBatch {
    private var room = 0
    private var corners = FloatArray(0)
    private var cells = FloatArray(0)
    private var colors = IntArray(0)
    private var order = ShortArray(0)
    private var count = 0

    /** Starts anew with room for [grains]. */
    fun begin(grains: Int) {
        count = 0
        val wanted = min(grains, LIMIT)
        if (wanted <= room) return
        room = wanted
        corners = FloatArray(room * 8)
        cells = FloatArray(room * 8)
        colors = IntArray(room * 4)
        order = ShortArray(room * 6) { (it / 6 * 4 + QUAD[it % 6]).toShort() }
    }

    /** A ball of [radius] pixels at ([x], [y]), [alpha] of it there. */
    fun ball(x: Float, y: Float, radius: Float, row: Int, phase: Float, alpha: Float) {
        val cell = ((phase - kotlin.math.floor(phase)) * CloudSprites.PHASES).toInt().coerceIn(0, CloudSprites.PHASES - 1)
        put(x, y, radius, row, cell, ((sat(alpha) * 255f).toInt() shl 24) or 0xFFFFFF)
    }

    fun put(x: Float, y: Float, radius: Float, row: Int, cell: Int, color: Int) {
        if (count >= room || color ushr 24 == 0) return
        val half = radius * CloudSprites.RIM
        val at = count * 8
        corners[at] = x - half
        corners[at + 1] = y - half
        corners[at + 2] = x + half
        corners[at + 3] = y - half
        corners[at + 4] = x + half
        corners[at + 5] = y + half
        corners[at + 6] = x - half
        corners[at + 7] = y + half
        val u = (cell * CloudSprites.CELL).toFloat()
        val v = (row * CloudSprites.CELL).toFloat()
        cells[at] = u
        cells[at + 1] = v
        cells[at + 2] = u + CloudSprites.CELL
        cells[at + 3] = v
        cells[at + 4] = u + CloudSprites.CELL
        cells[at + 5] = v + CloudSprites.CELL
        cells[at + 6] = u
        cells[at + 7] = v + CloudSprites.CELL
        colors.fill(color, count * 4, count * 4 + 4)
        count++
    }

    fun draw(canvas: Canvas, sprites: CloudSprites) {
        if (count == 0) return
        canvas.drawVertices(
            Canvas.VertexMode.TRIANGLES, count * 8, corners, 0, cells, 0, colors, 0, order, 0, count * 6, sprites.paint,
        )
    }

    companion object {
        /** Corners are counted in 16 bits. */
        private const val LIMIT = 16_000
        private val QUAD = intArrayOf(0, 1, 2, 0, 2, 3)
    }
}

/** Whether this phone draws clouds: its graphics chip draws them in one go from Android 10 on. */
@get:ChecksSdkIntAtLeast(api = Build.VERSION_CODES.Q)
val cloudsAreDrawn: Boolean get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q
