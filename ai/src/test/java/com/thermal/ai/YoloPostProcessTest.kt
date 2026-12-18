package com.thermal.ai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class YoloPostProcessTest {

    @Test
    fun letterboxFor120x160To640() {
        val lb = letterboxTransform(120, 160, 640)
        assertEquals(4f, lb.scale, 1e-6f)
        assertEquals(80f, lb.padX, 1e-6f)
        assertEquals(0f, lb.padY, 1e-6f)
    }

    @Test
    fun letterboxInverseRoundTrip() {
        val lb = letterboxTransform(120, 160, 640)
        // 原图框 (10,30,20,20) → 输入空间 (80+10*4, 30*4, 80, 80) = (120,120,80,80)
        val back = lb.toSource(BoxF(120f, 120f, 80f, 80f))
        assertEquals(10f, back.left, 1e-4f)
        assertEquals(30f, back.top, 1e-4f)
        assertEquals(20f, back.width, 1e-4f)
        assertEquals(20f, back.height, 1e-4f)
    }

    @Test
    fun iouBasics() {
        val a = BoxF(0f, 0f, 4f, 4f)
        assertEquals(1f, iou(a, a), 1e-6f)
        assertEquals(0f, iou(a, BoxF(10f, 10f, 4f, 4f)), 1e-6f)
        // 半重叠：a=(0,0,4,4), b=(2,0,4,4) → inter=2*4=8, union=16+16-8=24 → 1/3
        assertEquals(1f / 3f, iou(a, BoxF(2f, 0f, 4f, 4f)), 1e-5f)
    }

    @Test
    fun nmsSuppressesSameClassOverlapOnly() {
        val a = RawDetection(0, 0.9f, BoxF(0f, 0f, 10f, 10f))
        val b = RawDetection(0, 0.8f, BoxF(2f, 0f, 10f, 10f)) // 同类高重叠 → 抑制
        val c = RawDetection(1, 0.7f, BoxF(2f, 0f, 10f, 10f)) // 不同类 → 保留
        val d = RawDetection(0, 0.6f, BoxF(50f, 50f, 10f, 10f)) // 同类不重叠 → 保留
        val kept = nms(listOf(b, a, c, d), 0.45f)
        assertEquals(3, kept.size)
        assertEquals(0.9f, kept[0].score, 1e-6f)
        assertTrue(kept.any { it.classId == 1 && it.score == 0.7f })
        assertTrue(kept.any { it.classId == 0 && it.score == 0.6f })
    }

    @Test
    fun nmsHonorsMaxDetections() {
        val many = (0 until 10).map { RawDetection(0, 1f - it * 0.01f, BoxF(it * 100f, 0f, 10f, 10f)) }
        val kept = nms(many, 0.45f, maxDetections = 3)
        assertEquals(3, kept.size)
    }

    private fun yoloChannelFirst(anchor: Int, n: Int, cx: Float, cy: Float, w: Float, h: Float, scores: FloatArray): FloatArray {
        val c = 4 + scores.size
        val out = FloatArray(c * n)
        out[0 * n + anchor] = cx
        out[1 * n + anchor] = cy
        out[2 * n + anchor] = w
        out[3 * n + anchor] = h
        for (k in scores.indices) out[(4 + k) * n + anchor] = scores[k]
        return out
    }

    @Test
    fun decodeChannelFirstYoloOutput() {
        val n = 3
        val scores = floatArrayOf(0.9f, 0.1f) // 2 类
        val out = yoloChannelFirst(0, n, 160f, 160f, 80f, 80f, scores)
        val lb = letterboxTransform(120, 160, 640)
        var tempCenter: Pair<Int, Int>? = null
        val dets = decodeYoloOutput(
            output = out, numClasses = 2, numAnchors = n, channelFirst = true,
            confThreshold = 0.5f, labels = listOf("PERSON", "HOT_SPOT"), lb = lb,
            temperatureAt = { x, y -> tempCenter = x to y; 42.5 }
        )
        assertEquals(1, dets.size)
        val d = dets[0]
        assertEquals("PERSON", d.label)
        assertEquals(0.9, d.confidence, 1e-5)
        assertEquals(10, d.left)
        assertEquals(30, d.top)
        assertEquals(20, d.width)
        assertEquals(20, d.height)
        assertEquals(42.5, d.associatedTemperature!!, 1e-9)
        assertEquals(20 to 40, tempCenter)
    }

    @Test
    fun decodeChannelLastAndConfidenceFilter() {
        val n = 2
        val c = 4 + 2
        val out = FloatArray(n * c)
        // anchor 0: below threshold
        out[0] = 100f; out[1] = 100f; out[2] = 10f; out[3] = 10f
        out[4] = 0.2f; out[5] = 0.1f
        // anchor 1: class 1 above threshold
        val off = c
        out[off + 0] = 160f; out[off + 1] = 160f; out[off + 2] = 80f; out[off + 3] = 80f
        out[off + 4] = 0.05f; out[off + 5] = 0.75f
        val lb = letterboxTransform(120, 160, 640)
        val dets = decodeYoloOutput(out, 2, n, channelFirst = false, confThreshold = 0.5f,
            labels = listOf("PERSON", "HOT_SPOT"), lb = lb)
        assertEquals(1, dets.size)
        assertEquals("HOT_SPOT", dets[0].label)
        assertEquals(0.75, dets[0].confidence, 1e-5)
    }

    @Test
    fun layoutFromShape() {
        val l1 = yoloLayoutFromShape(intArrayOf(1, 84, 8400))!!
        assertEquals(80, l1.numClasses)
        assertEquals(8400, l1.numAnchors)
        assertTrue(l1.channelFirst)
        val l2 = yoloLayoutFromShape(intArrayOf(1, 8400, 84))!!
        assertEquals(80, l2.numClasses)
        assertFalse(l2.channelFirst)
        assertEquals(null, yoloLayoutFromShape(intArrayOf(1, 10)))
    }

    @Test
    fun letterboxInputSquareNoPad() {
        // 2x2 → 4x4：scale=2, pad=0；每个源像素扩成 2x2 块
        val y = byteArrayOf(0, 51, 102, 153.toByte())
        val out = FloatArray(4 * 4 * 3)
        fillLetterboxInput(y, 2, 2, 4, 3, out)
        // out 布局 NHWC；像素(0,0) 对应源(0,0) → 0；像素(3,3) → 源(1,1) → 153/255=0.6
        assertEquals(0f, out[0], 1e-6f)
        assertEquals(0f, out[1], 1e-6f)
        assertEquals(0f, out[2], 1e-6f)
        val last = 4 * 4 * 3 - 3
        assertEquals(153f / 255f, out[last], 1e-6f)
        assertEquals(51f / 255f, out[(0 * 4 + 2) * 3 + 0], 1e-6f) // 像素(2,0)→源(1,0)
    }

    @Test
    fun letterboxInputPadRegionIsZero() {
        // 120x160 → 640：padX=80；最左像素落在 pad 区 → 0
        val y = ByteArray(120 * 160) { 200.toByte() }
        val out = FloatArray(640 * 640 * 3)
        fillLetterboxInput(y, 120, 160, 640, 3, out)
        assertEquals(0f, out[0], 1e-6f)
        // 中间区域非零
        assertEquals(200f / 255f, out[(320 * 640 + 320) * 3], 1e-6f)
    }
}
