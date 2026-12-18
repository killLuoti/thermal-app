# 冷启动与 GLES 预览 — 测试记录

## 1. 冷启动口径

- **起点**：`Application.onCreate`（cold start，`am start` 之后应用创建）。
- **终点**：第一个 `ThermalFrame` 回调（`VendorSdkSource.startPreview` 回调）；成功路径三个标志位：
  - `usbPermissionGranted=true`
  - `deviceConnected=true`
  - `usbDeviceCount=1`
- 日志示例（2806 ms，最新一次）：
  `O ThermalViewModel: Cold start: first frame after 2806 ms, usbPermissionGranted=true, deviceConnected=true, usbDeviceCount=1`
- 失败路径（`openUsb` ok=false）另打印：
  `openUsbResult=false, usbPermissionGranted=..., deviceConnected=..., usbDeviceCount=...`
  用于区分“设备在但权限未授予”（`usbPermissionGranted=false, deviceConnected=true`）与“设备在但 open 失败”（`usbPermissionGranted=true, deviceConnected=true`）。
- else 分支核对（`ThermalViewModel.kt` L86–87）：先调用 `refreshUsbFlags()`，随后打印 `openUsbResult=false, ...`。

## 2. 测试前提

- `CAMERA` 权限已授予（logcat：`O MainActivity: CAMERA permission check: name=android.permission.CAMERA, result=0, shouldShowRequestPermissionRationale=false`）。
- 目标 USB 设备 `2bdf:0140`（VID=11231, PID=320）在线（cold start 标志位 `deviceConnected=true, usbDeviceCount=1`）。
- USB 枚举不稳前提：部分采样时目标设备可能未枚举（`usbDeviceCount=0`），此时 SoftwareFrameSource 仅产一帧；测试前提须注明设备在线状态。
- USB 权限已授予（`openUsb` ok=true）。

## 3. 采样（cold start 后重启）

| 采样 | 耗时 ms | 标志位 |
|---|---|---|
| 1 | 2584 | true / true / 1 |
| 2 | 2608 | true / true / 1 |
| 3 | 2650 | true / true / 1 |
| 4（新构建 installDebug 后） | 2806 | true / true / 1 |

## 4. logcat 排障

- 原生 24 fps 日志（每帧一条）会冲掉 ring buffer，导致采样/冷启动日志丢失。
  - 用 `logcat -G 16M` 重建 buffer；或过滤输出：`logcat -d -s ThermalViewModel:V MainActivity:V`。
- “读缓存 `window_dump` 导致误判”：dump 缓存不会反映最新 UI 状态，每次 `uiautomator dump` 重新执行。
- 设备 root 时可用 `su -c 'logcat -G 16M'`。
- 截屏：`adb shell "screencap -p /sdcard/preview.png"` → 主机 `adb pull /sdcard/preview.png /tmp/x.png`（`-p` 加路径；`-d` 是 display id 参数）。

## 5. GLES 预览

- 预览由 `GlPreviewRenderer`（render 模块）驱动：GLSurfaceView + `android.opengl.GLES30`，着色器内联为 Kotlin 字符串常量（GLSL ES 1.00 风格，兼容 `texture2D`）。
- 输入：单通道 Y 平面（内部格式 R8，格式 GL_RED，w×h）；`uMin/uMax` 来自 Y 平面 min/max；片元 `vec4(texture2D(uLut, vec2(t, 0.5)).rgb, 1.0)`。
- 调色板：UI 提供 9 个（None、Ironbow、Rainbow、White-Hot、Black-Hot、Lava、Arctic、Medical、High-Contrast），满足“至少 8 种”的要求；切换调色板只更新 LUT 纹理（`glTexSubImage2D`，256×1 RGB），不重建 GL 上下文；帧投递走 `submitFrame`（drop-oldest），采集回调只投递帧数据，渲染线程独立。
- 日志（过滤 `-s GlPreviewRenderer:V`）：
  - `GlPreview fps=<avg>, recv=<N>, render=<M>, drop=<K>`（每秒一行，由渲染线程 onDrawFrame 周期触发 wall-clock 秒切换）
  - `onSurfaceCreated #1`
  - `palette ... applied in total=... ms, apply=... ms`（切换耗时）
- 实测结果（本轮，截屏+日志）：
  - GL 上下文已创建：`GlPreviewRenderer: onSurfaceCreated #1`（无 `initGL failed`）。
  - A3 新统计（每秒一行，稳定输出）：如 `GlPreview fps=24.5, recv=25, render=25, drop=0`；连续几秒 `recv≈render≈24–25, drop=0`。
  - 调色板切换：走按钮 `adb shell "input tap 80 208"`（首按钮 None 坐标）触发 `palette NONE applied in total=30.2 ms, apply=8.8 ms`，total < 100 ms ✓（与按键切换路径等价）。
  - 截屏：设备端 `screencap -p /sdcard/preview.png`，主机 pull。截屏确认：界面有热成像预览（红/橙伪彩条纹 + 热点矩形）与 Generate Report 按钮；
  - B 排除法（见下文 B）逐步定位：红色 containerColor 实验、SurfaceView 隔离实验、点击路径加固。
  - 调色板按钮点击路径已加固：`Button(onClick = { Log.i("ThermalApp", "palette button clicked: ${p.id}"); paletteVm.selectPalette(p.id) })`；实测 `adb shell "input tap 80 208"` → `palette button clicked: NONE`。


## 6. 布局结构（ThermalApp.kt）

`Column(fillMaxSize)` 内为：
1. `Row(horizontalScroll)` — 调色板按钮（9 个）；
2. `Row(horizontalScroll)` — 显示模式按钮；
3. `Row(horizontalScroll)` — 单位/阈值/AI 按钮；
4.（frame 非空时）`Text` 状态 + 点/区域文本；
5. `Box(fillMaxWidth.weight(1f).padding(8.dp).onSizeChanged)`，内容为 `AndroidView(factory -> GlPreviewView(ctx, renderer))`（内含 GLSurfaceView）+ `Canvas` 叠加（测温点/ROI/AI 框）；
6. `Button` "Generate Report"。

结论：调色板 Row 与预览 Box 是 Column 兄弟（Row 在上，Box 在下经 weight 分配），不是 Box 内部叠放；未发现声明层面的 z 覆盖。按钮有尺寸（Button w=165–275, h=96，Row h=96）且可点击（`input tap 80 208` 触发 `palette NONE applied`），问题在于截图中按钮像素缺失（见 B）。

## 7. 本轮遗留结论（A/B/C）

### A1. fps 口径复核（旧 1 s 滑动窗口）

- 采样：清 logcat 后等 60 s（`logcat -c` 后 `sleep 60` 再 `logcat -d`）。
- 结果：旧实现只采到 59 行（窗口未截全 60 s），avg=24.18、P50=24.40、min=12.9、max=24.8、dropped=0；帧间隔 min=40.32 ms / max=77.52 ms。
- **均值 <25 的原因是统计窗口逻辑（1 s 滑动窗口 + 日志采样丢失），不是渲染侧丢帧**（见 A3）。

### A2. UVC 源侧出帧周期（修正：25 fps ↔ 40000 µs，不是 400000 µs）

- `VendorSdkSource.kt`：frame 日志默认采样（前 3 帧 + 每 10 帧）。
- 60 s 内 `frame #N` 计数 1508 → 约 25.1 fps（1508/60 s），稳态周期 ≈ 39.8 ms（25 fps → 40000 µs）。日志时间戳为 ms 粒度，个别间隔显示 18–80 ms 抖动（不代表缺帧，1508 帧连续编号）。dropped=0。
- **纠正：25 fps 对应帧间隔 40000 µs（40 ms），不是 400000 µs**。

### A3. 均值 <25 的定位（三数对照）

- 修改 `GlPreviewRenderer.kt` 的 fps 统计：
  - `recvFrames`：`submitFrame` 中 `frame != null` 的计数（UVC 回调收到帧数）。
  - `renderFrames`：`onDrawFrame` 中取帧并入渲染（`frame != null` 入 `ingestFrame`）的计数。
  - `dropFrames`：`submitFrame` 中 pending 帧已存在（drop-oldest）的丢弃计数。
  - 统计改为 wall-clock 秒切换触发：每秒输出一行 `GlPreview fps=..., recv=N, render=M, drop=K`（avg 取 render/秒数）。
- 修正后输出示例：`GlPreview fps=24.5, recv=25, render=25, drop=0`。
- 实测（重启后收集 ~9 s）：每秒一行，如 `recv=24, render=23, drop=0` / `recv=25, render=25, drop=0`；recv≈render、drop=0。
- 结论：**源侧 25.1 fps 与渲染侧 ~25 fps 自洽（recv≈render≈24–25/s, drop=0）；旧 24.18 属统计窗口采样丢失（60 s 只采 59 行、min=12.9 离群点），非渲染侧丢帧**。A 通过。

### A3. 长窗口复核（≥30 s）

- 操作：force-stop 后清 logcat（`logcat -c`），`am start`，等 35 s 后 dump：`adb logcat -d -s GlPreviewRenderer:V | grep "GlPreview fps"`。
- 结果：32 行，每秒恰好一行（时间戳 20:44:45 → 20:45:16），无离群秒；drop=0 恒为 0；各行 recv≈render（首秒 recv=3/render=2 为冷启动残留）。
- 稳态计算（排除首秒冷启动残留）：剩余 31 行，sum_recv=765，稳态均值=765/31≈24.68 fps；recv==render（每行 recv=render）；drop=0。双口径：含首秒 avg=768/32≈24.0，排除首秒 avg=765/31≈24.68。
- drop 语义说明（GlPreviewRenderer.kt submitFrame）：drop 触发条件为 submitFrame 被调用时已存在 pending 帧（drop-oldest 策略，仅保留最新 pending 帧）；计数处已加注释。

### B. 调色板按钮行（截屏不可见）— 已修复（TextureView 替换 GLSurfaceView）

- 结构：见上文“6. 布局结构（ThermalApp.kt）”（Column 排列，Row 与 Box 为兄弟）。
- 排除法结果：
  1. 红点实验：调色板按钮临时 `colors = ButtonDefaults.buttonColors(containerColor = Color.Red)` → 截屏 y148–262 红像素=0（红像素全在预览区 y426–1183）→ 排除 Theme/颜色/disabled。
  2. SurfaceView 隔离：预览 Box 内 AndroidView（GlPreviewView）替换为空 Box → 按钮行（y≈160–247）出现 → 根因是 GLSurfaceView 的独立 Surface 覆盖/越界。
  3. 排查：GlPreviewView 实测（onMeasure）w=688 h=608 left=0 top=0，越过 Box 覆盖按钮行；`setZOrderMediaOverlay(false)`/`setZOrderOnTop(false)` 无效；AndroidView 移出 Box 重排破坏布局（已还原）。
- 最终修复方案（TextureView 替换 GLSurfaceView，路径 1）：
  · `app/.../GlPreviewView.kt`：改为 `TextureView` + `SurfaceTextureListener`；`onSurfaceTextureAvailable` → `renderer.start(surfaceTexture, w, h)`（把 SurfaceTexture 交给渲染器）；`onSurfaceTextureSizeChanged` → `resize`；`onSurfaceTextureDestroyed` → `renderer.release()` 并返回 true；`submitFrame`/`setPalette` 仍转发给渲染器。
  · `render/.../GlPreviewRenderer.kt`：不再实现 `GLSurfaceView.Renderer`，改为 EGL14 + 自建渲染线程（“GlPreviewRender”）：`initEgl()` 用 `EGL14.eglGetDisplay/eglInitialize/eglChooseConfig(EGL_OPENGL_ES3_BIT=0x40)/eglCreateContext(CLIENT_VERSION 3)/eglCreateWindowSurface(Surface(surfaceTexture))/eglMakeCurrent`；渲染循环在 `pendingFrame`/调色板/尺寸变化时 `drawFrame()`（原 `onDrawFrame` 的 GL 逻辑全部复用：着色器、LUT 纹理、fps/recv/render/drop 统计、调色板切换），结尾 `EGL14.eglSwapBuffers`；`release()` 停止线程并 `eglDestroySurface/eglDestroyContext/eglTerminate`。
  · 修复中发现并解决：`submitFrame`/`updatePalette` 原先缺少 `lock.notifyAll()`，导致渲染线程靠 200 ms 超时轮询（render≈5 fps、drop≈20）；补上 notify 后 render≈25 fps、drop=0。
  · 未新增第三方库（TextureView、EGL14 均为平台类）。
- 三条验证证据：
  1. 截屏按钮可见：`docs/evidence/b_textureview_final.png`（整屏）、`docs/evidence/b_textureview_btnrow_y148-262.png`（裁剪放大，可见 None / Ironbow / Rainbow / White-Hot 按钮）；像素统计 y148–262 有 103 行非背景像素（此前为 0 行）。
  2. 点击路径：`adb shell "input tap 80 208"` → logcat：`I ThermalApp: palette button clicked: NONE`（21:39:13.437）与 `I GlPreviewRenderer: palette NONE applied in total=9.0 ms, apply=7.9 ms`（21:39:13.492）。
  3. fps：`docs/evidence/b_textureview_fps_32s.log`（38 行，每秒一行）；排除首秒预热（fps=0.9, recv=1, render=1）后稳态 n=37，sum_recv=908，稳态均值=908/37≈24.54 fps；recv==render（全部行一致）；drop=0（全部行）。

### C. 帧日志采样

- `VendorSdkSource.kt`：`if (true)` 每帧日志改为采样：前 3 帧 + `frameCount % 10 == 0` 时输出一次（如每 10 帧）。
- 测帧间隔/完整日志时可临时放开（改为每帧）。

## 6. Blocked / manual steps

- A2（CAMERA 撤销）：`pm revoke com.thermal.app android.permission.CAMERA` 后重启：
  `O MainActivity: CAMERA permission check: name=android.permission.CAMERA, result=-1, shouldShowRequestPermissionRationale=true`
  随后系统弹出 GrantPermissionsActivity 授权对话框（该对话框阻断应用，无 ThermalViewModel 日志）。手动：Settings → Apps → Thermal → Permissions → Camera。
- USB 权限撤销：`pm clear com.thermal.app` 或 `su -c 'echo 0 > /sys/bus/usb/devices/1-1/authorized'` 后重启，expect else 分支日志 `openUsbResult=false, usbPermissionGranted=false, deviceConnected=true, usbDeviceCount=1`（设备在但权限未授权；若 open 本身失败则 `usbPermissionGranted=true, deviceConnected=true`）。
- adb 连接：192.168.18.209:38873。
- B 按钮行截屏可见：已修复（TextureView 替换 GLSurfaceView，见 B 节与 docs/evidence/）。
- D 分项提示词 3（测温算法单元测试 + CalibrationProvider 抽象；合成辐射帧验证点/ROI/线测温与发射率修正；`gradle --no-daemon testDebugUnitTest`）已完成（29/29 通过，见下文 D 节）。

### D. 测温算法单元测试 + CalibrationProvider 抽象

- `analysis/.../Calibration.kt`（新增）：`interface CalibrationProvider { fun calibrationFor(frame): FrameCalibration }`；`FrameCalibration(minT, maxT, yMin, yMax).temperatureOf(y)` 线性标定；默认实现 `FrameMinMaxCalibrationProvider`（帧级 min/max 温度 + Y 平面扫描 min/max，等价于 `tempScaleOf`）。
- `analysis/.../Measurement.kt`：`pointTemperature` / `regionStats` 新增可选 `calibration: CalibrationProvider` 参数（默认 `FrameMinMaxCalibrationProvider`，与原行为一致）；新增 `lineStats(frame, x1, y1, x2, y2, params, calibration)` 与 `LineResult`（Bresenham 采样，含端点，返回 min/max/avg/maxPoint，越界点跳过）。
- 单测：`analysis/src/test/java/com/thermal/analysis/{MeasurementTest.kt, RadiationTest.kt}`；合成帧（4x3，Y=0..11，minTemp=10°C/maxTemp=120°C，温度=10+10*y）+ 合成辐射（planckRadiance / temperatureFromRadiance 往返）验证点/ROI/线测温、越界与裁剪、发射率修正（e=0.5 按 Stefan-Boltzmann 公式计算期望值、e<1 读数升高、reflectTemperature 影响）、自定义 CalibrationProvider 注入、默认 provider 与 tempScaleOf 等价、NaN 回退。
- 测试依赖：`analysis/build.gradle` 仅新增 `testImplementation 'junit:junit:4.13.2'`（测试专用，app 无新增依赖）。
- 结果：`gradle --no-daemon testDebugUnitTest` → **BUILD SUCCESSFUL，20 tests completed，0 failed**（MeasurementTest 16 + RadiationTest 4）。
- app 回归：`installDebug` BUILD SUCCESSFUL；真机启动后 `GlPreview fps=24.3, recv=25, render=25, drop=0`，无崩溃。

### B（弹窗方案）：调色板选择改为触发按钮 + DropdownMenu

- 背景约束：GLSurfaceView 覆盖区域 top=0..608（预览 Box 及其上方），内联按钮行会被覆盖；改用 Popup/DropdownMenu 独立 Window 层，不受 GLSurfaceView 边界影响。
- 改动（`app/src/main/java/com/thermal/app/ThermalApp.kt`）：
  · 移除顶部内联调色板按钮行（旧的 `palette button clicked: ...` 日志随该行一并移除）。
  · 底部栏（`Box` 预览区与 `Generate Report` 同排，位于 y≈1130–1167，超出 0..608 覆盖区）：`Button("调色板: <selectedPalette.name>")` 触发 `DropdownMenu` 列出 `paletteVm.palettes` 全部 9 项；点击项 → `Log.i("ThermalApp", "palette item clicked: ${p.id}")` → `paletteVm.selectPalette(p.id)` → 关闭菜单。
  · 触发按钮点击日志：`palette trigger clicked`。
  · 渲染器保持 TextureView + EGL14（上一轮已验证：onSurfaceCreated #1，切换不重建上下文）。
- 三条验证证据（真机 adb 192.168.18.209:38873）：
  1. 触发按钮可见：`docs/evidence/b_popup_trigger.png`（整屏）、`docs/evidence/b_popup_bottom_trigger.png`（底部裁剪，可见“调色板: Rainbow”与“Generate Report”）。像素：底部紫色按钮 bbox x9..618 y1130..1167（原图中），文字经裁剪放大确认。
  2. 点击触发 → 菜单出现 → 选择项生效：`docs/evidence/b_popup_menu_open.png`（弹出 9 项：None/Ironbow/Rainbow/White-Hot/Black-Hot/Lava/Arctic/Medical/High-Contrast，独立 Window 层覆盖预览）；`input tap 140 495` 选 White-Hot 后 `docs/evidence/b_popup_selected_whitehot.png`（底部标签变为“调色板: White-Hot”，预览变为灰度白热）；日志原文（`docs/evidence/b_popup_click.log`）：
     `I ThermalApp: palette trigger clicked`（21:51:12.880）
     `I ThermalApp: palette item clicked: IR_WHITE_HOT`（21:51:30.743）
     `I GlPreviewRenderer: palette IR_WHITE_HOT applied in total=9.6 ms, apply=8.9 ms`（21:51:30.826）
  3. fps 稳态：`docs/evidence/b_popup_fps_34s.log`（34 行，每秒一行）：sum_recv=830，avg≈24.41 fps，recv==render 全部一致，drop=0 全部行；`onSurfaceCreated` 仍为 #1（切换未重建 GL 上下文）。
- 结论：B 三条验证通过（按钮可见、弹窗选择触发 palette applied、稳态 ≥24 fps 且 drop=0）。

### D 边界测试补充（BoundaryTest.kt，9 个新用例）

- 发射率边界：e=1.0 点/ROI 不补偿（70°C / 20,70,45）；e=0.1 点与 ROI 与 Stefan-Boltzmann 期望值一致（1e-6），e 越小读数越高；e=1.0 恒等。
- 单像素 ROI（1×1）：min=max=avg，且等于点测温值；带发射率修正时一致。
- 全同温帧（minT==maxT）：yMax==yMin 时 `temperatureOf(y)` 返回常数（不 NaN），点/ROI/线结果等于该常数；带发射率修正时按公式换算。
- °C/°F：`celsiusToFahrenheit(0)=32`、`(100)=212`、`(-40)=-40`、`(37)=98.6`；`fahrenheitToCelsius` 反算；5 组往返一致；`convertForDisplay`（App 使用同一函数）；NaN 传播。
- 结果：`gradle --no-daemon testDebugUnitTest` → **BUILD SUCCESSFUL，29 tests，0 failed**（MeasurementTest 16 + RadiationTest 4 + BoundaryTest 9）。
- CalibrationProvider 定位（已写入 `Calibration.kt` KDoc）：`FrameMinMaxCalibrationProvider` 是“温度映射抽象层”，与 `tempScaleOf` 等价，不是像素级辐射标定；绝对精度标定待黑体源；未来可替换为基于 `planckRadiance`/`temperatureFromRadiance` 的辐射级 provider。

### 分项提示词 4：AI 推理管线 + ModelProvider 抽象 + 占位模型

- 依赖（ai/build.gradle）：`org.tensorflow:tensorflow-lite:2.16.1`、`org.tensorflow:tensorflow-lite-gpu:2.16.1`、`org.tensorflow:tensorflow-lite-gpu-api:2.16.1`（缺 gpu-api 时 GpuDelegate 运行期报 NoClassDefFoundError: GpuDelegateFactory$Options）。
- 新增 `ai/.../ModelProvider.kt`：`interface ModelProvider { fun provide(): ModelSpec? }`；`ModelSpec(AiModel, assetPath, isPlaceholder)`；默认 `PlaceholderModelProvider` 指向 `assets/models/placeholder.tflite`（7 KB 合法 .tflite，仅用于打通管线，非真实检测精度）。
- 新增 `ai/.../InferencePipeline.kt`（实现 `AiEngine`）：
  · TFLite `Interpreter` 优先 GPU delegate（`GpuDelegate()` + `Interpreter.Options().addDelegate(...)`），构造/allocateTensors/推理抛异常自动降级 CPU（`setNumThreads(2)`，XNNPACK）；降级后 `cpuOnly=true`，后续直接 CPU。
  · 独立单线程 `AiInference` executor；`submit(frame)` 仅 `pendingFrame.set` + CAS 调度，drop-oldest，帧回调/渲染线程零阻塞；推理结果写 `AtomicReference`，UI 以 150 ms 轮询读取。
  · 推理输入/输出用直接 ByteBuffer（`getInputTensor(0).dataType()` 分支 FLOAT32/UINT8/INT8/INT32），避免 `run(Object[], Object[])` 的 DataType 解析问题。
  · 占位检测：全帧最高温像素 → HOT_SPOT（associatedTemperature 由 `pointTemperature` 从辐射数据计算）。
  · 日志节流：每 25 次推理一行 `AI pipeline: model=... delegate=gpu|cpu ready=true infer=X ms n=... dets=...`；单次 >25 ms 输出 `AI inference slow`。
- app 接线（`ThermalApp.kt`）：`InferencePipeline(context.applicationContext, PlaceholderModelProvider())`；`frameSink` 在 `thermal.aiEnabled` 时 `aiPipeline.submit(f)`；`LaunchedEffect(aiEnabled)` 里 `start()` + 轮询 `latest`；Canvas 与报告改用 `aiDetections`/`aiPipeline.latest`；`onDispose` 调 `close()`。`StubAiEngine` 仍保留但不再被 app 使用。
- 验证证据：
  · GPU delegate 正常：`docs/evidence/ai_gpu_pipeline.log` — `model loaded: model=placeholder_v0 delegate=gpu`；`AI pipeline: ... delegate=gpu ... infer=6.33–9.10 ms ... dets=1`（首次推理 630 ms 为 warmup）。
  · CPU 降级路径：`docs/evidence/ai_cpu_fallback.log` — `GPU delegate unavailable, fallback to CPU: NoClassDefFoundError: ...GpuDelegateFactory$Options;` → `delegate=cpu` → `infer=1.09–5.51 ms`。
  · 不阻塞 25 fps 预览：AI 开启（GPU）时 `docs/evidence/ai_gpu_fps.log` 稳态 avg=24.69 fps（n=26）、recv==render、drop=0；CPU 降级时 avg=24.36 fps（n=11）、drop=0。
  · 设备测试注意：每次 `installDebug` 后系统弹“请选择要向 Thermal Camera 授予哪些权限”页面（ReviewPermissionsActivity），需 tap 确认 (656,1136)；`AI: 开/关` 按钮位于顶部滚动行 x≈718 y≈304。

### 收尾验证：AI 检测框叠加 + 报告 PDF（分项提示词 4 后续）

- AI 检测框叠加：AI 开启（`AI: 开`，顶部行 x≈718,y≈304）时截屏，预览区存在纯红 (255,0,0) 像素构成的检测框，bbox (316,751)-(352,787)（37x37 px）；放大裁剪图 `docs/evidence/ai_box_zoom.png`，整屏 `docs/evidence/ai_overlay_screenshot.png`。此时 `AiPipeline: AI pipeline: model=placeholder_v0 delegate=gpu ready=true infer=10.06–10.28 ms n=17175..17200 dets=1`。
- 报告：AI 开启时点击 `Generate Report`（底栏 x≈467,y≈1128）→ `ReportViewModel: report generated in 169ms -> /data/user/0/com.thermal.app/cache/report.pdf (228715 bytes)`；`pdfinfo` 6 页 A4 (595x842)；`pdftotext` 第 1 页含 `- region(36,48 48x64) min=21.8 max=24.9 avg=22.2°C` 与 `- AI HOT_SPOT @(48,75) conf=0.90`；证据 `docs/evidence/report_verification.txt`。
- `REPORT.md` 已按当前状态重写（构建/部署、硬件、渲染、测温、AI、报告、未完成项）。
- 未完成项：真实 YOLO .tflite 模型接入（当前占位模型仅验证管线）；黑体源绝对精度标定；AI 检测框在红色热斑背景对比度低（可改高对比配色）。

### AI 检测框高对比改造（后续）

- 旧实现：红色描边（Color.Red）在 Rainbow 调色板红色热斑上对比度低；现改为亮绿 `Color(0xFF00FF66)` 4px 描边 + 黄色粗体标签（android.graphics.Paint，textSize 28f，黑阴影），标签内容 `HOT_SPOT <温度><°C|°F> <confidence>`（温度经 conv() 支持 °C/°F 切换）。
- 真机验证（AI 开）：截屏 `docs/evidence/ai_overlay_highcontrast.png`、放大 `docs/evidence/ai_overlay_label_zoom.png`；像素：绿色框 465 px，bbox (315,750)-(353,788)；黄色标签 1949 px，bbox (319,724)-(607,746)；视觉确认标签文字 `HOT_SPOT 22.5°C 0.90`。
- 同期日志：`AiPipeline: AI pipeline: model=placeholder_v0 delegate=gpu ready=true infer=5.30–6.25 ms ... dets=1`；预览 fps `docs/evidence/ai_overlay_fps.log`：n=21，avg=24.38，recv==render，drop=0。
- 代码位置：`app/src/main/java/com/thermal/app/ThermalApp.kt` Canvas 中 `if (thermal.aiEnabled)` 块（新增 `import android.graphics.Paint`、`androidx.compose.ui.graphics.nativeCanvas`）。

### 辐射级 CalibrationProvider + 普朗克公式修正 + YOLO 后处理预置（真实模型接入准备）

- **修正 `planckRadiance` 物理公式错误**：原实现分母为 `exp(h/(λkT)) - 1`（指数中漏了光速 c），使普朗克辐射亮度退化为近似 ∝T 的线性函数；已改为 `exp(h·c/(λ·k·T)) - 1`。新增 `RadiationTest` 数值校验：B(10 µm, 300 K) ≈ 9.901e6 W·sr⁻¹·m⁻²·m⁻¹（1% 容差）；300 K 维恩峰值 λmax ≈ 9.66 µm（±0.05）。
- **新增 `RadianceCalibrationProvider`（analysis/Calibration.kt）**：`FrameCalibration` 增加 `radianceMode`、`lambda` 字段；radianceMode=true 时 `temperatureOf(y)` = 在 `planckRadiance(λ, minT+273.15)` 与 `planckRadiance(λ, maxT+273.15)` 之间对 y 线性插值辐射亮度 → `temperatureFromRadiance` 反演 − 273.15 得 °C。默认 provider 仍为 `FrameMinMaxCalibrationProvider`（线性、行为不变）。y 越界夹取；minT==maxT 返回常数不 NaN。
- **新增单测 `RadianceCalibrationTest`（7 个）**：端点误差 <0.05°C、中点符合普朗克插值、单调递增且与线性插值有差异、越界夹取、全同温不 NaN、与发射率补偿组合一致、默认 provider 仍为线性。
- **新增 `ai/.../YoloPostProcess.kt`（真实模型接入的预处理/后处理工具，纯 Kotlin，已单测）**：`letterboxTransform(srcW, srcH, inputSize)` + `LetterboxTransform.toSource(BoxF)`（缩放/填充逆映射）、`iou`、类别感知 `nms(dets, iouThreshold, maxDetections)`、`decodeYoloOutput(output, numClasses, numAnchors, channelFirst, confThreshold, labels, lb, temperatureAt)`（YOLOv8/YOLO11 输出 [1, 4+C, N] 或 [1, N, 4+C] 解码 → `AiDetection`，框中心温度由回调从辐射数据计算）。
- **单测 `ai/src/test/.../YoloPostProcessTest`（7 个）**：120x160→640 letterbox（scale=4, padX=80）、逆变换往返、IoU、同类/跨类 NMS 与 maxDetections、channel-first / channel-last 解码、置信度阈值过滤、temperatureAt 回调中心坐标。
- `ai/build.gradle` 增加 `testImplementation 'junit:junit:4.13.2'`（仅测试）。
- **测试结果**：`gradle --no-daemon testDebugUnitTest` → **45 tests, 0 failed**（analysis: MeasurementTest 16 + RadiationTest 6 + BoundaryTest 9 + RadianceCalibrationTest 7；ai: YoloPostProcessTest 7）。
- `gradle --no-daemon installDebug` BUILD SUCCESSFUL；真机启动正常（`GlPreview fps=23.6–28.5, recv==render, drop=0`，无崩溃）。

### YOLO 路径接入 InferencePipeline（真实模型就位即可启用）

- `ai/.../ModelProvider.kt` 新增 `YoloModelProvider(labels, assetPath="models/yolo.tflite", inputSize=640, exists)`（assets 无模型时 provide() 返回 null）与 `FallbackModelProvider(primary, fallback)`；app 端 `ThermalApp.kt` 使用 `FallbackModelProvider(YoloModelProvider(labels=readLabels(appCtx), exists=assets 可打开), PlaceholderModelProvider())`，`labels` 读取 `assets/models/labels.txt`（缺失时默认 `["HOT_SPOT"]`）。
- `InferencePipeline` 新增 `configureMode(itp)`：输入张量 rank==4 且 shape[3]==3 → `yoloMode=true`，否则 placeholder 模式；启动日志 `input shape=[...] mode=yolo|placeholder`。
- YOLO 路径 `runYolo(frame)`：`letterboxTransform(120,160,inputSize)` → `fillLetterboxInput`（NHWC 归一化 float，填充区 0；支持 FLOAT32/UINT8/INT8 量化输入）→ `itp.run(ByteBuffer)` → 输出按 `yoloLayoutFromShape(shape)` 推断 `[4+C, N]` / `[N, 4+C]`（支持 FLOAT32/UINT8/INT8 反量化）→ `decodeYoloOutput(confThreshold=0.35, labels, lb, temperatureAt=pointTemperature)`；GPU 失败自动降级 CPU 重试一次（沿用既有阶梯）。
- 纯函数与单测：`yoloLayoutFromShape`（[1,84,8400]→C=80,N=8400,channelFirst=true；[1,8400,84]→false）、`fillLetterboxInput`（2x2→4x4 无填充的块扩展、120x160→640 padX=80 区域为 0、中心像素值正确）——`YoloPostProcessTest` 10 个用例。
- 测试结果：`gradle --no-daemon testDebugUnitTest` → **48 tests, 0 failed**（analysis 38 + ai 10）。
- 真机回归（placeholder 模型）：`AiPipeline: input shape=[1, 1] mode=placeholder` → `model loaded: model=placeholder_v0 delegate=gpu` → `infer=6.59–12.10 ms dets=1`；`GlPreview fps=23.5–23.7, recv==render, drop=0`。
- 未验证项（如实）：尚未提供真实 YOLO `.tflite` 权重，因此 YOLO 路径只通过纯函数单测验证解码/预处理，未在真机上以真实模型端到端跑过；模型到位后只需放入 `ai/src/main/assets/models/yolo.tflite`（+ 可选 `labels.txt`）。

### YOLO 路径端到端冒烟验证（合成 tiny .tflite，非真实权重）

- 目的：在没有真实 YOLO 权重的情况下，验证 `configureMode → runYolo(letterbox 预处理 → 解释器 → 输出布局推断 → decodeYoloOutput)` 的胶水在真机可用。
- 构造：用 python3.12 + flatbuffers + `ai_edge_litert.schema_py_generated`（pip 安装 ai-edge-litert 到 /tmp/pylibs）手工构建 504 字节合法 TFLite 模型 `docs/evidence/tiny_yolo_test_model.tflite`：单 RESHAPE 算子，输入 [1,4,4,3] FLOAT32 → 输出 [6,8]（C=2, N=8；`yoloLayoutFromShape` 判为 channelFirst、classes=2、anchors=8）。
- 本地校验（x86_64 `ai_edge_litert.interpreter`）：in (1,4,4,3) float32 / out (6,8) float32，invoke 成功。
- 真机（临时放入 `ai/src/main/assets/models/yolo.tflite` + `labels.txt`=HOT,COLD，构建安装；验证后已删除并重建回 placeholder）：
  · `AiPipeline: input shape=[1, 4, 4, 3] mode=yolo`
  · `model loaded: model=yolo delegate=gpu`
  · `AI pipeline: model=yolo delegate=gpu ready=true infer=3.30–4.71 ms n=25..125 dets=0`（dets=0：合成模型输出只是归一化像素值，分数未达 0.35 阈值，无检测框；解码路径正常执行、无异常）
  · 预览 `GlPreview fps=23.5–23.9, recv==render, drop=0`（`docs/evidence/ai_yolo_e2e_fps.log`）
  · 日志：`docs/evidence/ai_yolo_e2e_tiny_model.log`
- 回滚验证：删除临时模型后重建，真机日志 `input shape=[1, 1] mode=placeholder`、`model loaded: model=placeholder_v0 delegate=gpu`。
- 仍待：真实 YOLO 权重（`assets/models/yolo.tflite` + labels）与真实检测框/精度验证；合成模型只能证明路径打通，不代表检测质量。

### YOLO 路径端到端验证（合成检测模型，带真实检测输出）

- 在上一版 RESHAPE-only 冒烟模型基础上构造 908 字节合成模型 `docs/evidence/tiny_yolo_det_test_model.tflite`：`RESHAPE [1,4,4,3] → [1,6,8]` + `ADD bias[1,6,8]`（cx/cy=1.5, w/h=1.0, score0=1.0, score1=-2.0），本地 `ai_edge_litert.interpreter` 校验输出 shape (1,6,8)、score0=1.0、score1=-2.0。
- 临时放入 `assets/models/yolo.tflite` + `labels.txt`(HOT,COLD) 重建并真机运行（AI 开）：
  · `input shape=[1, 4, 4, 3] mode=yolo` / `model loaded: model=yolo delegate=gpu`
  · `AI pipeline: model=yolo delegate=gpu ready=true infer=3.74–4.74 ms n=25..125 dets=1`（decodeYoloOutput + NMS 输出 1 个检测）
  · 截屏：亮绿检测框 bbox (219,639)-(389,817)（2229 px），黄色标签 bbox (222,613)-(428,632)（1259 px）；放大视觉确认标签文字 `HOT 19.8°C 1.27`（label/温度/置信度，温度来自辐射数据）——证据 `docs/evidence/ai_yolo_det_screenshot.png`、`ai_yolo_det_zoom.png`、`ai_yolo_det_e2e.log`
  · 预览 fps：`GlPreview fps=23.5–24.3, recv==render, drop=0`（`docs/evidence/ai_yolo_det_e2e_fps.log`）
  · 报告：点击 Generate Report → `report generated in 172ms ... (227658 bytes)`，第 1 页含 `- AI HOT @(21,44) conf=1.27`（`docs/evidence/report_yolo_tiny_model.txt`）
- 验证完成后删除临时模型并重建（当前安装为 placeholder 回落版，`input shape=[1, 1] mode=placeholder`）。
- 局限（如实）：合成模型仅验证 YOLO 路径的胶水（预处理 → GPU 解释器 → 布局推断 → 解码/NMS → 渲染叠加 → 报告），不代表真实检测精度；真实 YOLO 权重仍待提供（放入 `ai/src/main/assets/models/yolo.tflite` + 可选 `labels.txt` 即自动启用）。

### 真实 YOLOv8n（COCO）接入与真机实测

- 模型：HuggingFace `krzysztof-witkowski/yolov8-demo-models` 的 `tflite/yolov8n.tflite`（3,408,272 B，COCO 80 类）。本地 `ai_edge_litert.interpreter` 校验：输入 `[1,512,512,3] FLOAT32`、输出 `[1,84,5376] FLOAT32`（归一化 cxcywh × 512 坐标系 + 80 类分数）。标签 `assets/models/labels.txt` = COCO 80 类（person 首项）。
- 已放入 `ai/src/main/assets/models/yolo.tflite`（+ labels.txt）；`ThermalApp` 的 `FallbackModelProvider` 自动选中 `YoloModelProvider`（placeholder 仍作缺模型兜底）。
- 管线适配：
  · `runYolo` 重写为直接写 ByteBuffer 的 letterbox 预处理：填充值 114/255（YOLO 约定）、Y 平面灰度复制到 RGB 3 通道、按张量 dtype 量化（FLOAT32 / INT8 / UINT8，量化用 roundToInt + zeroPoint）；输出按 dtype 反量化后用复用缓冲（避免每帧大数组分配）。
  · `decodeYoloOutput` 增加 `coordScale`（归一化输出 × inputSize）与 `fillLetterboxInput(padValue)`；真实模型用 `confThreshold=0.25, iouThreshold=0.70, maxDetections=20, coordScale=512`。
  · 自适应降级：GPU delegate 首次推理 >500 ms 判定该模型不适合 GPU → 自动关闭并切 CPU/XNNPACK（避免每帧数秒卡死推理）。
- 真机（192.168.18.209:38873，AI 开）实测：
  · `input shape=[1, 512, 512, 3] mode=yolo` → GPU delegate 首帧 5306 ms → 自动切 CPU（`GPU delegate too slow for this model (5307 ms first inference); switching to CPU`；切解释器期间约 46 s 无推理输出，但预览不受影响）
  · CPU/XNNPACK：`AI pipeline: model=yolo delegate=cpu ready=true infer=788–792 ms n=25..50 dets=0`
  · 当前热成像场景（渐变色块，无 COCO 目标）dets=0 属预期；本地验证：同一模型对 bus.jpg（RGB）检出 person 0.73 / bus 等 45 候选；对**灰度复制 RGB** 输入仍检出 person 30 / bus 10 候选 → 说明仅 Y 平面输入也可用，dets=0 是场景无目标而非管线失败。
  · 预览 fps：`GlPreview fps=23.4–24.3, recv==render, drop=0`（`docs/evidence/real_yolo_fps.log`），单次推理 ~0.79 s（≈1.25 Hz 检测），推理线程与渲染解耦、不阻塞 25 fps。
  · 日志/截图：`docs/evidence/real_yolo_device.log`、`real_yolo_screenshot.png`
- 另测（已放弃）：`anan19990108/yolov8s-1024-int8-tflite`（11.6 MB）在真机 GPU 首帧 25.6 s / 稳态 ~9 s，CPU 7.8 s → 不可用，已换为上面的 yolov8n 512。
- 如实结论：真实 YOLO 已跑通（模型识别为 yolo 模式、CPU 推理结果无异常、抽帧率 ~1.25 Hz、预览 24 fps 不掉帧）；受设备算力限制（MT6762，4×A53，GPU delegate 对该量化模型慢），暂达不到实时 25 fps 检测；热成像场景未见 COCO 目标所以 dets=0。

### 真实 YOLO 性能优化：换 yolov8n-256 模型 + 推理限速

- 换模型：`camthink-ai/ne302` 的 `yolov8n_256_quant_pc_ui_od_coco.tflite`（3,382,936 B，COCO 80 类）→ `assets/models/yolo.tflite`。IO：输入 `[1,256,256,3] UINT8`（scale=1/255, zp=0）、输出 `[1,84,1344] INT8`（scale=0.004539, zp=-128），坐标仍为归一化 0..1（×256）；本地 `ai_edge_litert.interpreter` 对 bus.jpg 验证：person 0.645、bus 等 43 候选。
- 中间测量（512 模型）：GPU warmup 4005 ms，稳态 562–578 ms；CPU 780 ms → 太慢，换 256 模型。
- 修正自适应降级判定：原来看第 1 次推理（含 GPU shader 编译 warmup）会误判；改为记录 warmup 并看第 3 次（>500 ms 才切 CPU）。
- 256 模型实测（未限速时）：GPU warmup 2830 ms，前几次 162–168 ms，随后持续满速负载下逐步劣化到 ~1200 ms（GPU 持续满载降频）→ 加**推理限速**：两次推理最小间隔 300 ms，等待后取最新 pending 帧（drop-oldest）。
- 限速后实测（真机，AI 开）：`model loaded: model=yolo delegate=gpu`、`GPU warmup inference: 3121 ms`；AI 日志每 25 次一行：`model=yolo delegate=gpu ready=true infer=193.86/220.44/205.76 ms ... dets=0`；46 s 内 144 次推理：median 218 ms、除 warmup 外 max ~312 ms（无劣化）；实际检测频率 ≈ 2 Hz（300 ms 间隔 + ~200 ms 推理）。
- 预览：`GlPreview fps=24.37 (n=19), recv==render, drop=0`（`docs/evidence/real_yolov8n256_fps.log`、`real_yolov8n256_device.log`）。当前热成像场景无 COCO 目标 → dets=0。
- 结论：真实 YOLOv8n(256) 在当前设备 GPU delegate 上稳态 ~200–250 ms/次、限速 ~2 Hz 检测，预览稳定 24 fps；不需要再切 CPU。

### 面向热成像数据的开源权重：HIT-UAV 热成像 YOLOv8n（5 类）接入

- 搜索与选型（HuggingFace）：`KissTheHabit/yolov8n-hituav-thermal-finetune`（在 HIT-UAV 红外热成像数据集上微调的 YOLOv8n，5 类 `Person, Car, Bicycle, OtherVehicle, DontCare`，数据集 CC0，权重 AGPL-3.0）。另外也看了 `banghyunmin/thermal-people-yolov11n`、`pitangent-ds/YOLOv8-human-detection-thermal`、`ThermalVariations/tv-thermal-yolov8n`（太阳能热缺陷 3 类）。
- 转换（本机，无 GPU）：python3.12 venv（`/tmp/yenv`）装 torch-cpu + ultralytics 8.4.244 + onnx + onnx2tf + tensorflow-cpu：
  1. `ultralytics ONNX 导出`：`YOLO('/tmp/thermal_hituav.pt').export(format='onnx', imgsz=256, opset=12)` → `/tmp/thermal_hituav.onnx`（11.6 MB）
  2. `onnx2tf -i thermal_hituav.onnx -o /tmp/thermal_hituav_tf` → `thermal_hituav_float32.tflite`（12,122,068 B；另有 float16 5.8 MB 但本地 XNNPACK 不支持 float16 MAX_POOL）
  - 注：ultralytics 8.4 的 `format='tflite'` 已改走 `litert-torch`（安装超时），因此用 ONNX → onnx2tf 路线
  - 模型 sha256：`46f991bac009e3b0eef33e3cc8237997b1073829c38f5a5b0c2c8a1dacea85c9`（`docs/evidence/thermal_yolo_model.sha256`）
- 模型 IO：输入 `[1,256,256,3] FLOAT32`、输出 `[1,9,1344] FLOAT32`（4+5 通道，N=1344），**坐标为像素（0..256）而非归一化** → `InferencePipeline.runYolo` 增加自动判断：前 4 通道绝对值 max ≤2 视为归一化（coordScale=inputSize），否则像素（coordScale=1）。标签 `assets/models/labels.txt` = Person/Car/Bicycle/OtherVehicle/DontCare。
- 本地验证（ai_edge_litert，HIT-UAV 测试图 t1/t2/t3 及灰度复制 RGB 版本）：RGB 输入 t1 → Car 0.75 + OtherVehicle；t2 → Person 0.65；t3 → Car 0.74；灰度（仅亮度）输入仍检出 t1 33 / t2 2 / t3 24 候选（top 0.84/0.65/0.80）→ 仅 Y 平面也可用。
- 真机实测（192.168.18.209:38873，AI 开）：
  · `GPU delegate unavailable, fallback to CPU: IllegalArgumentException: Internal error: Error applying delegate`（onnx2tf 导出的图里有 GPU delegate 不支持的算子/形状）→ 自动降级 CPU
  · `input shape=[1, 256, 256, 3] mode=yolo`、`model loaded: model=yolo delegate=cpu`
  · `AI pipeline: model=yolo delegate=cpu ready=true infer=309.85/342.42/336.68/340.76/356.05 ms ... dets=3/3/3/2/3`（~310–360 ms/次，配合 300 ms 限速约 1.5–2 Hz）
  · 检测结果（报告文本 `docs/evidence/report_thermal_yolo.txt`）：`AI Person @(44,72) conf=0.40`、`Person @(49,77) conf=0.37`、`Person @(61,73) conf=0.34`；截屏可见 3 个亮绿框 + 黄色标签 `Person 21.4°C 0.39` 等（`docs/evidence/thermal_yolo_screenshot.png`、`thermal_yolo_zoom.png`）
  · 说明：当前场景是合成渐变热图、无真实人体，这 3 个 Person 大概率是误检（热斑被当作人），但**真实热成像权重已接入并在真机产出检测**；需要真实人体热像才能评估精度
  · 预览 `GlPreview fps=24.36 (n=14), recv==render, drop=0`（`docs/evidence/thermal_yolo_fps.log`）

### 修复真实热成像 YOLO 的 GPU delegate 失败（动态 shape_signature）

- 现象：HIT-UAV 模型（onnx2tf flatbuffer_direct 导出）在真机 GPU delegate 报 `IllegalArgumentException: Internal error: Error applying delegate:`（空 message）→ 自动降级 CPU（~310–330 ms）。float16 变体更是直接 CPU 解释器失败（`conv.cc:361 input_type == kTfLiteFloat32...` 不支持 fp16 conv）。
- 根因（设备 logcat `tflite` tag）：`Attempting to use a delegate that only supports static-sized tensors with a graph that has dynamic-sized tensors (tensor#65 is a dynamic-sized tensor)` —— onnx2tf 导出留有动态 shape_signature（如 `wa/model.4/Split_output_1` 的 shape_signature = `[-1,32,-1,-1]`，虽实际 shape 为 `[1,32,32,32]`）。
- 修复：用 ai_edge_litert 的 schema_py_generated 的 **ModelT object API** 读入模型（`ModelT.InitFromObj(Model.GetRootAsModel(buf,0))`），把每个 tensor 的 `shapeSignature` 清空（→ 全静态），再 `obj.Pack(builder)` + `builder.Finish(off, b"TFL3")` 重新写出 `/tmp/thermal_hituav_static.tflite`（12,115,976 B，清除了 492 个 tensor 的 signature）。本地 `ai_edge_litert.interpreter` 复测：t1 图 33 候选、class3 0.51 / class1 0.75，与修复前一致。
- 真机验证（修复后模型已放入 `assets/models/yolo.tflite`）：
  · `tflite: Replacing 280 out of 280 node(s) with delegate (TfLiteGpuDelegateV2) node, yielding 1 partitions for the whole graph.`
  · `AiPipeline: model loaded: model=yolo delegate=gpu`、`GPU warmup inference: 7150 ms`
  · 稳态：`infer=361.83 → 189.14 → 231.47 → 173–200 ms`（n=25/50/75…，median ≈190 ms），**比 CPU 的 ~315 ms 快约 40%**，GPU delegate 真正生效
  · dets=3 与 CPU 时一致（`dets=3`），截屏 `docs/evidence/thermal_yolo_gpu_screenshot.png`
  · 预览 `GlPreview fps=24.41 (n=17), recv==render, drop=0`（`docs/evidence/thermal_yolo_gpu_fps.log`）
  · 模型 sha256（静态化后）：见 `docs/evidence/thermal_yolo_gpu_model.sha256`
- 备注：`onnx2tf -tb tf_converter` 在本机因 TensorFlow 2.22 触发 SIGILL（非法指令）不可用，因此采用「flatbuffer_direct + 清 shape_signature」方案；`-tb flatbuffer_direct` 的 int8/fp16 路线不必再试。

### AI 推理耗时拆解与优化（当前状态口径）

- 当前状态口径（**如实**）：GPU delegate 生效（280/280 节点 TfLiteGpuDelegateV2），**单帧 total 稳态中位数约 130 ms（run≈123 ms），未达 <50 ms 目标**；检测限速 300 ms 最小间隔 → 实际检测频率约 **2.3 Hz**（实测平均间隔 0.432 s），**非逐帧检测**。
- 新增日志格式（`InferencePipeline.runYolo`，每次推理一行）：
  `AiPipeline timing: pre=X ms, run=Y ms, copy=Z ms, post=W ms, total=T ms, delegate=gpu|cpu, dets=N`
  · pre = letterbox 预处理（缩放/填充/归一化/量化 + 写入输入 ByteBuffer）
  · run = `interpreter.run(inBuf, outBuf)` 本身
  · copy = 输出 ByteBuffer → FloatArray 反量化拷贝
  · post = 布局推断 + coordScale + decodeYoloOutput（阈值/NMS/框映射/温度回填）
  · total = runYolo 整体
- 拆解数据（HIT-UAV YOLOv8n，256 输入，float32，真机 192.168.18.209:38873）：
  | 配置 | pre(med) | run(med) | copy(med) | post(med) | total(med) |
  |---|---|---|---|---|---|
  | 256 输入，优化前（n=14） | 30.9 | 114.6 | 1.5 | 2.2 | 153.6 |
  | 256 输入，pre 优化后（n=588） | 2.8 | 123.1 | 1.6 | 1.3 | **130.6** |
  | 160 输入，pre 优化后（n=12） | 1.2 | 92.5 | 0.6 | 1.6 | 97.0 |
- 优化 1（已采用）：CPU 预处理优化——预计算 letterbox 索引映射（`preMapX/preMapY`，避免逐像素浮点除法），FLOAT32 路径用复用 FloatArray + `asFloatBuffer().put` 批量拷贝（不再逐像素 `putFloat`）。pre 中位数 30.9 → 2.8 ms，total 153.6 → 130.6 ms（-15%），dets 不变（3）。
- 优化 2（已试验，回滚）：192→160 输入重导出（ultralytics ONNX imgsz=160 → onnx2tf → staticize）。run 仅从 ~123 → 92.5 ms，total 130.6 → 97.0 ms（像素数 0.39× 但耗时仅 -26%），说明瓶颈不是纯像素量而是 GPU delegate 固定算子/同步开销；且精度下降（本地验证 t2 图的 Person 从 0.65 降到 <0.4，t1/t3 Car 仍检出）。**因收益小且掉精度，最终保持 256 模型**。
- 剩余瓶颈（如实）：`run` 占 ~91%（123/130 ms），是 GPU delegate 在该设备（MT6762 / PowerVR GE8320）执行 280 节点图的开销；resolution 缩放收益次线性；int8 量化本轮未尝试（需重新导出 + 校准 + 数值一致性验证）。**当前模型/设备组合下未达 <50 ms**。
- warmup 语义：`GPU warmup inference: 2287–9626 ms`（每次进程首次生效时，GPU shader 编译）发生在 AI 开关打开之后、推理线程（"AiInference"，daemon）上，**不阻塞首帧与预览**。实测同一进程时间线：`Cold start: first frame after 2565 ms`（00:29:28.586）→ 打开 AI 后 `model loaded: ... delegate=gpu`（00:29:35.518）→ `GPU warmup inference: 2287 ms`（00:29:35.760）。冷启动口径不受 warmup 污染。
- TFLite GPU delegate 编译缓存：**未启用**（当前 `GpuDelegate()` 默认选项，未配置 serialization/cache 参数），所以每次冷启动后首次启用 AI 都会重新编译（数秒）；如后续要减 warmup 可考虑 delegate 序列化缓存（需要额外平台支持验证）。
- shape_signature 静态化语义边界：`tools/staticize_tflite.py` 清空所有 tensor 的 `shape_signature`（本次 492 个），模型因此**失去输入尺寸动态性声明**；换用不同输入分辨率（或动态 batch）必须重新走 ONNX 导出（`imgsz=N`）→ onnx2tf → 再次 staticize。复现命令：
  ```
  /tmp/yenv/bin/python -c "from ultralytics import YOLO; YOLO('/tmp/thermal_hituav.pt').export(format='onnx', imgsz=256, opset=12)"
  /tmp/yenv/bin/onnx2tf -i /tmp/thermal_hituav.onnx -o /tmp/thermal_hituav_tf
  PYTHONPATH=/tmp/pylibs python3.12 tools/staticize_tflite.py /tmp/thermal_hituav_tf/thermal_hituav_float32.tflite <out.tflite>
  ```
  脚本输出 sha256 `81e7e928...d4318a` 与 `assets/models/yolo.tflite` 一致（可复现）。
- 限速与散热：`minInferenceIntervalMs = 300`（等待后取最新帧，drop-oldest）。**5 分钟连续推理测试**（AI 开，588 次推理，253.6 s）：total 中位数 首 20% 131.8 / 中 20% 129.7 / 末 20% 130.2 ms，**无漂移**；预览维持 23.3–24.4 fps、drop=0。设备当前环境未观察到降频；若在高温环境出现漂移，应按此测试加温度自适应降级（例如按耗时分档提高间隔或临时降回 CPU/降低分辨率）。

### GPU delegate 选项试验（均未采用，结论记录）

在 `InferencePipeline.ensureInterpreter` 的 GPU 分支尝试过 `GpuDelegate.Options()` 的三个选项，真机实测后全部回退为默认 `GpuDelegate()`：
| 选项 | 现象 | 结论 |
|---|---|---|
| `setSerializationParams(cacheDir, token)`（编译缓存） | delegate 初始化挂起：logcat 停在 `Replacing 280/280 node(s) with delegate` 后无进展，25 s+ 无 `Initialized OpenCL-based API`/`model loaded`，cache 目录为空 | **不可用**（本机 MT6762 GPU 驱动），warmup 仍每次 ~2–10 s，无编译缓存 |
| `setInferencePreference(INFERENCE_PREFERENCE_SUSTAINED_SPEED)` | 同样出现初始化挂起 | **不可用** |
| `setPrecisionLossAllowed(true)` | 可运行，但推理变慢：run 129–185 ms（median ~166 ms）vs 默认 ~123 ms | **未采用**（更慢） |
- 因此最终保持默认 `GpuDelegate()`，`ensureInterpreter` 内已留注释记录以上结论。
- 备注：连续压测/多次重装后测得 run 约 135–162 ms（总 143–174 ms），比 5 分钟漂移测试时的中位 123 ms 略高，推测为设备发热状态差异；5 分钟测试内（588 次）本身未见漂移（131.8/129.7/130.2）。

### 专业分析版升级（实时追踪/多测温/报警/趋势/直方图/录像回放/AI 温度融合与跟踪/量程与等温）

- 新增 `analysis/FrameAnalyzer.kt`（MeasurementEngine）：`analyzeFrame`（全帧 max/min/avg + 最高/最低位置 + 中心点温度）、`pointsTemperature`（多点）、`circleStats`（圆形 ROI）、`histogram`（32 箱温度直方图）、`meanExcludingRect`（背景平均用于温差）、`isothermFraction`、`fractionOfTemperature`（温度→归一化窗口比例）。
- 新增 `analysis/AlarmController.kt`：三级报警 `AlarmLevel{NONE,WARNING,ALARM,SUSTAINED}` 状态机（迟滞 hysteresisC=1°C，持续超限 sustainedMs=3000ms）。
- 新增 `analysis/TemperatureTrend.kt`：`TrendBuffer(240)` 环形缓冲；新增 `analysis/Recording.kt`：`ThermalRecorder`/`ThermalRecordingReader`（THREC1 二进制格式：时间戳 + w/h + min/max/center + 原始 Y 平面；回放可重算测温/AI）。
- 新增 `ai/Tracking.kt`：`analyzeDetectionThermal`（检测框 ROI 温度统计 min/max/avg/avg + 与背景温差）、`IouTracker`（同类标签 IoU 贪心跟踪，ID/持续时间/首帧以来温差），修复同帧多检测时 used 数组越界崩溃并加单测。
- 新增开关量程与等温线：`GlPreviewRenderer` 片段着色器增加 `uWin`（线性窗口映射到 LUT，0..1 归一化）与 `uIso`（带内混入青蓝高亮）；`setDisplayWindow(lo,hi)`/`setIsotherm(lo,hi)`，未改变测温数据（仅 LUT 显示映射）。
- `ThermalViewModel` 新增：`summary`（全帧）、`multiPoints`（最多 8 点）、`rois`+`roiResults`（矩形 32x32 / 圆形 r=16）、`linePoints`+`lineResult`、`trend`、`histogram`、`alarmLevel`、`warningC`/`alarmC`（±1°C 调节）、`isRecording`/`recordingFrames`/`lastRecordingFile`、`playbackMode`。
- `ThermalApp` 重写主界面：状态栏（USB/FPS/AI/报警级别；放在预览区下方以规避 AndroidView 顶部覆盖问题）、预览叠加（MAX 红圈 / MIN 蓝圈 / 中心十字 / 多点 / 矩形/圆形 ROI 带 min/max/avg / 线测温 / AI 绿框 + `Person#1 温度 Δ 置信度 时长`）、MAX/MIN/AVG 大字行、工具行（点/多点/矩形/圆/线/清除/°C°F）、阈值行（预警/报警 ±1、量程自动/手动、等温开关及区间调节）、趋势图 + 直方图（Canvas）、底部行（调色板弹窗/AI/录像/报告/历史）；新增录像列表页与回放页（播放/暂停/单帧±/滑块/退出，回放时按帧重算 summary 并提交渲染器）；持续超限时 ToneGenerator 蜂鸣 + 振动（VIBRATE 权限已加）。
- 验证（真机 192.168.18.209:38873）：冷启动首帧 2911 ms；预览 fps 22.6–25.5 / drop=0；矩形 ROI 绘制并显示 `19.3/22.2/19.6°C`（`docs/evidence/v2_roi_rect.png`）；AI 开启显示融合跟踪标签 `Person#1 22.2°C Δ2.8 0.85 15.2s`（`v2_ai_fusion_tracking.png`）；录像 4 s 存 100 帧 / 1878 KB `.threc`，历史列表显示并可回放（1/100 → 播放到 32/100，`v2_playback.png`）；手动量程+等温开启后着色器无错、fps 正常、中心像素出现等温混色（`v2_manual_range_isotherm.png`）；无崩溃。
- 单测：`gradle --no-daemon testDebugUnitTest` → **63 tests, 0 failed**（新增 EngineTest 10、TrackingTest 5；总量 analysis 48 + ai 15）。
- 未做（如实）：图片导入分析、报告历史中心（按日期/设备查询/批量导出 JSON/CSV）、多边形 ROI、AI 温度异常识别（自定义设备/参考温度）；

### UI 美化（暗色专业热像仪风格）

- 主题：`MaterialTheme(darkColorScheme(...))` 暗色方案（背景 #0A0E14、面板 #121821/1A2330、描边 #283548、强调青 #00E5FF/橙 #FF9100/红 #FF5252/绿 #34D399/蓝 #60A5FA）；`MainActivity` 改用 `Theme_DeviceDefault_NoActionBar` 全屏，状态栏/导航栏与背景同色；不在仓库残留实验文件。
- 组件（全部自绘 Box/Text/Canvas，零新增依赖）：`PillButton` 胶囊按钮（active 高亮描边）、`SquareButton` 步进键、`StatusChip` 状态胶囊（圆点+文字）、`StatCard` MAX/MIN/AVG 卡片（左色条+标签+大数值）、`ActionButton` 底部导航（符号图标+标签+选中态）、`PanelBox` 卡片容器；`DrawScope.chip()` 在预览画面绘制圆角半透明标签（LIVE/调色板名/MAX/MIN/ROI/线/AI 融合标签）。
- 布局：圆角预览区（14dp，weight 1f，边框描边）→ 状态胶囊行（USB/fps/AI/报警，报警色随级别变化）→ MAX/MIN/AVG 卡片 → 测温工具胶囊行（点测温/多点/矩形/圆形/线测温/清除/°C·°F，横向滚动）→ 阈值行（预警/报警 ±1、量程自动/手动画、等温关/开及区间步进，横向滚动）→ TREND/HIST 卡片（深色网格、最新值点、圆角柱）→ 底部五键导航（调色板 DropdownMenu 暗色带 ✓ 选中项、AI、录像/停止、报告、历史）。回放控制栏（◀/播放/▶/序号/退出回放 + Slider）与录像记录页（卡片列表、时间/大小、▶ 回放/删除）同主题。
- 真机验证（192.168.18.209:38873）：主界面 `docs/evidence/ui_redesign_main.png`；调色板菜单打开 + 选择 White-Hot → 日志 `palette item clicked: IR_WHITE_HOT`、`palette IR_WHITE_HOT applied in total=14.4 ms`，截图 `ui_redesign_palette.png`；矩形 ROI 绘制且按钮高亮 `ui_redesign_roi.png`；AI 开启状态正常、fps 23.9–24.7、drop=0；录像 76 帧 / 1427 KB 保存成功；录像记录页 `ui_redesign_recordings.png`；回放页 1/76 控制栏/滑块正常 `ui_redesign_playback.png`；无崩溃。

### v1.0.0 正式版发布验证（2026-12-18）

- 版本配置：`app/build.gradle` 增加 `versionCode = 1`、`versionName = '1.0.0'`、`signingConfigs.release`（读取 `signing/keystore.properties`，keystore 不提交）、`buildTypes.release { minifyEnabled false; shrinkResources false }`。
- 构建：`gradle --no-daemon testDebugUnitTest assembleRelease` → BUILD SUCCESSFUL；单测 63 tests / 0 failed；产物 `app/build/outputs/apk/release/app-release.apk`（48,592,732 B）复制为 `dist/ThermalCamera-v1.0.0.apk`。
- 签名/对齐：`apksigner verify --verbose --print-certs` → `Verifies`、`Verified using v2 scheme: true`、证书 `CN=Thermal Camera, OU=Thermal App, O=Thermal, L=Local, ST=Local, C=CN`，SHA-256 `26d165184c832be1a6056862c254cc69f17563988c12f51db9556d5b82e3f646`；`zipalign -c -v 4` → `Verification succesful`。
- badging：`package: name='com.thermal.app' versionCode='1' versionName='1.0.0'`，minSdk 29 / targetSdk 34。
- SHA-256（APK）：`27389c8ea831c3f0d897e4867b9ad636487dbeac1288a55f72f33b46f5b973ac`（`dist/SHA256SUMS.txt`）。
- 真机安装与运行（先 `adb uninstall com.thermal.app` 卸载 debug 版，再 `adb install dist/ThermalCamera-v1.0.0.apk` → Success）：`dumpsys package` 显示 `versionName=1.0.0 versionCode=1`，`run-as` 返回 `package not debuggable`（确认 release 构建）；首次启动出现系统权限审核页（点确认 656,1136）与 USB 授权弹窗“要允许 Thermal Camera 访问 VIDEO DEMO 吗？”（勾选“一律打开”后点确定 582,757）；授权后 `ThermalViewModel: Cold start: first frame after 24458 ms, usbPermissionGranted=true, deviceConnected=true`（该 24.5 s 为等待 USB 弹窗用户确认，不是应用启动耗时）；`GlPreview fps=23.6, recv=24, render=24, drop=0`、`fps=24.0, recv=24, render=24, drop=0`，无崩溃；主界面截图 `docs/evidence/release_v1.0.0_main.png`。
- 资料整理：`README.md` 重写为 v1.0.0 现状；新增 `RELEASE_NOTES.md`（功能/验证/限制/校验和/安装步骤）；`.gitignore` 排除 `build/`、`*/build/`、`.gradle/`、`.kotlin/`、`signing/`、`dist/*.apk`、`local.properties`；git 仓库初始化并打 tag `v1.0.0`。
