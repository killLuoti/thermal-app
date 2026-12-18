package com.thermal.analysis

data class TrendSample(val tMs: Long, val maxT: Double, val minT: Double, val avgT: Double)

/** 温度趋势环形缓冲（默认保留最近 240 个采样 ≈ 8 s @30Hz 或更久）。 */
class TrendBuffer(val capacity: Int = 240) {
    private val buf = ArrayDeque<TrendSample>()

    fun add(sample: TrendSample) {
        if (capacity <= 0) return
        if (buf.size >= capacity) buf.removeFirst()
        buf.addLast(sample)
    }

    fun snapshot(): List<TrendSample> = buf.toList()

    fun size(): Int = buf.size

    fun clear() = buf.clear()
}
