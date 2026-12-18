package com.thermal.render

import android.graphics.Bitmap
import android.graphics.Color
import com.thermal.analysis.PaletteDef
import com.thermal.core.DisplayMode
import com.thermal.core.ThermalFrame
import kotlin.math.sqrt

/**
 * 将 ThermalFrame 的 Y 平面（亮度/温度强度）经调色板 LUT 渲染为 ARGB Bitmap。
 * 每帧自动拉伸（min..max）以适配显示动态范围。
 * 按 DisplayMode 分派渲染：
 *  - THERMAL:       调色板 LUT（按 t 插值）
 *  - FUSION:        LUT 与灰度图混合
 *  - PICTURE_IN_PICTURE: 灰度 ramp（t -> 0..255）
 *  - EDGE_ENHANCE: Sobel 边缘图（0..255 灰度）
 */
fun renderFrame(frame: ThermalFrame, palette: PaletteDef, mode: DisplayMode): Bitmap {
    val w = frame.width
    val h = frame.height
    val n = w * h
    val y = frame.y
    var mn = 255
    var mx = 0
    for (i in 0 until n) {
        val v = y[i].toInt() and 0xFF
        if (v < mn) mn = v
        if (v > mx) mx = v
    }
    val range = (mx - mn).coerceAtLeast(1)
    val pixels = IntArray(n)
    when (mode) {
        DisplayMode.THERMAL -> {
            for (i in 0 until n) {
                val t = (((y[i].toInt() and 0xFF) - mn).toDouble() / range).coerceIn(0.0, 1.0)
                val c = palette.colorAt(t)
                pixels[i] = Color.argb(255, c[0].coerceIn(0, 255), c[1].coerceIn(0, 255), c[2].coerceIn(0, 255))
            }
        }
        DisplayMode.FUSION -> {
            for (i in 0 until n) {
                val t = (((y[i].toInt() and 0xFF) - mn).toDouble() / range).coerceIn(0.0, 1.0)
                val c = palette.colorAt(t)
                val gray = (t * 255).toInt()
                pixels[i] = Color.argb(255, mix(c[0], gray), mix(c[1], gray), mix(c[2], gray))
            }
        }
        DisplayMode.PICTURE_IN_PICTURE -> {
            for (i in 0 until n) {
                val t = (((y[i].toInt() and 0xFF) - mn).toDouble() / range).coerceIn(0.0, 1.0)
                val g = (t * 255).toInt()
                pixels[i] = Color.argb(255, g, g, g)
            }
        }
        DisplayMode.EDGE_ENHANCE -> {
            val edge = sobelEdge(y, w, h)
            for (i in 0 until n) {
                val e = edge[i]
                pixels[i] = Color.argb(255, e, e, e)
            }
        }
    }
    return Bitmap.createBitmap(pixels, w, h, Bitmap.Config.ARGB_8888)
}

private fun mix(a: Int, b: Int): Int = (a + b) / 2

private fun sobelEdge(y: ByteArray, w: Int, h: Int): IntArray {
    val n = w * h
    val mag = DoubleArray(n)
    var maxMag = 0.0
    fun p(x: Int, yy: Int): Int {
        val xx = x.coerceIn(0, w - 1)
        val yv = yy.coerceIn(0, h - 1)
        return y[yv * w + xx].toInt() and 0xFF
    }
    for (yy in 0 until h) {
        for (xx in 0 until w) {
            val gxp = (p(xx + 1, yy) - p(xx - 1, yy)) - (p(xx, yy + 1) - p(xx, yy - 1))
            val gyp = (p(xx, yy - 1) - p(xx, yy + 1)) + (p(xx + 1, yy) - p(xx - 1, yy))
            val m = sqrt((gxp * gxp + gyp * gyp).toDouble())
            mag[yy * w + xx] = m
            if (m > maxMag) maxMag = m
        }
    }
    val out = IntArray(n)
    for (i in 0 until n) {
        val e = if (maxMag > 0.0) ((mag[i] / maxMag) * 255.0).toInt() else 0
        out[i] = e
    }
    return out
}
