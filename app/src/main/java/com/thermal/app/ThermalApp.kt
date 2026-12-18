package com.thermal.app

import android.content.Context
import android.graphics.Paint
import android.graphics.Typeface
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.SystemClock
import android.os.Vibrator
import android.util.Log
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.thermal.ai.AiDetection
import com.thermal.ai.FallbackModelProvider
import com.thermal.ai.InferencePipeline
import com.thermal.ai.IouTracker
import com.thermal.ai.PlaceholderModelProvider
import com.thermal.ai.TrackedDetection
import com.thermal.ai.YoloModelProvider
import com.thermal.analysis.AlarmLevel
import com.thermal.analysis.FrameSummary
import com.thermal.analysis.HistogramResult
import com.thermal.analysis.MeasurementEngine
import com.thermal.analysis.ThermalRecordingReader
import com.thermal.analysis.TrendSample
import com.thermal.analysis.convertForDisplay
import com.thermal.analysis.paletteById
import com.thermal.core.DisplayMode
import com.thermal.core.PaletteId
import com.thermal.core.ThermalFrame
import com.thermal.render.GlPreviewRenderer
import com.thermal.render.renderFrame
import com.thermal.report.ReportInput
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.delay
import kotlin.math.min

private fun conv(t: Float, celsius: Boolean): Float = convertForDisplay(t.toDouble(), celsius).toFloat()

private fun assetExists(ctx: Context, path: String): Boolean =
    runCatching { ctx.assets.open(path).use { }; true }.getOrDefault(false)

private fun readLabels(ctx: Context): List<String> =
    runCatching {
        ctx.assets.open("models/labels.txt").bufferedReader().useLines { lines ->
            lines.map { it.trim() }.filter { it.isNotEmpty() }.toList()
        }
    }.getOrNull() ?: listOf("HOT_SPOT")

// ---------- 主题色 ----------
private val Bg = Color(0xFF0A0E14)
private val Panel = Color(0xFF121821)
private val Panel2 = Color(0xFF1A2330)
private val StrokeC = Color(0xFF283548)
private val TxtMain = Color(0xFFE8EEF6)
private val TxtMuted = Color(0xFF8CA0B6)
private val Cyan = Color(0xFF00E5FF)
private val Orange = Color(0xFFFF9100)
private val RedC = Color(0xFFFF5252)
private val GreenC = Color(0xFF34D399)
private val BlueC = Color(0xFF60A5FA)
private val YellowC = Color(0xFFFFD54F)

private val ThermalScheme = darkColorScheme(
    primary = Cyan,
    onPrimary = Color(0xFF00222A),
    secondary = Orange,
    background = Bg,
    surface = Panel,
    surfaceVariant = Panel2,
    onSurface = TxtMain,
    onSurfaceVariant = TxtMuted,
    outline = StrokeC
)

// ---------- 基础组件 ----------

/** 圆角胶囊按钮；active 时高亮描边。 */
@Composable
private fun PillButton(
    text: String,
    modifier: Modifier = Modifier,
    active: Boolean = false,
    accent: Color = Cyan,
    enabled: Boolean = true,
    onClick: () -> Unit
) {
    val bg = if (active) accent.copy(alpha = 0.18f) else Panel2
    val bd = if (active) accent else StrokeC
    val fg = when {
        !enabled -> TxtMuted.copy(alpha = 0.5f)
        active -> accent
        else -> TxtMain
    }
    Box(
        modifier
            .clip(RoundedCornerShape(50))
            .background(bg)
            .border(1.dp, bd, RoundedCornerShape(50))
            .clickable(enabled = enabled) { onClick() }
            .padding(horizontal = 9.dp, vertical = 5.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(text, color = fg, fontSize = 11.sp, fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium, maxLines = 1)
    }
}

/** 小方块步进按钮（-/+/⏮ 等）。 */
@Composable
private fun SquareButton(
    text: String,
    accent: Color = TxtMuted,
    filled: Boolean = false,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    Box(
        modifier
            .size(26.dp)
            .clip(RoundedCornerShape(8.dp))
            .background(if (filled) accent.copy(alpha = 0.22f) else Panel2)
            .border(1.dp, if (filled) accent else StrokeC, RoundedCornerShape(8.dp))
            .clickable { onClick() },
        contentAlignment = Alignment.Center
    ) {
        Text(text, color = if (filled) accent else TxtMain, fontSize = 11.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
    }
}

/** 顶部状态小胶囊（圆点 + 文字）。 */
@Composable
private fun StatusChip(text: String, dot: Color, fg: Color = TxtMain) {
    Row(
        Modifier
            .clip(RoundedCornerShape(50))
            .background(Panel)
            .border(1.dp, StrokeC, RoundedCornerShape(50))
            .padding(horizontal = 6.dp, vertical = 3.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(Modifier.size(6.dp).clip(CircleShape).background(dot))
        Spacer(Modifier.width(4.dp))
        Text(text, color = fg, fontSize = 10.sp, fontWeight = FontWeight.Medium, maxLines = 1)
    }
}

/** 大号测温卡片（左色条 + 标签 + 数值）。 */
@Composable
private fun StatCard(label: String, value: String, accent: Color, modifier: Modifier = Modifier) {
    Row(
        modifier
            .height(46.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(Panel)
            .border(1.dp, StrokeC, RoundedCornerShape(10.dp)),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(Modifier.width(3.dp).height(26.dp).clip(RoundedCornerShape(2.dp)).background(accent))
        Spacer(Modifier.width(6.dp))
        Column {
            Text(label, color = TxtMuted, fontSize = 9.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 0.5.sp)
            Text(value, color = accent, fontSize = 15.sp, fontWeight = FontWeight.Bold, maxLines = 1)
        }
    }
}

/** 卡片容器。 */
@Composable
private fun PanelBox(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    Box(
        modifier
            .clip(RoundedCornerShape(10.dp))
            .background(Panel)
            .border(1.dp, StrokeC, RoundedCornerShape(10.dp))
    ) { content() }
}

/** 底部操作按钮（图标位用符号文字，标签小字）。 */
@Composable
private fun ActionButton(
    glyph: String,
    label: String,
    modifier: Modifier = Modifier,
    accent: Color = Cyan,
    active: Boolean = false,
    onClick: () -> Unit
) {
    Column(
        modifier
            .height(48.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(if (active) accent.copy(alpha = 0.18f) else Panel)
            .border(1.dp, if (active) accent else StrokeC, RoundedCornerShape(12.dp))
            .clickable { onClick() },
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Text(glyph, color = accent, fontSize = 15.sp, fontWeight = FontWeight.Bold, lineHeight = 16.sp)
        Text(label, color = if (active) accent else TxtMain, fontSize = 9.sp, fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal, lineHeight = 11.sp, maxLines = 1)
    }
}

// ---------- 预览叠加层绘制 ----------

private fun DrawScope.chip(text: String, x: Float, y: Float, fg: Int, bg: Int, textSize: Float = 22f, paint: Paint) {
    paint.textSize = textSize
    paint.color = fg
    val tw = paint.measureText(text)
    val pad = textSize * 0.35f
    val w = tw + pad * 2
    val h = textSize + pad * 1.3f
    val px = x.coerceIn(2f, (size.width - w - 2f).coerceAtLeast(2f))
    val py = (y - h + 6f).coerceIn(2f, (size.height - h - 2f).coerceAtLeast(2f))
    drawRoundRect(color = Color(bg), topLeft = Offset(px, py), size = Size(w, h), cornerRadius = CornerRadius(h / 2f))
    drawContext.canvas.nativeCanvas.drawText(text, px + pad, py + h - pad * 0.9f, paint)
}

@Composable
fun ThermalApp(thermal: ThermalViewModel, paletteVm: PaletteViewModel, reportVm: ReportViewModel) {
    val context = LocalContext.current
    val celsius = thermal.useCelsius
    val unit = if (celsius) "°C" else "°F"
    var boxSize by remember { mutableStateOf(IntSize.Zero) }

    val selectedPaletteId = paletteVm.selectedPaletteId
    val renderer = remember { GlPreviewRenderer(initialPalette = selectedPaletteId) }
    val viewRef = remember { mutableStateOf<GlPreviewView?>(null) }
    val aiPipeline = remember {
        val appCtx = context.applicationContext
        val provider = FallbackModelProvider(
            YoloModelProvider(
                labels = readLabels(appCtx),
                assetPath = "models/yolo.tflite",
                inputSize = 640,
                exists = { p -> assetExists(appCtx, p) }
            ),
            PlaceholderModelProvider()
        )
        InferencePipeline(appCtx, provider)
    }
    var aiDetections by remember { mutableStateOf<List<AiDetection>>(emptyList()) }
    var tracked by remember { mutableStateOf<List<TrackedDetection>>(emptyList()) }
    val tracker = remember { IouTracker() }

    // ---- screens: main / recordings / playback ----
    var screen by remember { mutableStateOf("main") }
    var playbackFrames by remember { mutableStateOf<List<ThermalFrame>>(emptyList()) }
    var playbackIndex by remember { mutableStateOf(0) }
    var playbackPlaying by remember { mutableStateOf(false) }

    // ---- display range / isotherm ----
    var manualRange by remember { mutableStateOf(false) }
    var manualLo by remember { mutableStateOf(20f) }
    var manualHi by remember { mutableStateOf(80f) }
    var isoOn by remember { mutableStateOf(false) }
    var isoLo by remember { mutableStateOf(30f) }
    var isoHi by remember { mutableStateOf(45f) }
    var paletteMenuOpen by remember { mutableStateOf(false) }

    // ---- alarm sound / vibration ----
    val tone = remember { ToneGenerator(AudioManager.STREAM_ALARM, 80) }
    val vibrator = remember { context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator }
    var lastAlertMs by remember { mutableStateOf(0L) }
    DisposableEffect(Unit) {
        onDispose {
            runCatching { tone.release() }
            thermal.frameSink = null
            aiPipeline.close()
        }
    }
    LaunchedEffect(thermal.alarmLevel) {
        if (thermal.alarmLevel == AlarmLevel.SUSTAINED) {
            val now = SystemClock.uptimeMillis()
            if (now - lastAlertMs > 3000) {
                lastAlertMs = now
                runCatching { tone.startTone(ToneGenerator.TONE_CDMA_ALERT_CALL_GUARD, 400) }
                runCatching { vibrator?.vibrate(400) }
                Log.i("ThermalApp", "alarm sustained: max=${thermal.summary?.maxT}")
            }
        }
    }

    LaunchedEffect(Unit) {
        thermal.frameSink = { f ->
            if (!thermal.playbackMode) {
                viewRef.value?.submitFrame(f)
                if (thermal.aiEnabled) aiPipeline.submit(f)
            }
        }
    }
    LaunchedEffect(thermal.aiEnabled) {
        if (thermal.aiEnabled) {
            aiPipeline.start()
            while (true) {
                val dets = aiPipeline.latest
                aiDetections = dets
                val f = thermal.frame
                if (f != null) {
                    tracked = tracker.update(dets, f, SystemClock.uptimeMillis())
                } else {
                    tracked = emptyList()
                }
                delay(150)
            }
        } else {
            aiDetections = emptyList()
            tracked = emptyList()
            tracker.reset()
        }
    }
    LaunchedEffect(selectedPaletteId) {
        viewRef.value?.setPalette(selectedPaletteId)
    }

    // 显示量程 / 等温区间（以当前帧 min/max 的线性比例映射到 Y 归一化 0..1）
    val frame = if (thermal.playbackMode) playbackFrames.getOrNull(playbackIndex) else thermal.frame
    val fMin = frame?.minTemp?.takeIf { !it.isNaN() }?.toDouble()
    val fMax = frame?.maxTemp?.takeIf { !it.isNaN() }?.toDouble()
    val frac: (Float) -> Float = { t ->
        if (fMin != null && fMax != null && fMax > fMin) ((t - fMin) / (fMax - fMin)).toFloat().coerceIn(0f, 1f) else 0f
    }
    val winLoF = if (manualRange) frac(manualLo) else 0f
    val winHiF = if (manualRange) frac(manualHi) else 0f
    val isoLoF = if (isoOn) frac(isoLo) else 0f
    val isoHiF = if (isoOn) frac(isoHi) else 0f
    LaunchedEffect(winLoF, winHiF) { renderer.setDisplayWindow(winLoF, winHiF) }
    LaunchedEffect(isoLoF, isoHiF) { renderer.setIsotherm(isoLoF, isoHiF) }

    // 回放：提交当前回放帧
    LaunchedEffect(playbackIndex, playbackFrames) {
        if (thermal.playbackMode) {
            playbackFrames.getOrNull(playbackIndex)?.let { viewRef.value?.submitFrame(it) }
        }
    }
    LaunchedEffect(playbackPlaying, playbackIndex) {
        if (playbackPlaying && thermal.playbackMode) {
            if (playbackIndex < playbackFrames.lastIndex) {
                delay(40)
                playbackIndex++
            } else {
                playbackPlaying = false
            }
        }
    }

    MaterialTheme(colorScheme = ThermalScheme) {
        Box(Modifier.fillMaxSize().background(Bg)) {
            if (screen == "recordings") {
                RecordingsScreen(
                    context = context,
                    onBack = { screen = "main" },
                    onPlay = { frames ->
                        if (frames.isNotEmpty()) {
                            playbackFrames = frames
                            playbackIndex = 0
                            playbackPlaying = false
                            thermal.playbackMode = true
                            screen = "playback"
                        }
                    }
                )
                return@Box
            }

            val playbackSummary = remember(frame) { frame?.let { MeasurementEngine.analyzeFrame(it) } }
            val summary: FrameSummary? = if (thermal.playbackMode) playbackSummary else thermal.summary

            Column(Modifier.fillMaxSize()) {
                // ============ 预览 + 叠加层 ============
                Box(
                    Modifier
                        .fillMaxWidth()
                        .weight(1f)
                        .padding(start = 6.dp, end = 6.dp, top = 6.dp, bottom = 2.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .background(Color(0xFF05070A))
                        .border(1.dp, StrokeC, RoundedCornerShape(14.dp))
                        .onSizeChanged { boxSize = it }
                        .focusProperties { canFocus = false }
                        .pointerInput(thermal.toolMode, thermal.playbackMode) {
                            detectTapGestures { off ->
                                if (thermal.playbackMode) return@detectTapGestures
                                val f = thermal.frame ?: return@detectTapGestures
                                val cw = boxSize.width.toFloat()
                                val ch = boxSize.height.toFloat()
                                if (cw <= 0f || ch <= 0f) return@detectTapGestures
                                val s = min(cw / f.width, ch / f.height)
                                val offX = (cw - f.width * s) / 2f
                                val offY = (ch - f.height * s) / 2f
                                val ix = ((off.x - offX) / s).toInt()
                                val iy = ((off.y - offY) / s).toInt()
                                thermal.handleTap(ix, iy)
                            }
                        }
                ) {
                    AndroidView(
                        factory = { ctx ->
                            GlPreviewView(ctx, renderer).also { v ->
                                viewRef.value = v
                                v.setPalette(selectedPaletteId)
                                thermal.frame?.let { f -> v.submitFrame(f) }
                            }
                        },
                        modifier = Modifier.fillMaxSize().aspectRatio(240f / 320f)
                    )
                    Canvas(Modifier.fillMaxSize()) {
                        val labelPaint = Paint().apply {
                            isAntiAlias = true
                            typeface = Typeface.DEFAULT_BOLD
                            setShadowLayer(3f, 1f, 1f, android.graphics.Color.BLACK)
                        }
                        // 左上角 LIVE / 右上角调色板名
                        val liveFg = android.graphics.Color.rgb(255, 82, 82)
                        chip(if (thermal.playbackMode) "▶ 回放" else "● LIVE", 10f, 40f, liveFg, 0xB3000000.toInt(), 20f, labelPaint)
                        val palName = paletteVm.selectedPalette.name
                        labelPaint.textSize = 20f
                        val palW = labelPaint.measureText(palName)
                        chip(palName, size.width - palW - 26f, 40f, android.graphics.Color.WHITE, 0xB3000000.toInt(), 20f, labelPaint)

                        if (frame == null) {
                            labelPaint.color = android.graphics.Color.rgb(140, 160, 182)
                            labelPaint.textSize = 24f
                            drawContext.canvas.nativeCanvas.drawText(
                                "正在连接热成像设备…",
                                size.width / 2f - labelPaint.measureText("正在连接热成像设备…") / 2f,
                                size.height / 2f,
                                labelPaint
                            )
                        } else {
                            val fw = frame.width.toFloat()
                            val fh = frame.height.toFloat()
                            val s = min(size.width / fw, size.height / fh)
                            val offX = (size.width - fw * s) / 2f
                            val offY = (size.height - fh * s) / 2f

                            // MAX / MIN / 中心
                            summary?.let { sm ->
                                val mx = offX + (sm.maxPoint.x + 0.5f) * s
                                val my = offY + (sm.maxPoint.y + 0.5f) * s
                                drawCircle(Color.Red, 13f, Offset(mx, my), style = Stroke(3f))
                                drawLine(Color.Red, Offset(mx - 18f, my), Offset(mx + 18f, my), 2f)
                                drawLine(Color.Red, Offset(mx, my - 18f), Offset(mx, my + 18f), 2f)
                                chip(String.format(Locale.US, "MAX %.1f%s", conv(sm.maxT.toFloat(), celsius), unit),
                                    mx + 16f, my - 2f, android.graphics.Color.WHITE, 0xCC8B0000.toInt(), 21f, labelPaint)

                                val nx = offX + (sm.minPoint.x + 0.5f) * s
                                val ny = offY + (sm.minPoint.y + 0.5f) * s
                                drawCircle(Color(0xFF29B6F6), 11f, Offset(nx, ny), style = Stroke(3f))
                                chip(String.format(Locale.US, "MIN %.1f%s", conv(sm.minT.toFloat(), celsius), unit),
                                    nx + 14f, ny + 24f, android.graphics.Color.WHITE, 0xCC0D47A1.toInt(), 20f, labelPaint)

                                val cx = offX + (sm.centerX + 0.5f) * s
                                val cy = offY + (sm.centerY + 0.5f) * s
                                drawLine(Color.White, Offset(cx - 11f, cy), Offset(cx + 11f, cy), 2f)
                                drawLine(Color.White, Offset(cx, cy - 11f), Offset(cx, cy + 11f), 2f)
                                drawCircle(Color.White, 2.5f, Offset(cx, cy))
                            }

                            // 单点 / 多点
                            thermal.point?.let { pt ->
                                val cx = offX + (pt.x + 0.5f) * s
                                val cy = offY + (pt.y + 0.5f) * s
                                drawCircle(YellowC, 12f, Offset(cx, cy), style = Stroke(3f))
                                chip(String.format(Locale.US, "P %.1f%s", conv((pt.temperature ?: Double.NaN).toFloat(), celsius), unit),
                                    cx + 14f, cy - 2f, android.graphics.Color.BLACK, 0xE6FFD54F.toInt(), 20f, labelPaint)
                            }
                            thermal.multiPoints.forEachIndexed { idx, pt ->
                                val cx = offX + (pt.x + 0.5f) * s
                                val cy = offY + (pt.y + 0.5f) * s
                                drawCircle(YellowC, 7f, Offset(cx, cy), style = Stroke(2f))
                                chip(String.format(Locale.US, "#%d %.1f%s", idx + 1, conv((pt.temperature ?: Double.NaN).toFloat(), celsius), unit),
                                    cx + 9f, cy, android.graphics.Color.BLACK, 0xE6FFD54F.toInt(), 18f, labelPaint)
                            }

                            // ROI（矩形 / 圆）
                            for (r in thermal.roiResults) {
                                val sp = r.spec
                                val cx = offX + sp.cx * s
                                val cy = offY + sp.cy * s
                                if (sp.kind == "CIRCLE") {
                                    drawCircle(Cyan, (sp.w / 2f) * s, Offset(cx, cy), style = Stroke(2.5f))
                                } else {
                                    drawRect(
                                        color = Cyan,
                                        topLeft = Offset(cx - sp.w / 2f * s, cy - sp.h / 2f * s),
                                        size = Size(sp.w * s, sp.h * s),
                                        style = Stroke(2.5f)
                                    )
                                }
                                chip(
                                    String.format(Locale.US, "%.1f / %.1f / %.1f %s",
                                        conv((r.minT ?: Double.NaN).toFloat(), celsius),
                                        conv((r.maxT ?: Double.NaN).toFloat(), celsius),
                                        conv((r.avgT ?: Double.NaN).toFloat(), celsius), unit),
                                    cx + 8f, cy - 4f, android.graphics.Color.BLACK, 0xD900BCD4.toInt(), 19f, labelPaint
                                )
                            }

                            // 线测温
                            thermal.linePoints?.let { (a, b) ->
                                val ax = offX + (a.first + 0.5f) * s
                                val ay = offY + (a.second + 0.5f) * s
                                val bx = offX + (b.first + 0.5f) * s
                                val by = offY + (b.second + 0.5f) * s
                                drawLine(Orange, Offset(ax, ay), Offset(bx, by), 3f)
                                drawCircle(Orange, 5f, Offset(ax, ay))
                                drawCircle(Orange, 5f, Offset(bx, by))
                                thermal.lineResult?.let { lr ->
                                    chip(
                                        String.format(Locale.US, "%.1f / %.1f / %.1f %s",
                                            conv((lr.minT ?: Double.NaN).toFloat(), celsius),
                                            conv((lr.maxT ?: Double.NaN).toFloat(), celsius),
                                            conv((lr.avgT ?: Double.NaN).toFloat(), celsius), unit),
                                        min(ax, bx) + 6f, min(ay, by), android.graphics.Color.BLACK, 0xE6FF9100.toInt(), 19f, labelPaint
                                    )
                                }
                            }

                            // AI（检测框 + 温度融合 + 跟踪 ID）
                            if (thermal.aiEnabled) {
                                for (t in tracked) {
                                    val l = offX + t.left * s
                                    val tp = offY + t.top * s
                                    drawRect(GreenC, Offset(l, tp), Size(t.width * s, t.height * s), style = Stroke(3.5f))
                                    val th = t.thermal
                                    val text = if (th != null) {
                                        String.format(Locale.US, "%s#%d %.1f%s  Δ%.1f  %.2f  %.1fs",
                                            t.label, t.id, conv(th.maxT.toFloat(), celsius), unit,
                                            conv(th.deltaVsBackground.toFloat(), celsius), t.confidence, t.durationMs / 1000.0)
                                    } else {
                                        String.format(Locale.US, "%s#%d %.2f", t.label, t.id, t.confidence)
                                    }
                                    chip(text, l, tp + 2f, android.graphics.Color.BLACK, 0xE634D399.toInt(), 18f, labelPaint)
                                }
                            }
                        }
                    }
                }

                // ============ 状态条 ============
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    StatusChip(
                        if (thermal.isUsbConnected) "USB 已连接" else "USB 未连接",
                        if (thermal.isUsbConnected) GreenC else RedC,
                        if (thermal.isUsbConnected) TxtMain else RedC
                    )
                    Spacer(Modifier.width(6.dp))
                    StatusChip(String.format(Locale.US, "%.1f fps", thermal.fps), if (thermal.fps >= 20) GreenC else YellowC)
                    Spacer(Modifier.width(6.dp))
                    StatusChip(if (thermal.aiEnabled) "AI 开" else "AI 关", if (thermal.aiEnabled) Cyan else TxtMuted)
                    Spacer(Modifier.weight(1f))
                    val alarmText = when (thermal.alarmLevel) {
                        AlarmLevel.NONE -> "报警 正常"
                        AlarmLevel.WARNING -> "报警 预警"
                        AlarmLevel.ALARM -> "报警 超限"
                        AlarmLevel.SUSTAINED -> "报警 持续超限!"
                    }
                    val alarmColor = when (thermal.alarmLevel) {
                        AlarmLevel.NONE -> GreenC
                        AlarmLevel.WARNING -> YellowC
                        else -> RedC
                    }
                    StatusChip(alarmText, alarmColor, if (thermal.alarmLevel == AlarmLevel.NONE) TxtMain else alarmColor)
                }

                // ============ MAX / MIN / AVG 卡片 ============
                Row(Modifier.fillMaxWidth().padding(horizontal = 6.dp), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                    val s = summary
                    StatCard("MAX", String.format(Locale.US, "%.1f%s", conv((s?.maxT ?: Double.NaN).toFloat(), celsius), unit), RedC, Modifier.weight(1f))
                    StatCard("MIN", String.format(Locale.US, "%.1f%s", conv((s?.minT ?: Double.NaN).toFloat(), celsius), unit), BlueC, Modifier.weight(1f))
                    StatCard("AVG", String.format(Locale.US, "%.1f%s", conv((s?.avgT ?: Double.NaN).toFloat(), celsius), unit), GreenC, Modifier.weight(1f))
                }
                Spacer(Modifier.height(4.dp))

                if (thermal.playbackMode) {
                    // ============ 回放控制 ============
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        SquareButton("◀", accent = Cyan, filled = true) {
                            playbackIndex = (playbackIndex - 1).coerceAtLeast(0)
                        }
                        Spacer(Modifier.width(6.dp))
                        PillButton(if (playbackPlaying) "⏸ 暂停" else "▶ 播放", active = true, accent = Cyan) {
                            playbackPlaying = !playbackPlaying
                        }
                        Spacer(Modifier.width(6.dp))
                        SquareButton("▶", accent = Cyan, filled = true) {
                            playbackIndex = (playbackIndex + 1).coerceAtMost(playbackFrames.lastIndex.coerceAtLeast(0))
                        }
                        Spacer(Modifier.width(8.dp))
                        Text(
                            "${playbackIndex + 1}/${playbackFrames.size}",
                            color = TxtMuted, fontSize = 11.sp, fontWeight = FontWeight.Medium
                        )
                        Spacer(Modifier.weight(1f))
                        PillButton("退出回放", accent = RedC) {
                            thermal.playbackMode = false
                            playbackPlaying = false
                            screen = "main"
                            thermal.frame?.let { viewRef.value?.submitFrame(it) }
                        }
                    }
                    Slider(
                        value = playbackIndex.toFloat(),
                        onValueChange = { playbackIndex = it.toInt().coerceIn(0, playbackFrames.lastIndex.coerceAtLeast(0)) },
                        valueRange = 0f..playbackFrames.lastIndex.coerceAtLeast(1).toFloat(),
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp).height(28.dp)
                    )
                } else {
                    // ============ 测温工具 ============
                    Row(
                        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp)
                    ) {
                        for ((tm, name) in listOf(
                            ToolMode.POINT to "点测温", ToolMode.MULTI_POINT to "多点",
                            ToolMode.RECT to "矩形", ToolMode.CIRCLE to "圆形", ToolMode.LINE to "线测温"
                        )) {
                            PillButton(name, active = thermal.toolMode == tm) { thermal.toolMode = tm }
                        }
                        PillButton("清除", accent = RedC) { thermal.clearMeasurements() }
                        PillButton(if (celsius) "°C" else "°F", accent = Orange) { thermal.toggleUnit() }
                    }
                    Spacer(Modifier.height(4.dp))

                    // ============ 阈值 / 量程 / 等温 ============
                    Row(
                        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(3.dp)
                    ) {
                        Text("预警", color = TxtMuted, fontSize = 10.sp)
                        SquareButton("-") { thermal.setWarningThreshold(thermal.warningC - 1.0) }
                        Text(String.format(Locale.US, "%.0f°", thermal.warningC), color = YellowC, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                        SquareButton("+") { thermal.setWarningThreshold(thermal.warningC + 1.0) }
                        Spacer(Modifier.width(4.dp))
                        Text("报警", color = TxtMuted, fontSize = 10.sp)
                        SquareButton("-") { thermal.setAlarmThreshold(thermal.alarmC - 1.0) }
                        Text(String.format(Locale.US, "%.0f°", thermal.alarmC), color = RedC, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                        SquareButton("+") { thermal.setAlarmThreshold(thermal.alarmC + 1.0) }
                        Spacer(Modifier.width(6.dp))
                        PillButton(if (manualRange) "量程 手动" else "量程 自动", active = manualRange, accent = Orange) {
                            manualRange = !manualRange
                        }
                        if (manualRange) {
                            SquareButton("L-") { manualLo = (manualLo - 5f).coerceAtLeast(-20f) }
                            Text(String.format(Locale.US, "%.0f", manualLo), color = Orange, fontSize = 10.sp)
                            SquareButton("L+") { manualLo = (manualLo + 5f).coerceAtMost(manualHi - 5f) }
                            SquareButton("H-") { manualHi = (manualHi - 5f).coerceAtLeast(manualLo + 5f) }
                            Text(String.format(Locale.US, "%.0f", manualHi), color = Orange, fontSize = 10.sp)
                            SquareButton("H+") { manualHi = (manualHi + 5f).coerceAtMost(200f) }
                        }
                        Spacer(Modifier.width(4.dp))
                        PillButton(if (isoOn) "等温 开" else "等温 关", active = isoOn, accent = Cyan) { isoOn = !isoOn }
                        if (isoOn) {
                            SquareButton("I-") { isoLo = (isoLo - 5f).coerceAtLeast(-20f) }
                            Text(String.format(Locale.US, "%.0f", isoLo), color = Cyan, fontSize = 10.sp)
                            SquareButton("I+") { isoLo = (isoLo + 5f).coerceAtMost(isoHi - 2f) }
                            SquareButton("i-") { isoHi = (isoHi - 2f).coerceAtLeast(isoLo + 2f) }
                            Text(String.format(Locale.US, "%.0f", isoHi), color = Cyan, fontSize = 10.sp)
                            SquareButton("i+") { isoHi = (isoHi + 5f).coerceAtMost(200f) }
                        }
                    }
                    Spacer(Modifier.height(4.dp))

                    // ============ 趋势 + 直方图 ============
                    Row(Modifier.fillMaxWidth().height(56.dp).padding(horizontal = 6.dp), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                        PanelBox(Modifier.weight(1.3f).fillMaxSize()) {
                            TrendChart(thermal.trend, celsius, Modifier.fillMaxSize())
                        }
                        PanelBox(Modifier.weight(1f).fillMaxSize()) {
                            HistogramChart(thermal.histogram, Modifier.fillMaxSize())
                        }
                    }
                    Spacer(Modifier.height(4.dp))
                }

                // ============ 底部操作栏 ============
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 6.dp).padding(bottom = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    Box(Modifier.weight(1f)) {
                        ActionButton("◈", "调色板", Modifier.fillMaxWidth(), accent = Cyan) { paletteMenuOpen = true }
                        DropdownMenu(expanded = paletteMenuOpen, onDismissRequest = { paletteMenuOpen = false }) {
                            paletteVm.palettes.forEach { p ->
                                DropdownMenuItem(
                                    text = {
                                        Text(
                                            (if (p.id == paletteVm.selectedPaletteId) "✓  " else "     ") + p.name,
                                            color = if (p.id == paletteVm.selectedPaletteId) Cyan else TxtMain,
                                            fontSize = 13.sp
                                        )
                                    },
                                    onClick = {
                                        Log.i("ThermalApp", "palette item clicked: ${p.id}")
                                        paletteVm.selectPalette(p.id)
                                        paletteMenuOpen = false
                                    }
                                )
                            }
                        }
                    }
                    ActionButton(
                        "✦", if (thermal.aiEnabled) "AI 开" else "AI 关",
                        Modifier.weight(1f),
                        accent = if (thermal.aiEnabled) Cyan else TxtMuted,
                        active = thermal.aiEnabled
                    ) { thermal.toggleAi() }
                    ActionButton(
                        if (thermal.isRecording) "■" else "●",
                        if (thermal.isRecording) "停止 ${thermal.recordingFrames}" else "录像",
                        Modifier.weight(1f),
                        accent = if (thermal.isRecording) RedC else Orange,
                        active = thermal.isRecording
                    ) { thermal.toggleRecording(context) }
                    ActionButton("▤", "报告", Modifier.weight(1f), accent = GreenC) {
                        val f = frame
                        val images = if (f != null) listOf(
                            PaletteId.IR_IRONBOW, PaletteId.IR_RAINBOW, PaletteId.IR_WHITE_HOT,
                            PaletteId.IR_BLACK_HOT, PaletteId.IR_LAVA
                        ).mapNotNull { id -> paletteById(id)?.let { p -> renderFrame(f, p, DisplayMode.THERMAL) } } else emptyList()
                        val measurements = mutableListOf<String>()
                        if (f != null) {
                            measurements += String.format(Locale.US, "max=%.1f°C", f.maxTemp)
                            measurements += String.format(Locale.US, "min=%.1f°C", f.minTemp)
                            measurements += String.format(Locale.US, "center=%.1f°C", f.centerTemp)
                        }
                        summary?.let { sm ->
                            measurements += String.format(Locale.US, "avg=%.1f°C max@(%d,%d) min@(%d,%d)",
                                sm.avgT, sm.maxPoint.x, sm.maxPoint.y, sm.minPoint.x, sm.minPoint.y)
                        }
                        thermal.point?.let { p ->
                            measurements += String.format(Locale.US, "point(%d,%d)=%.1f°C", p.x, p.y, (p.temperature ?: Double.NaN).toFloat())
                        }
                        thermal.multiPoints.forEachIndexed { idx, p ->
                            measurements += String.format(Locale.US, "multi#%d(%d,%d)=%.1f°C", idx + 1, p.x, p.y, (p.temperature ?: Double.NaN).toFloat())
                        }
                        thermal.roiResults.forEach { r ->
                            measurements += String.format(Locale.US, "ROI %s(%d,%d %dx%d) min=%.1f max=%.1f avg=%.1f°C",
                                r.spec.kind, r.spec.cx, r.spec.cy, r.spec.w, r.spec.h,
                                (r.minT ?: Double.NaN).toFloat(), (r.maxT ?: Double.NaN).toFloat(), (r.avgT ?: Double.NaN).toFloat())
                        }
                        thermal.lineResult?.let { lr ->
                            measurements += String.format(Locale.US, "line min=%.1f max=%.1f avg=%.1f°C",
                                (lr.minT ?: Double.NaN).toFloat(), (lr.maxT ?: Double.NaN).toFloat(), (lr.avgT ?: Double.NaN).toFloat())
                        }
                        if (thermal.aiEnabled) {
                            for (t in tracked) {
                                val th = t.thermal
                                measurements += if (th != null) String.format(Locale.US,
                                    "AI %s#%d @(%d,%d) conf=%.2f max=%.1f avg=%.1f min=%.1f Δbg=%.1f dur=%.1fs",
                                    t.label, t.id, t.left, t.top, t.confidence, th.maxT, th.avgT, th.minT, th.deltaVsBackground, t.durationMs / 1000.0)
                                else String.format(Locale.US, "AI %s#%d @(%d,%d) conf=%.2f", t.label, t.id, t.left, t.top, t.confidence)
                            }
                        }
                        val anomalies = if (thermal.alarmLevel != AlarmLevel.NONE) listOf(
                            String.format(Locale.US, "alarm level=%s max %.1f°C warning=%.1f alarm=%.1f", thermal.alarmLevel.name, summary?.maxT ?: 0.0, thermal.warningC, thermal.alarmC)
                        ) else listOf("none")
                        reportVm.generate(context, ReportInput(images, measurements, anomalies))
                    }
                    ActionButton("◷", "历史", Modifier.weight(1f), accent = YellowC) { screen = "recordings" }
                }
            }
        }
    }
}

// ---------- 图表 ----------

@Composable
private fun TrendChart(trend: List<TrendSample>, celsius: Boolean, modifier: Modifier) {
    Canvas(modifier) {
        val left = 6f
        val top = 14f
        val bottom = 4f
        val right = 4f
        val w = size.width - left - right
        val h = size.height - top - bottom
        if (w <= 0f || h <= 0f) return@Canvas
        // 网格
        for (i in 1..2) {
            val y = top + h * i / 3f
            drawLine(color = StrokeC.copy(alpha = 0.5f), start = Offset(left, y), end = Offset(left + w, y), strokeWidth = 1f)
        }
        val p = Paint().apply { isAntiAlias = true; textSize = 15f; color = android.graphics.Color.rgb(140, 160, 182); typeface = Typeface.DEFAULT_BOLD }
        drawContext.canvas.nativeCanvas.drawText("TREND", left + 2f, 12f, p)
        if (trend.size < 2) return@Canvas
        val maxV = trend.maxOf { it.maxT }
        val minV = trend.minOf { it.minT }
        val span = (maxV - minV).let { if (it <= 1e-6) 1.0 else it }
        fun px(i: Int) = left + i.toFloat() / (trend.size - 1).coerceAtLeast(1) * w
        fun py(v: Double) = top + (h - ((v - minV) / span * h).toFloat()).coerceIn(0f, h)
        for (i in 1 until trend.size) {
            val a = trend[i - 1]
            val b = trend[i]
            drawLine(GreenC.copy(alpha = 0.8f), Offset(px(i - 1), py(a.avgT)), Offset(px(i), py(b.avgT)), 1.6f)
            drawLine(RedC, Offset(px(i - 1), py(a.maxT)), Offset(px(i), py(b.maxT)), 1.8f)
            drawLine(BlueC, Offset(px(i - 1), py(a.minT)), Offset(px(i), py(b.minT)), 1.8f)
        }
        // 最新值点
        val last = trend.last()
        drawCircle(RedC, 3f, Offset(px(trend.size - 1), py(last.maxT)))
    }
}

@Composable
private fun HistogramChart(hist: HistogramResult?, modifier: Modifier) {
    Canvas(modifier) {
        val top = 14f
        val bottom = 4f
        val h = size.height - top - bottom
        val p = Paint().apply { isAntiAlias = true; textSize = 15f; color = android.graphics.Color.rgb(140, 160, 182); typeface = Typeface.DEFAULT_BOLD }
        drawContext.canvas.nativeCanvas.drawText("HIST", 6f, 12f, p)
        if (hist == null || hist.counts.isEmpty() || h <= 0f) return@Canvas
        val maxC = (hist.counts.maxOrNull() ?: 1).coerceAtLeast(1)
        val n = hist.counts.size
        val bw = (size.width - 8f) / n
        for (i in 0 until n) {
            val bh = (hist.counts[i].toFloat() / maxC * h).coerceAtLeast(1f)
            drawRoundRect(
                color = Orange.copy(alpha = 0.85f),
                topLeft = Offset(4f + i * bw + 0.8f, top + h - bh),
                size = Size((bw - 1.6f).coerceAtLeast(1f), bh),
                cornerRadius = CornerRadius(1.5f)
            )
        }
    }
}

// ---------- 录像列表 ----------

@Composable
private fun RecordingsScreen(context: Context, onBack: () -> Unit, onPlay: (List<ThermalFrame>) -> Unit) {
    val dir = File(context.filesDir, "recordings")
    var version by remember { mutableStateOf(0) }
    val files = remember(version) {
        dir.listFiles { f -> f.name.endsWith(".threc") }?.sortedByDescending { it.lastModified() } ?: emptyList()
    }
    Column(Modifier.fillMaxSize().background(Bg).padding(10.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            PillButton("← 返回", accent = Cyan) { onBack() }
            Spacer(Modifier.width(10.dp))
            Column {
                Text("录像记录", color = TxtMain, fontSize = 16.sp, fontWeight = FontWeight.Bold)
                Text("共 ${files.size} 条 · 可回放并重算测温", color = TxtMuted, fontSize = 10.sp)
            }
        }
        Spacer(Modifier.height(10.dp))
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            for (f in files) {
                PanelBox(Modifier.fillMaxWidth()) {
                    Row(Modifier.fillMaxWidth().padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(f.name.removeSuffix(".threc"), color = TxtMain, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
                            Spacer(Modifier.height(2.dp))
                            val ts = remember(f) { SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date(f.lastModified())) }
                            Text("$ts  ·  ${f.length() / 1024} KB", color = TxtMuted, fontSize = 10.sp)
                        }
                        PillButton("▶ 回放", active = true, accent = Cyan) {
                            val frames = runCatching { ThermalRecordingReader(f).use { it.readAll() } }.getOrNull()
                            if (frames != null && frames.isNotEmpty()) onPlay(frames)
                        }
                        Spacer(Modifier.width(6.dp))
                        PillButton("删除", accent = RedC) {
                            f.delete()
                            version++
                        }
                    }
                }
            }
            if (files.isEmpty()) {
                Box(Modifier.fillMaxWidth().padding(top = 60.dp), contentAlignment = Alignment.Center) {
                    Text("暂无录像\n返回主界面点击「录像」开始录制", color = TxtMuted, fontSize = 12.sp, textAlign = TextAlign.Center, lineHeight = 18.sp)
                }
            }
        }
    }
}
