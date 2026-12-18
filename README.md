# Thermal Camera App

面向 HIKMICRO HM-TJ61B-3AF（Android 11 / MT6762 / armeabi-v7a）的专业热成像分析 + AI 智能诊断终端。Kotlin + Jetpack Compose，7 模块分层，无第三方新增库（JNA / TFLite 为既有依赖）。

**当前版本：v1.0.0（2026-12-18）** —— 详见 [RELEASE_NOTES.md](RELEASE_NOTES.md)

## 模块

| 模块 | 职责 |
|---|---|
| `core` | `ThermalSource` 接口、`ThermalFrame`、`DisplayMode`、`PaletteId`、厂商识别模型 |
| `hardware` | `VendorSdkSource`（JNA 直连 `HCUSBCameraSDKByJNA`，2BDF USB 设备，120×160 YUV420 ~25 fps）、`UvcSource`、`SoftwareFrameSource`、厂商 `.so`（22 个 armeabi-v7a） |
| `analysis` | `MeasurementEngine`/`FrameAnalyzer`（全帧 max/min/avg + 中心、多点、矩形/圆形 ROI、线测温、直方图、背景温差、等温比例）、`CalibrationProvider`、Planck 辐射与发射率补偿、`AlarmController`（三级迟滞报警）、`TemperatureTrend`、`ThermalRecorder`/`ThermalRecordingReader`（`.threc`）、`PaletteLuts`/`paletteById`（9 套 LUT） |
| `render` | `GlPreviewRenderer`：EGL14 + 独立渲染线程 + GLES 3 着色器（LUT、`uWin` 量程窗口、`uIso` 等温高亮）+ fps/drop 统计；`renderFrame` 软件渲染（报告用） |
| `ai` | `ModelProvider`/`InferencePipeline`（TFLite，GPU delegate 优先 / CPU 降级，独立推理线程）、`YoloPostProcess`（letterbox/NMS）、`Tracking`（检测框温度融合 + IoU 跟踪） |
| `report` | `ReportGenerator`（`PdfDocument`，6 页 A4：测温表 + 5 套调色板热像图）、3 套 JSON 模板 |
| `app` | `MainActivity`（单 Activity）、`ThermalViewModel`、`PaletteViewModel`、`ReportViewModel`、`GlPreviewView`（TextureView）、`ThermalApp`（暗色专业 UI） |

## 核心功能（v1.0.0）

- 实时热成像：TextureView + EGL14，预览稳态 23.6–25.5 fps、`recv==render`、`drop=0`，9 套调色板切换不重建 EGL（~14 ms）
- 测温：MAX/MIN/AVG 全帧统计与位置标记、中心十字、点测温、多点（≤8）、矩形/圆形 ROI、线测温、趋势曲线、32 箱直方图
- 报警：预警/报警/持续超限三级状态机（迟滞 1°C、持续 3 s 蜂鸣 + 振动）
- 显示：自动/手动量程、等温线高亮（不改变原始测温数据）、°C/°F
- AI：YOLO 检测 + 框内温度融合（min/max/avg + 背景温差）+ IoU 跟踪（ID/时长/温度变化）；GPU/CPU 自动降级
- 记录：`.threc` 原始帧录像（时间戳 + Y 平面），录像列表与回放（播放/暂停/单帧/滑块/重算测温），PDF 报告
- 界面：暗色专业热像仪布局（预览圆角卡片 + 状态胶囊 + MAX/MIN/AVG 卡片 + 工具/阈值行 + TREND/HIST 图表 + 底部五键导航）
- 使用应用时禁止屏幕超时（MainActivity 窗口 `FLAG_KEEP_SCREEN_ON`）

## 构建

```bash
export JAVA_HOME=$(dirname $(dirname $(readlink -f $(which java))))
export ANDROID_HOME=/home/luo/android-sdk

# Debug
/home/luo/gradle-8.7/bin/gradle --no-daemon assembleDebug      # app/build/outputs/apk/debug/app-debug.apk

# 单元测试（63 tests，0 failed）
/home/luo/gradle-8.7/bin/gradle --no-daemon testDebugUnitTest

# Release（需 signing/keystore.properties + signing/thermal-release.jks，均不提交）
/home/luo/gradle-8.7/bin/gradle --no-daemon assembleRelease    # app/build/outputs/apk/release/app-release.apk
```

Release 签名配置在 `app/build.gradle`（读取 `signing/keystore.properties`），产物输出到 `dist/ThermalCamera-v1.0.0.apk`，并用 build-tools 34.0.0 的 `apksigner verify` / `zipalign -c 4` 校验。

## 图标

启动图标为深色圆角底 + 橙→红温度计（Thermometer）形图标，通过 `tools/gen_logo.py` 生成（`app/src/main/res/mipmap-*/ic_launcher.png`，manifest `android:icon="@mipmap/ic_launcher"`）。

## 安装与首次启动

```bash
adb connect 192.168.18.209:38873
adb install -r dist/ThermalCamera-v1.0.0.apk
```

- 系统权限审核页（`ReviewPermissionsActivity`）：点“确认”(656,1136)
- USB 授权弹窗“要允许 Thermal Camera 访问 VIDEO DEMO 吗？”：勾选“一律打开”并点“确定”(582,757)
- 设备 `adb root` 不可用，需 `adb shell "su -c ..."`（Magisk）

## 文档与证据

- [RELEASE_NOTES.md](RELEASE_NOTES.md) — v1.0.0 版本说明（功能/验证/限制/校验和）
- [REPORT.md](REPORT.md) — 开发报告（硬件接入、渲染、测温、AI、报告、专业分析版、UI、发布）
- `docs/testing.md` — 测试与真机验证记录（A3 帧率双口径、B 弹窗、D 标定边界、AI GPU/CPU、YOLO 端到端、UI 与 release 验证）
- `docs/evidence/` — 截图与日志证据（AI/YOLO/B 弹窗/UI 改版/release 实机）
- `signing/` — release keystore（本地保管，`.gitignore` 排除，不随仓库分发）
- `dist/` — 发布 APK 与 `SHA256SUMS.txt`（APK 不提交，校验和见 RELEASE_NOTES.md）

## 硬件接入要点

- 厂商 SDK（22 个 armeabi-v7a `.so`）经 JNA 5.14 直接映射 `HCUSBCameraSDKByJNA`（`jna.nosys=true` 避免系统旧版 jnidispatch 冲突）
- 流程：`preSet` 写 `/sys/kernel/dmdp_switch/m6_switch=1` + 拷贝标定文件到 cacheDir → UsbManager 找 vendor 11231 (0x2BDF) pid 320–329 → CAMERA 权限 → requestPermission → openDevice → `SET_ISP_ADDR(7)` / `SET_USB(6)` → alarm/stream/thermal init → `SET_SEND_TEMP_ALARM_ENABLE(4)` → 流使能(5) → 25 fps 回调（`THERMAL_DATA_INFO` 报 240×320，实际 120×160 YUV420，Y 平面 19200 B）
- 帧率证据与双口径见 `docs/testing.md`（A3：含首秒 24.0 / 排除首秒 24.68，recv==render、drop=0）

## 已知限制

- 测温绝对精度待黑体源标定（当前 `FrameMinMaxCalibrationProvider` 为帧级温度映射抽象层，非像素级辐射标定）
- AI 单帧推理约 110–190 ms（未达 <50 ms）；随包 YOLO 权重为链路验证模型，真实检测精度待专用热成像权重
- 未实现：图片导入分析、报告历史中心（查询/批量 JSON·CSV 导出）、多边形 ROI、AI 温度异常识别
- `hardware/src/main/jniLibs/armeabi-v7a/*.so` 为厂商 SDK 原生库（来自设备预装应用），仅限本机/私有工程使用
