package com.github.kr328.clash.design.view

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.Shader
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.sin
import kotlin.math.sqrt

/** Project the two circular assets onto opposite hemispheres. Only allocated on a real change. */
internal class DashboardGlobe {
    private val outgoing = FloatArray(COUNT * 2)
    private val incoming = FloatArray(COUNT * 2)
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val mask = Path()
    private val light = RadialGradient(-0.36f, -0.44f, 1.5f,
        intArrayOf(0x99ffffff.toInt(), 0x1affffff, 0x08000000, 0x99000000.toInt()),
        floatArrayOf(0f, 0.2f, 0.45f, 1f), Shader.TileMode.CLAMP)

    // Atlas assets have a transparent border. Project into longitude/latitude once
    // per pair on a small bitmap canvas, which supports textured vertices even on
    // Android versions without hardware drawVertices. The two seams now meet on
    // the same grid line and never sample pixels outside the circular artwork.
    private class Tile {
        val bitmap = Bitmap.createBitmap(SIDE, SIDE, Bitmap.Config.ARGB_8888)
        private val canvas = Canvas(bitmap)
        private val ink = Paint(Paint.FILTER_BITMAP_FLAG)
        private var source: Bitmap? = null

        fun project(asset: Bitmap) {
            if (source === asset) return
            ink.shader = BitmapShader(asset, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
            canvas.drawVertices(Canvas.VertexMode.TRIANGLES, rect.size, rect, 0,
                uv, 0, null, 0, triangles, 0, triangles.size, ink)
            ink.shader = null
            source = asset
        }
    }

    private val first = Tile()
    private val second = Tile()

    fun draw(canvas: Canvas, before: Bitmap, after: Bitmap, radius: Float, milliseconds: Long) {
        val t = milliseconds / 1000.0
        val turn = 1.0 - spring(maxOf(0.0, t - 0.08), 9.0, 0.853)
        val lift = if (t < FALL) 1.0 - spring(t, 16.25, 0.9)
            else spring(t - FALL, 16.25, 0.79, HEIGHT, VELOCITY)
        val size = radius * (1f + 0.12f * lift.toFloat())
        val angle = turn.coerceAtMost(1.0) * PI
        val c = cos(angle).toFloat()
        val s = sin(angle).toFloat()
        // In the tilted frame each row spans one latitude. Hidden vertices collapse
        // onto its horizon, so the reverse of a flag never shows through the next one.
        for (i in 0 until COUNT) {
            val y = north[i]
            val span = horizon[i]
            val x = east[i] * c - depth[i] * s
            val z = east[i] * s + depth[i] * c
            val k = 2 * i
            val a = if (z >= 0f) x * size else -span * size
            val b = if (z <= 0f) -x * size else span * size
            outgoing[k] = a
            incoming[k] = b
            outgoing[k + 1] = y * size
            incoming[k + 1] = y * size
        }
        val save = canvas.save()
        mask.rewind()
        mask.addCircle(0f, 0f, size, Path.Direction.CW)
        canvas.clipPath(mask)
        val content = canvas.save()
        if (turn == 0.0 || turn >= 1.0) {
            val front = if (turn == 0.0) before else after
            canvas.scale(size * 2f / front.width, size * 2f / front.height)
            canvas.drawBitmap(front, -front.width / 2f, -front.height / 2f, paint)
        } else {
            first.project(before)
            second.project(after)
            canvas.rotate(-16f)
            canvas.drawBitmapMesh(first.bitmap, GRID, GRID, outgoing, 0, null, 0, paint)
            canvas.drawBitmapMesh(second.bitmap, GRID, GRID, incoming, 0, null, 0, paint)
        }
        canvas.restoreToCount(content)
        canvas.scale(size, size)
        paint.shader = light
        paint.alpha = (lift * 255).toInt().coerceIn(0, 255)
        canvas.drawCircle(0f, 0f, 1f, paint)
        paint.shader = null
        paint.alpha = 255
        canvas.restoreToCount(save)
    }

    companion object {
        const val DURATION = 1008L
        private const val GRID = 32
        private const val SIDE = 144 // CountryFlag assets
        private val triangles = ShortArray(GRID * GRID * 6)
        private val rect = FloatArray((GRID + 1) * (GRID + 1) * 2)
        private val uv = FloatArray(rect.size)
        private const val COUNT = (GRID + 1) * (GRID + 1)
        private val east = FloatArray(COUNT)
        private val north = FloatArray(COUNT)
        private val horizon = FloatArray(COUNT)
        private val depth = FloatArray(COUNT)
        private val FALL = (80..DURATION.toInt()).first {
            spring(it / 1000.0 - 0.08, 9.0, 0.853) <= 0.22
        } / 1000.0
        private val HEIGHT = 1.0 - spring(FALL, 16.25, 0.9)
        private val VELOCITY = (spring(FALL - 0.0001, 16.25, 0.9) - spring(FALL, 16.25, 0.9)) * 10000

        init {
            val c = cos(16 * PI / 180).toFloat()
            val s = sin(16 * PI / 180).toFloat()
            for (i in 0 until COUNT) {
                val col = i % (GRID + 1)
                val row = i / (GRID + 1)
                val latitude = (row.toDouble() / GRID - 0.5) * PI
                val longitude = (col.toDouble() / GRID - 0.5) * PI
                horizon[i] = cos(latitude).toFloat()
                north[i] = sin(latitude).toFloat()
                east[i] = sin(longitude).toFloat() * horizon[i]
                depth[i] = cos(longitude).toFloat() * horizon[i]
                rect[2 * i] = col * SIDE.toFloat() / GRID
                rect[2 * i + 1] = row * SIDE.toFloat() / GRID
                val x = east[i] * c + north[i] * s
                val y = north[i] * c - east[i] * s
                uv[2 * i] = SIDE * (0.5f + 0.486f * x)
                uv[2 * i + 1] = SIDE * (0.5f + 0.486f * y)
                if (row == GRID || col == GRID) continue
                val idx = (row * GRID + col) * 6
                triangles[idx] = i.toShort()
                triangles[idx + 1] = (i + 1).toShort()
                triangles[idx + 2] = (i + GRID + 1).toShort()
                triangles[idx + 3] = (i + 1).toShort()
                triangles[idx + 4] = (i + GRID + 2).toShort()
                triangles[idx + 5] = (i + GRID + 1).toShort()
            }
        }

        private fun spring(t: Double, speed: Double, damping: Double, x: Double = 1.0, v: Double = 0.0): Double {
            val w = speed * sqrt(1.0 - damping * damping)
            val decay = speed * damping
            return exp(-decay * t) * (x * cos(w * t) + (v + decay * x) / w * sin(w * t))
        }
    }
}
