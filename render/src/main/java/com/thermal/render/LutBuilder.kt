package com.thermal.render

import com.thermal.analysis.PaletteLuts
import com.thermal.core.PaletteId
import kotlin.math.roundToInt

/**
 * 根据 .rgba 控制点（498 条 RGBA，t=i/(n-1) 即 t=0 对应索引 0）运行时线性插值，
 * 生成每个调色板的 256x3 RGB LUT（768 ints）。
 *
 * 与 PaletteLuts.sample 的方向保持一致：t=0 -> ctrl[0]，t=1 -> ctrl[n-1]。
 * 端点钳位：pos 被钳在 [0, n-2]，f 被钳在 [0,1]。
 */
object LutBuilder {
    fun buildLut(id: PaletteId): IntArray {
        val ctrl = PaletteLuts.get(id) ?: return IntArray(768) { 0 }
        val n = ctrl.size / 4
        val out = IntArray(768)
        for (k in 0 until 256) {
            val t = k / 255.0
            val pos = t * (n - 1)
            val i = pos.toInt().coerceIn(0, n - 2)
            val f = (pos - i).coerceIn(0.0, 1.0)
            for (c in 0 until 3) {
                val v0 = ctrl[i * 4 + c].toInt() and 0xFF
                val v1 = ctrl[(i + 1) * 4 + c].toInt() and 0xFF
                val v = (v0 + (v1 - v0) * f).roundToInt()
                out[k * 3 + c] = v
            }
        }
        return out
    }
}
