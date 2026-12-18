package com.thermal.ai

import com.thermal.core.ThermalFrame

data class AiDetection(
    val label: String,
    val confidence: Double,
    val left: Int,
    val top: Int,
    val width: Int,
    val height: Int,
    val associatedTemperature: Double?
)

interface AiEngine {
    fun detect(frame: ThermalFrame, model: AiModel?): List<AiDetection>
}

data class AiModel(
    val name: String,
    val inputSize: Int,
    val classes: List<String>
)
