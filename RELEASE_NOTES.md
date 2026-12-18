# Thermal Camera App v1.0.0

首个正式版（2026-12-18）：面向 HIKMICRO HM-TJ61B-3AF 的专业热成像分析 + AI 智能诊断终端。

## 版本信息

| 项 | 值 |
|---|---|
| 版本 | 1.0.0 (versionCode 1) |
| 包名 | `com.thermal.app` |
| minSdk / targetSdk | 29 / 34 |
| 架构 | armeabi-v7a |
| 签名 | Release keystore（`signing/thermal-release.jks`，本地保管不随仓库分发），APK Signature Scheme v2 |
| APK | `dist/ThermalCamera-v1.0.0.apk`（48,592,732 B） |
| SHA-256 | `27389c8ea831c3f0d897e4867b9ad636487dbeac1288a55f72f33b46f5b973ac` |
| 启动图标 | 深色圆角底 + 橙→红温度计（`tools/gen_logo.py`，`app/src/main/res/mipmap-*/ic_launcher.png`） |

## 功能清单（v1.0.0）

### 实时热成像
- 厂商 SDK 直连（JNA → `HCUSBCameraSDKByJNA`，USB 2BDF 系列 VID/PID 自动识别），120×160 YUV420 实时帧（源侧 ~25 fps）
- TextureView + EGL14 独立渲染线程，GLES 3 LUT 着色器，9 套调色板（Ironbow / Rainbow / White-Hot / Black-Hot / Lava / Arctic / Medical / High-Contrast / None）
- 预览稳态 23.6–25.5 fps、`recv == render`、`drop = 0`
- 手动/自动量程（窗口映射到 LUT）、等温线高亮（显示层叠加，不改变测温数据）

### 测温与分析（统一 MeasurementEngine）
- 全帧 MAX / MIN / AVG 与最高/最低温位置标记、中心十字测温
- 点测温、多点测温（≤8）、矩形 ROI、圆形 ROI、线测温（Bresenham）
- Planck 辐射模型（`planckRadiance`/`temperatureFromRadiance`，修正光速常数 + Wien 峰值校验）、发射率/反射温度补偿、°C/°F 换算（单位换算不改变原始测温数据）
- 温度趋势曲线（240 采样环形缓冲）+ 32 箱温度直方图
- 三级温度报警（预警/报警/持续超限）：迟滞 1°C、持续 3 s 触发蜂鸣 + 振动，阈值可按 1°C 步进调节

### AI 分析
- TFLite 管线：GPU delegate 优先、自动降级 CPU；独立 `AiInference` 线程，非阻塞，AI 开启时预览仍 ~24 fps、drop=0
- YOLO 后处理（letterbox、坐标还原、IoU/NMS、置信度过滤）
- AI + 温度融合：检测框内 min/max/avg 温度、与背景温差
- IoU 目标跟踪：`Label#ID`、置信度、持续时长、最高温/温差，叠加显示与写入报告
- 说明：当前随包模型为链路验证模型（`yolo.tflite`），真实热成像场景检测精度需替换专用权重；AI 单帧推理约 110–190 ms（GPU），未达 <50 ms 目标

### 数据记录与回放
- `.threc` 二进制录像（THREC1）：时间戳 + 尺寸 + min/max/center + 原始 Y 平面；回放时重算测温与 AI
- 录像记录页：按时间倒序、时间戳与大小显示、▶ 回放 / 删除
- 回放页：播放/暂停、单帧前后、进度滑块、退出回放；同一时间戳关联
- PDF 报告：6 页 A4（测温表 + 异常 + 5 套调色板热像图），3 套 JSON 模板；报告内含 ROI/线/多点/AI 融合/报警级别

### 界面
- 暗色专业热像仪风格（Material 3 `darkColorScheme`，无 ActionBar 全屏，状态栏/导航栏同色）
- 布局：圆角预览区（LIVE/调色板名/MAX/MIN/ROI/线/AI 融合圆角标签）→ 状态胶囊（USB/fps/AI/报警）→ MAX/MIN/AVG 卡片 → 测温工具胶囊行 → 阈值/量程/等温步进行 → TREND/HIST 图表卡片 → 底部五键导航（调色板弹窗 / AI / 录像 / 报告 / 历史）

## 安装（真机）

```bash
adb connect 192.168.18.209:38873
adb install -r dist/ThermalCamera-v1.0.0.apk
# 首次启动：
# 1) 若出现系统权限审核页（ReviewPermissionsActivity）点“确认”(656,1136)
# （另：使用应用时禁止屏幕超时：MainActivity 窗口 FLAG_KEEP_SCREEN_ON）
# 2) 出现 USB 权限弹窗“要允许 Thermal Camera 访问 VIDEO DEMO 吗？”勾选“一律打开”并点“确定”(582,757)
```

## 真机验证（HM-TJ61B-3AF，Android 11）

- `assembleRelease` BUILD SUCCESSFUL；`apksigner verify` 通过（v2 签名）；`zipalign -c 4` 通过
- 安装包：`versionName=1.0.0 versionCode=1`，`run-as` 返回 `package not debuggable`（确认为 release 构建）
- 冷启动到首帧 24.5 s：因为全新安装后需等待用户在 USB 授权弹窗点“确定”（非应用耗时）；授权后首帧正常、无崩溃
- 预览：`GlPreview fps=23.6–24.0, recv=24, render=24, drop=0`；`USB 已连接`、MAX/MIN/AVG 正常刷新
- 截图证据：`docs/evidence/release_v1.0.0_main.png`

## 已知限制（如实）

- 测温绝对精度依赖标定：`FrameMinMaxCalibrationProvider` 是温度映射抽象层（等价 `tempScaleOf`），非像素级辐射标定；绝对精度待黑体源
- AI 单帧推理 ~110–190 ms（GPU），未达 <50 ms；检测限速 ~3 Hz，非逐帧
- 随包 YOLO 权重为链路验证模型，真实场景检测精度待专用热成像权重与样本评估
- 未实现：图片导入分析、报告历史中心（按日期/设备查询、JSON/CSV 批量导出）、多边形 ROI、AI 温度异常识别（设备类型/参考温度）
- `hardware/src/main/jniLibs/armeabi-v7a/*.so` 为厂商 SDK 原生库（来自设备预装应用），仅用于本机/私有工程，不构成再分发授权
