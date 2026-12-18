package com.thermal.analysis

import com.thermal.core.PaletteId

data class PaletteDef(val id: PaletteId, val name: String, val colorAt: (Double) -> IntArray)

/**
 * 防疫宝 assets 的 .rgba 调色板 LUT：每个文件 1992 字节 = 498 个 RGBA 条目。
 * t∈[0,1] 采样 (最冷..最热)。
 */
object PaletteLuts {
    private val luts = HashMap<PaletteId, ByteArray>()

    fun register(id: PaletteId, rgba: ByteArray) { luts[id] = rgba }
    fun has(id: PaletteId): Boolean = luts.containsKey(id)

    /** 获取该调色板的原始控制点字节（RGBA，498 条）；未注册返回 null。 */
    fun get(id: PaletteId): ByteArray? = luts[id]

    fun sample(id: PaletteId, t: Double): IntArray? {
        val d = luts[id] ?: return null
        val n = d.size / 4
        if (n <= 0) return null
        val idx = (t.coerceIn(0.0, 1.0) * (n - 1)).toInt()
        val o = idx * 4
        return intArrayOf(d[o].toInt() and 0xFF, d[o + 1].toInt() and 0xFF, d[o + 2].toInt() and 0xFF)
    }
}

fun paletteColor(id: PaletteId, t: Double): IntArray {
    PaletteLuts.sample(id, t)?.let { return it }
    return fallbackColor(id)
}

private fun fallbackColor(id: PaletteId): IntArray = when (id) {
    PaletteId.NONE -> intArrayOf(0, 0, 0)
    PaletteId.IR -> intArrayOf(0, 0, 0)
    PaletteId.IR_IRONBOW -> intArrayOf(255, 150, 0)
    PaletteId.IR_RAINBOW -> intArrayOf(0, 128, 255)
    PaletteId.IR_WHITE_HOT -> intArrayOf(255, 255, 255)
    PaletteId.IR_BLACK_HOT -> intArrayOf(0, 0, 0)
    PaletteId.IR_LAVA -> intArrayOf(255, 69, 0)
    PaletteId.IR_ARCTIC -> intArrayOf(0, 128, 255)
    PaletteId.IR_MEDICAL -> intArrayOf(0, 255, 0)
    PaletteId.IR_HIGH_CONTRAST -> intArrayOf(255, 255, 255)
}

val PALETTES: List<PaletteDef> = listOf(
    PaletteDef(PaletteId.NONE, "None", { t -> paletteColor(PaletteId.NONE, t) }),
    PaletteDef(PaletteId.IR_IRONBOW, "Ironbow", { t -> paletteColor(PaletteId.IR_IRONBOW, t) }),
    PaletteDef(PaletteId.IR_RAINBOW, "Rainbow", { t -> paletteColor(PaletteId.IR_RAINBOW, t) }),
    PaletteDef(PaletteId.IR_WHITE_HOT, "White-Hot", { t -> paletteColor(PaletteId.IR_WHITE_HOT, t) }),
    PaletteDef(PaletteId.IR_BLACK_HOT, "Black-Hot", { t -> paletteColor(PaletteId.IR_BLACK_HOT, t) }),
    PaletteDef(PaletteId.IR_LAVA, "Lava", { t -> paletteColor(PaletteId.IR_LAVA, t) }),
    PaletteDef(PaletteId.IR_ARCTIC, "Arctic", { t -> paletteColor(PaletteId.IR_ARCTIC, t) }),
    PaletteDef(PaletteId.IR_MEDICAL, "Medical", { t -> paletteColor(PaletteId.IR_MEDICAL, t) }),
    PaletteDef(PaletteId.IR_HIGH_CONTRAST, "High-Contrast", { t -> paletteColor(PaletteId.IR_HIGH_CONTRAST, t) })
)

fun paletteById(id: PaletteId): PaletteDef? = PALETTES.firstOrNull { it.id == id }
