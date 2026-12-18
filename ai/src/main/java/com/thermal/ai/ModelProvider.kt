package com.thermal.ai

/**
 * 模型来源抽象：把「模型从哪里来」与「推理怎么跑」解耦。
 * 后续接入真实模型（如 YOLOv8n/YOLO11n .tflite）时，只需新增一个 ModelProvider 实现。
 */
data class ModelSpec(
    val model: AiModel,
    /** 模型在 app assets 中的路径（如 models/xxx.tflite） */
    val assetPath: String,
    /** 是否占位模型（占位模型仅用于打通管线，不代表真实检测精度） */
    val isPlaceholder: Boolean = false
)

interface ModelProvider {
    /** 返回待加载模型描述；返回 null 表示当前无可用模型。 */
    fun provide(): ModelSpec?
}

/**
 * 占位模型：assets/models/placeholder.tflite（小型合法 .tflite，仅用于验证
 * TFLite Interpreter + GPU Delegate 降级路径与推理线程解耦）。
 */
class PlaceholderModelProvider(
    private val assetPath: String = "models/placeholder.tflite"
) : ModelProvider {
    override fun provide(): ModelSpec = ModelSpec(
        model = AiModel(name = "placeholder_v0", inputSize = 64, classes = listOf("HOT_SPOT")),
        assetPath = assetPath,
        isPlaceholder = true
    )
}

/**
 * 真实 YOLO 模型 provider：assets 中存在模型文件才返回 spec（否则返回 null，由
 * [FallbackModelProvider] 回落到占位模型）。labels 建议从 models/labels.txt 读取。
 */
class YoloModelProvider(
    private val labels: List<String>,
    private val assetPath: String = "models/yolo.tflite",
    private val inputSize: Int = 640,
    private val name: String = "yolo",
    private val exists: (String) -> Boolean = { true }
) : ModelProvider {
    override fun provide(): ModelSpec? {
        if (!exists(assetPath)) return null
        return ModelSpec(
            model = AiModel(name = name, inputSize = inputSize, classes = labels),
            assetPath = assetPath,
            isPlaceholder = false
        )
    }
}

/** 依次尝试 primary，失败/缺模型则用 fallback（如 YOLO → 占位模型）。 */
class FallbackModelProvider(private val primary: ModelProvider, private val fallback: ModelProvider) : ModelProvider {
    override fun provide(): ModelSpec? = primary.provide() ?: fallback.provide()
}
