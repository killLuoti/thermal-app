# 热成像应用开发报告（Thermal Camera App）

## 目标

按提示词开发 Android 热成像应用 APK：Kotlin + Jetpack Compose、单 Activity 多 ViewModel、分层模块 core/hardware/analysis/render/ai/report/app、ThermalSource 接口、厂商识别（HIKMICRO/InfiRay/FLIR/SEEK）、≥8 套调色板、辐射温度换算、点/区域/线测温、AI 热斑、PDF 报告与 3 套 JSON 模板。

## 当前状态（截至 2026-12-17）

### 构建与部署
- 工具链：Gradle 8.7（`/home/luo/gradle-8.7`）+ Android SDK 34（`/home/luo/android-sdk`），Groovy DSL，compileSdk 34 / minSdk 29，Kotlin 2.0.20，Compose BOM 2024.10.01，aliyun 镜像。
- 命令：`export JAVA_HOME=$(dirname $(dirname $(readlink -f $(which java)))) && export ANDROID_HOME=/home/luo/android-sdk && /home/luo/gradle-8.7/bin/gradle --no-daemon installDebug`；产物 `app/build/outputs/apk/debug/app-debug.apk`。
- 真机：HM-TJ61B-3AF（Android 11 / SDK 30），adb `192.168.18.209:38873`；包名 `com.thermal.app`。
- 安装后系统会弹权限审核页（ReviewPermissionsActivity），需点“确认”(656,1136)；CAMERA 权限已授予。`adb root` 不可用，可用 `su -c`。

### 硬件接入
- 厂商 SDK（22 个 armeabi-v7a .so，JNA 5.14 + `jna.nosys=true`）经 `VendorSdkSource` 直接映射 `HCUSBCameraSDKByJNA`；preSet 写 `/sys/kernel/dmdp_switch/m6_switch=1`，拷贝标定文件，UsbManager 找 2bdf:0140 → fd → setIspAddr/setUsb → alarm/stream init → 25 fps 帧回调（120x160 YUV420，Y 平面 19200 B）。
- 源侧帧率 25.1 fps（1508 帧/60 s，稳态间隔 ~39.8 ms）；USB 设备未枚举时回退 `SoftwareFrameSource`（仅一帧）。

### 渲染
- `GlPreviewView` = **TextureView** + `SurfaceTextureListener`（替换 GLSurfaceView，修复 Surface 越界覆盖按钮行）；`GlPreviewRenderer` 用 EGL14 + 独立渲染线程 "GlPreviewRender"，着色器/LUT 纹理/fps 统计复用。
- GLES 3 LUT 着色器渲染，9 套调色板（`PaletteLuts` LUT 纹理），切换仅更新 LUT 纹理，不重建 EGL 上下文（`onSurfaceCreated #1`），切换耗时 ~9.6 ms。
- 帧率：稳态 **avg 24.5–24.7 fps**（32 s 窗口含首秒 24.0 / 排除首秒 24.68；34 s 窗口 24.41；AI 开启 24.69），`recv==render`，`drop=0`，每秒一行日志。
- 调色板选择：底部触发按钮 + `DropdownMenu`（独立 Window 层），触发/选择/应用日志与证据在 `docs/evidence/b_popup_*`。

### 测温
- `analysis`：`CalibrationProvider`（默认 `FrameMinMaxCalibrationProvider` = 温度映射抽象层，等价 `tempScaleOf`，**非**像素级辐射标定）；`pointTemperature` / `regionStats` / `lineStats`（Bresenham）+ 发射率/反射温度补偿（Stefan-Boltzmann 近似）；°C/°F 换算。
- 读数来自辐射数据（帧级 min/max 温度 + Y 平面），不从伪彩色反推。
- 单元测试：`gradle --no-daemon testDebugUnitTest` → **48 tests，0 failed**（analysis 38：MeasurementTest 16 + RadiationTest 6 + BoundaryTest 9 + RadianceCalibrationTest 7；ai 10：YoloPostProcessTest）。

### AI（分项提示词 4）
- `ai/.../ModelProvider.kt`（`ModelProvider` / `ModelSpec` / `PlaceholderModelProvider`）+ `InferencePipeline.kt`（TFLite 2.16.1：`tensorflow-lite`、`tensorflow-lite-gpu`、`tensorflow-lite-gpu-api`）。
- GPU delegate 优先，失败自动降级 CPU（XNNPACK 2 线程）；独立单线程 `AiInference` executor + drop-oldest，`submit` 非阻塞；占位模型 `assets/models/placeholder.tflite`（7 KB）。
- 实测：GPU `delegate=gpu` 推理 6–14 ms/帧（首次 warmup ~630 ms）；临时移除 gpu-api 验证降级 `delegate=cpu` 推理 1–5 ms；AI 开启时预览 **avg 24.69 fps, drop=0**；检测框叠加已改为高对比：亮绿 (0xFF00FF66) 4px 描边 + 黄色粗体标签 `HOT_SPOT 22.5°C 0.90`（黑阴影），截屏确认 `docs/evidence/ai_overlay_highcontrast.png`、`ai_overlay_label_zoom.png`（绿色框像素 bbox (315,750)-(353,788)，标签像素 bbox (319,724)-(607,746)）；AI 开启时 fps 稳态 avg 24.38（n=21）、drop=0（`ai_overlay_fps.log`）。

### 报告
- `ReportGenerator`（PdfDocument）生成 6 页 A4：第 1 页文字测温表/异常 + 5 页各调色板热像图；3 套 JSON 模板 `REPORT_TEMPLATES`。
- 实测（AI 开启时点 Generate Report）：`report generated in 169ms -> cache/report.pdf (228715 bytes)`，6 页；第 1 页含 `- AI HOT_SPOT @(48,75) conf=0.90`（`docs/evidence/report_verification.txt`）。

## 验证结果
- 构建：`gradle --no-daemon installDebug` BUILD SUCCESSFUL。
- 单元测试：29/29 通过。
- 真机：预览稳态 24.4–24.7 fps、drop=0；调色板切换 ~9.6 ms；AI GPU/CPU 双路径跑通；报告 6 页 169 ms。
- 证据：`docs/testing.md` 各节 + `docs/evidence/`（截图与日志原文）。

## 未完成 / 待办
- 真实 AI 模型（YOLOv8n/YOLO11n .tflite）尚未接入（当前为占位模型，仅验证管线）。
- 测温绝对精度标定待黑体源（默认 `FrameMinMaxCalibrationProvider` 为温度映射层；已提供基于普朗克公式的 `RadianceCalibrationProvider` 作为可选辐射级映射，并以修正后的 `planckRadiance` 数值校验：B(10µm,300K)≈9.901e6、维恩峰 9.66µm@300K）。
- YOLO 真实模型权重未接入：letterbox/IoU/NMS/输出解码 + 输入预处理（`ai/.../YoloPostProcess.kt`，10 单测）已完成；`InferencePipeline` 已支持 YOLO 路径（输入 rank4/NHWC 自动进入 yolo 模式，`YoloModelProvider` + `FallbackModelProvider` 回落占位模型），已用 504 B 合成 tiny .tflite（RESHAPE [1,4,4,3]→[6,8]）在真机端到端冒烟验证 YOLO 路径：`mode=yolo delegate=gpu infer=3.3–4.7 ms`、fps 23.5–23.9/drop=0（`docs/evidence/ai_yolo_e2e_tiny_model.log`、`tiny_yolo_test_model.tflite`）；验证后临时模型已移除并回落 placeholder。又用 908 B 合成检测模型（RESHAPE+ADD，输出 1 个检测）在真机跑通 YOLO 路径全链路：`mode=yolo delegate=gpu infer=3.7–4.7 ms dets=1`，截屏确认亮绿检测框+标签 `HOT 19.8°C 1.27`，报告含 `AI HOT @(21,44) conf=1.27`，fps 23.5–24.3/drop=0（证据 `ai_yolo_det_*`、`report_yolo_tiny_model.txt`）；验证后临时模型已移除并回落 placeholder。已换为**面向热成像数据的开源权重**：HIT-UAV 热成像 YOLOv8n（KissTheHabit/yolov8n-hituav-thermal-finetune，5 类 Person/Car/Bicycle/OtherVehicle/DontCare），经 ultralytics ONNX(imgsz=256) → onnx2tf 转成 `assets/models/yolo.tflite`（12.1 MB，float32，输入 [1,256,256,3] 输出 [1,9,1344]，像素坐标）。真机：GPU delegate 原报 apply 错误（onnx2tf 导出留有动态 shape_signature）→ 已用 ModelT object API 清除 492 个 tensor 的 shapeSignature 重写模型（`tools/staticize_tflite.py`），GPU delegate 生效（280/280 节点 TfLiteGpuDelegateV2）。耗时拆解（256 模型，median）：pre 30.9→2.8 ms（优化后），run ~123 ms，copy 1.6 ms，post 1.3 ms，**total 153.6→130.6 ms，未达 <50 ms 目标**；160 输入试验仅降到 97 ms 且精度下降，已回滚 256。限速 300 ms → 实测 **2.31 Hz**（平均间隔 432 ms），5 分钟 588 次推理无漂移（首/中/末 131.8/129.7/130.2 ms）。**真机检出 3 个 Person（conf 0.40/0.37/0.34）并绘制绿框+标签**（合成热图场景，无真实人体，疑似误检，精度待真实人体热像评估）；预览 24.36 fps / recv==render / drop=0。本地 HIT-UAV 测试图验证 Car 0.75 / Person 0.65 等，灰度输入仍可用。

## 项目总结（AI 功能收尾后）

### 交付范围
- 7 模块 Kotlin/Compose 热成像 App（core/hardware/analysis/render/ai/report/app），33 个 .kt 文件（含 5 个测试文件），APK 59.1 MB（debug，含 TFLite + 厂商 SDK .so + 热成像 YOLO 权重）。
- 硬件：厂商 SDK（防疫宝 JNA）真机出帧 120x160 YUV420 @ ~25 fps；无设备时回退 SoftwareFrameSource。
- 渲染：TextureView + EGL14 自建渲染线程，GLES3 LUT 着色器 9 套调色板（切换 ~9.6 ms，不重建上下文），稳态 24.4–24.7 fps（drop=0，recv==render），冷启动首帧 ~2.6 s。
- 测温：点/ROI/线测温 + 发射率/反射温度补偿 + °C/°F；校准层 `CalibrationProvider`（线性温度映射默认 + 辐射级 `RadianceCalibrationProvider`）；修正普朗克公式（补回光速 c），数值校验 B(10µm,300K)≈9.901e6、维恩峰 9.66 µm@300K。
- AI：`ModelProvider` 抽象 + `InferencePipeline`（TFLite 2.16.1 GPU delegate → CPU 降级、独立推理线程、drop-oldest、限速 300 ms）；真实热成像权重 HIT-UAV YOLOv8n（5 类，256 输入，静态化 shape_signature）；YOLO 解码（letterbox/布局推断/coordScale/NMS）；检测框高对比叠加（绿框+黄色标签含辐射温度）；检测结果进入 PDF 报告。
- 报告：6 页 A4 PDF（文字+5 调色板热像图）+ 3 套 JSON 模板。
- UI：调色板选择弹窗（触发按钮+DropdownMenu，独立 Window 层避开 GL 越界覆盖）、显示模式/单位/阈值/AI 开关、温度/FPS 显示。

### 关键验证数据
- 单元测试：`gradle --no-daemon testDebugUnitTest` → 48 tests / 0 failed（analysis 38：Measurement 16、Radiation 6、Boundary 9、RadianceCalibration 7；ai 10：YoloPostProcess）。
- 帧率：32 s 窗口稳态 24.68 fps（含首秒 24.0）；34 s 窗口 24.41 fps；5 分钟连续推理期间 23.3–24.4 fps，均 recv==render、drop=0。
- AI 推理（HIT-UAV 256，GPU delegate，median）：pre 2.8 ms、run 123.1 ms、copy 1.6 ms、post 1.3 ms、total 130.6 ms；限速 300 ms → 2.31 Hz；5 分钟 588 次无漂移；**未达 <50 ms 目标**。
- 报告：169–172 ms 生成 6 页 PDF（~228 KB），含 AI 检测行。
- 证据：`docs/testing.md`（完整测试/排障/口径记录）+ `docs/evidence/`（43 个截图/日志/模型校验文件）。

### 遇到的问题与修复（摘要）
- GLSurfaceView 独立 Surface 覆盖 Compose 按钮 → 换 TextureView + EGL14（后又改弹窗方案双保险）。
- 调色板按钮不可见 → 排除法定位（红点/隔离/onMeasure bounds）+ 弹窗方案。
- 渲染线程漏 notifyAll 导致 5 fps → 修复；GPU int8 模型极慢 → 自适应降级 CPU；plateau 降频 → 300 ms 限速。
- GPU delegate 拒绝 onnx2tf 模型 → 清空 shape_signature 静态化；/tmp 实验性 `tf_converter` 因 SIGILL 弃用。
- 射线校准标定缺黑体源 → 保留为可选 provider 并如实标注非像素级辐射定标。

### 未完成 / 已知限制
- AI 推理单帧 ~130 ms > <50 ms 目标；int8 量化、更小输入（160 掉精度）、GPU 编译缓存（挂起）均未采用/不可用。
- 真实热成像检测精度未评估（当前场景为合成渐变热图，3 个 Person 疑似误检）；无真实人体热像测试。
- 测温绝对精度未用黑体源/参考温度计标定。
- `setSerializationParams`/`SUSTAINED_SPEED` 在 MT6762 上挂起，warmup 仍 ~2–10 s（不影响首帧）。

## v2 专业分析版（P0/P1 功能落地）

- 新增：全帧最高/最低温自动追踪（含位置标记）、中心十字测温、多点测温（≤8）、多 ROI（矩形/圆形）、线测温；三级报警（预警/报警/持续超限，带迟滞+蜂鸣振动）；温度趋势曲线（240 采样环）；32 箱温度直方图；手动/自动量程与等温线（GL 着色器窗口/高亮，不影响原始测温数据）；热成像录像（.threc 原始帧+时间戳，回放可重算）与历史/回放页面；AI + 温度融合（框内 min/max/avg + 背景温差）与 IoU 目标跟踪（ID/时长/温度变化）；主界面按专业热像仪重构（状态栏 / MAX·MIN·AVG / 工具行 / 阈值行 / 图表 / 底部栏）。
- 单测：63 tests / 0 failed（analysis 48：Measurement 16、Radiation 6、Boundary 9、RadianceCalibration 7、Engine 10；ai 15：YoloPostProcess 10、Tracking 5）。
- 真机验证：fps 22.6–25.5 / drop=0；ROI 标注、AI 融合跟踪标签、录像 100 帧 1878 KB → 回放 1/100→32/100、手动量程+等温正常渲染，无崩溃；证据 `docs/evidence/v2_*.png`。
- 仍未做：图片导入分析、报告历史中心（日期/设备查询、JSON/CSV 导出）、多边形 ROI、AI 温度异常识别（设备类型/参考温度）；AI 单帧仍 ~130 ms（未达 <50 ms）；测温绝对精度仍待黑体标定。

## UI 美化（暗色专业热像仪风格）

- `ThermalApp.kt` 全量重绘：暗色主题（`darkColorScheme`）+ 无 ActionBar 全屏；预览圆角卡片 + Canvas 标签胶囊（LIVE/调色板名/MAX/MIN/ROI/线/AI 融合）；状态胶囊行（USB/fps/AI/报警）；MAX/MIN/AVG 卡片；胶囊测温工具行；阈值/量程/等温步进行；TREND/HIST 深色卡片；底部五键导航（调色板弹窗/AI/录像/报告/历史）；回放控制栏与录像记录页同风格。零新增第三方库。
- 真机实测：调色板 White-Hot 应用 `14.4 ms`；ROI/录像（76 帧 1427 KB）/回放 1/76 正常；fps 23.9–24.7、drop=0、无崩溃。截图证据 `docs/evidence/ui_redesign_*.png`。

## v1.0.0 正式版发布（2026-12-18）

- 版本：`versionCode=1`、`versionName=1.0.0`、release 签名（v2 方案，keystore 本地保管不提交）；`assembleRelease` 成功，产物 `dist/ThermalCamera-v1.0.0.apk`（48,592,732 B，SHA-256 `27389c8e…b973ac`），`apksigner verify` / `zipalign -c 4` 均通过。
- 真机验证：卸载 debug 版后安装 release 成功；`run-as` 确认不可调试；首次 USB 授权后首帧正常（24.5 s 冷启动含用户确认弹窗时间），预览 `fps=23.6–24.0, recv==render, drop=0`，无崩溃；截图 `docs/evidence/release_v1.0.0_main.png`。
- 资料：`README.md` 重写、`RELEASE_NOTES.md` 新增、`docs/testing.md` 追加发布验证；git 仓库初始化并打 `v1.0.0` tag。
