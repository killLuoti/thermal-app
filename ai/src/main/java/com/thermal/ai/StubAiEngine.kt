package com.thermal.ai

import com.thermal.core.ThermalFrame
import com.thermal.analysis.computeTemperature
import com.thermal.analysis.RadiationParams

class StubAiEngine : AiEngine {
    override fun detect(frame: ThermalFrame, model: AiModel?): List<AiDetection> {
        val result = mutableListOf<AiDetection>()
        // Synthetic detections based on hot spots in the frame
        val spots = listOf(60 to 60, 180 to 150, 120 to 30)
        for ((cx, cy) in spots) {
            val params = RadiationParams()
            val t = computeTemperature(frame.y[cy * frame.width + cx].toInt() / 255.0, params)
            result.add(
                AiDetection(
                    label = "HOT_SPOT",
                    confidence = 0.9,
                    left = cx,
                    top = cy,
                    width = 10,
                    height = 10,
                    associatedTemperature = t
                )
            )
        }
        return result
    }
}
