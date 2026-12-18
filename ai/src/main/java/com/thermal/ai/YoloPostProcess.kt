package com.thermal.ai

import kotlin.math.max
import kotlin.math.min

/** 检测框（坐标：左上角 + 宽高，单位 px）。 */
data class BoxF(val left: Float, val top: Float, val width: Float, val height: Float)

/**
 * letterbox 变换：原图 (srcW x srcH) 等比缩放并居中填充到 inputSize x inputSize，
 * 提供把模型输出框映射回原图坐标的逆变换。
 */
data class LetterboxTransform(
    val srcW: Int,
    val srcH: Int,
    val inputSize: Int,
    val scale: Float,
    val padX: Float,
    val padY: Float
) {
    fun toSource(b: BoxF): BoxF {
        val l = ((b.left - padX) / scale).coerceIn(0f, srcW.toFloat())
        val t = ((b.top - padY) / scale).coerceIn(0f, srcH.toFloat())
        val r = ((b.left + b.width - padX) / scale).coerceIn(0f, srcW.toFloat())
        val btm = ((b.top + b.height - padY) / scale).coerceIn(0f, srcH.toFloat())
        return BoxF(l, t, max(0f, r - l), max(0f, btm - t))
    }
}

/** 计算原图到 inputSize×inputSize letterbox 的缩放与偏移。 */
fun letterboxTransform(srcW: Int, srcH: Int, inputSize: Int): LetterboxTransform {
    require(srcW > 0 && srcH > 0 && inputSize > 0) { "letterboxTransform: invalid sizes" }
    val scale = min(inputSize.toFloat() / srcW, inputSize.toFloat() / srcH)
    val padX = (inputSize - srcW * scale) / 2f
    val padY = (inputSize - srcH * scale) / 2f
    return LetterboxTransform(srcW, srcH, inputSize, scale, padX, padY)
}

/** 交并比 IoU。 */
fun iou(a: BoxF, b: BoxF): Float {
    val ax2 = a.left + a.width
    val ay2 = a.top + a.height
    val bx2 = b.left + b.width
    val by2 = b.top + b.height
    val iw = max(0f, min(ax2, bx2) - max(a.left, b.left))
    val ih = max(0f, min(ay2, by2) - max(a.top, b.top))
    val inter = iw * ih
    val union = a.width * a.height + b.width * b.height - inter
    return if (union <= 0f) 0f else inter / union
}

/** 模型输出解码后的原始检测（坐标为模型输入空间）。 */
data class RawDetection(val classId: Int, val score: Float, val box: BoxF)

/** 类别感知 NMS：按分数降序，抑制同类且 IoU > iouThreshold 的候选框。 */
fun nms(dets: List<RawDetection>, iouThreshold: Float = 0.45f, maxDetections: Int = 20): List<RawDetection> {
    val sorted = dets.sortedByDescending { it.score }
    val kept = ArrayList<RawDetection>()
    for (d in sorted) {
        if (kept.size >= maxDetections) break
        var suppressed = false
        for (k in kept) {
            if (k.classId == d.classId && iou(k.box, d.box) > iouThreshold) {
                suppressed = true
                break
            }
        }
        if (!suppressed) kept.add(d)
    }
    return kept
}

/**
 * 解码 YOLOv8 / YOLO11 输出为 [AiDetection]（输入坐标经 letterbox 逆变换回原图，框中心温度由
 * [temperatureAt] 从辐射数据计算）。
 *
 * @param output 扁平化输出浮点数组，形状 [1, 4+C, N]（channelFirst=true，ultralytics 默认导出）
 *               或 [1, N, 4+C]（channelFirst=false）。
 * @param numClasses 类别数 C
 * @param numAnchors 锚点数 N（如 8400 = 80²+40²+20²）
 * @param channelFirst true 表示 [C+4, N] 布局
 */
fun decodeYoloOutput(
    output: FloatArray,
    numClasses: Int,
    numAnchors: Int,
    channelFirst: Boolean,
    confThreshold: Float,
    labels: List<String>,
    lb: LetterboxTransform,
    temperatureAt: ((Int, Int) -> Double?)? = null,
    iouThreshold: Float = 0.45f,
    maxDetections: Int = 20,
    /** 中心/宽高坐标缩放：归一化输出（相对模型输入 0..1）传 inputSize，像素坐标传 1f */
    coordScale: Float = 1f
): List<AiDetection> {
    val channels = 4 + numClasses
    val expected = channels * numAnchors
    if (output.size < expected) throw IllegalArgumentException("output too small: ${output.size} < $expected")
    val raw = ArrayList<RawDetection>()
    for (i in 0 until numAnchors) {
        fun at(c: Int): Float = if (channelFirst) output[c * numAnchors + i] else output[i * channels + c]
        var bestScore = -1f
        var bestCls = -1
        for (c in 0 until numClasses) {
            val s = at(4 + c)
            if (s > bestScore) {
                bestScore = s
                bestCls = c
            }
        }
        if (bestScore < confThreshold || bestCls < 0) continue
        val cx = at(0) * coordScale
        val cy = at(1) * coordScale
        val w = at(2) * coordScale
        val h = at(3) * coordScale
        if (!(w > 0f) || !(h > 0f)) continue
        raw.add(RawDetection(bestCls, bestScore, BoxF(cx - w / 2f, cy - h / 2f, w, h)))
    }
    val kept = nms(raw, iouThreshold, maxDetections)
    return kept.map { d ->
        val sb = lb.toSource(d.box)
        val left = sb.left.toInt()
        val top = sb.top.toInt()
        val width = max(1, sb.width.toInt())
        val height = max(1, sb.height.toInt())
        AiDetection(
            label = labels.getOrElse(d.classId) { "class_${d.classId}" },
            confidence = d.score.toDouble(),
            left = left,
            top = top,
            width = width,
            height = height,
            associatedTemperature = temperatureAt?.invoke(left + width / 2, top + height / 2)
        )
    }
}

/** YOLO 输出布局推断：移除 batch 维后按“大维=anchors、小维=4+C”判断通道优先/末位。 */
data class YoloOutputLayout(val numClasses: Int, val numAnchors: Int, val channelFirst: Boolean)

fun yoloLayoutFromShape(shape: IntArray): YoloOutputLayout? {
    val dims = shape.filter { it != 1 }
    if (dims.size != 2) return null
    val a = dims[0]
    val b = dims[1]
    if (a <= 4 || b <= 4) return null
    // 通道维 = 4+C（小），锚点维 = N（大）
    return if (a < b) YoloOutputLayout(a - 4, b, true) else YoloOutputLayout(b - 4, a, false)
}

/**
 * letterbox + 归一化预处理：把 Y 平面 [srcH x srcW] 填成 NHWC 的 FloatArray（inputSize×inputSize×channels），
 * 填充区为 0；源图区域按 letterbox 逆映射最近邻采样，值 = Y/255。
 */
fun fillLetterboxInput(
    y: ByteArray,
    srcW: Int,
    srcH: Int,
    inputSize: Int,
    channels: Int,
    out: FloatArray,
    padValue: Float = 0f
) {
    require(out.size >= inputSize * inputSize * channels) { "out buffer too small" }
    val lb = letterboxTransform(srcW, srcH, inputSize)
    var idx = 0
    for (py in 0 until inputSize) {
        val syRaw = (py - lb.padY) / lb.scale
        for (px in 0 until inputSize) {
            val sxRaw = (px - lb.padX) / lb.scale
            val v = if (sxRaw < 0f || syRaw < 0f || sxRaw >= srcW || syRaw >= srcH) {
                padValue
            } else {
                val sx = sxRaw.toInt().coerceIn(0, srcW - 1)
                val sy = syRaw.toInt().coerceIn(0, srcH - 1)
                val n = sy * srcW + sx
                if (n < y.size) (y[n].toInt() and 0xFF) / 255f else 0f
            }
            for (c in 0 until channels) {
                out[idx++] = v
            }
        }
    }
}
