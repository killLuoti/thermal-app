package com.thermal.app

import android.content.Context
import android.hardware.usb.UsbManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import com.thermal.analysis.AlarmLevel
import com.thermal.analysis.AlarmStateMachine
import com.thermal.analysis.FrameSummary
import com.thermal.analysis.HistogramResult
import com.thermal.analysis.LineResult
import com.thermal.analysis.MeasurementEngine
import com.thermal.analysis.PointResult
import com.thermal.analysis.RegionResult
import com.thermal.analysis.ThermalRecorder
import com.thermal.analysis.TrendBuffer
import com.thermal.analysis.TrendSample
import com.thermal.analysis.lineStats
import com.thermal.analysis.pointTemperature
import com.thermal.analysis.regionStats
import com.thermal.core.DisplayMode
import com.thermal.core.ThermalFrame
import com.thermal.hardware.SoftwareFrameSource
import com.thermal.hardware.VendorSdkSource
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

enum class ToolMode { POINT, MULTI_POINT, RECT, CIRCLE, LINE, NONE }

/** ROI 规格：cx/cy 中心像素；w/h 为 ROI 宽度/高度（圆形时 r = w/2）。 */
data class RoiSpec(val id: Int, val kind: String, val cx: Int, val cy: Int, val w: Int, val h: Int)

data class RoiResultView(
    val spec: RoiSpec,
    val minT: Double?,
    val maxT: Double?,
    val avgT: Double?,
    val maxX: Int?,
    val maxY: Int?
)

class ThermalViewModel : ViewModel() {
    private val source = VendorSdkSource()
    private var fallback: SoftwareFrameSource? = null
    private val mainHandler = Handler(Looper.getMainLooper())

    var frame by mutableStateOf<ThermalFrame?>(null)
        private set
    var mode by mutableStateOf(DisplayMode.THERMAL)
        private set

    /** frameSink: 预览帧投递回调（UI 侧注入，如 GlPreviewView 的 frameSink 接线） */
    var frameSink: ((ThermalFrame) -> Unit)? = null

    /** AI 热斑开关 */
    var aiEnabled by mutableStateOf(false)
        private set

    fun toggleAi() {
        aiEnabled = !aiEnabled
    }

    // ---- 测温工具 ----
    var toolMode by mutableStateOf(ToolMode.POINT)

    /** 单点测温 */
    var point by mutableStateOf<PointResult?>(null)
        private set
    private var pointCoord: Pair<Int, Int>? = null

    /** 多点测温（最多 8 个） */
    var multiPoints by mutableStateOf<List<PointResult>>(emptyList())
        private set
    private val multiPointCoords = ArrayList<Pair<Int, Int>>()

    /** ROI 列表（矩形/圆形）与结果 */
    var rois by mutableStateOf<List<RoiSpec>>(emptyList())
        private set
    var roiResults by mutableStateOf<List<RoiResultView>>(emptyList())
        private set
    private var nextRoiId = 1

    /** 线测温 */
    private var lineStart: Pair<Int, Int>? = null
    var linePoints by mutableStateOf<Pair<Pair<Int, Int>, Pair<Int, Int>>?>(null)
        private set
    var lineResult by mutableStateOf<LineResult?>(null)
        private set

    /** 兼容旧引用：中央 40% 区域（保留字段） */
    var region by mutableStateOf<RegionResult?>(null)
        private set

    // ---- 全帧汇总 / 趋势 / 直方图 / 报警 ----
    var summary by mutableStateOf<FrameSummary?>(null)
        private set
    var trend by mutableStateOf<List<TrendSample>>(emptyList())
        private set
    private val trendBuffer = TrendBuffer(240)
    var histogram by mutableStateOf<HistogramResult?>(null)
        private set

    private val alarmMachine = AlarmStateMachine(warningC = 37.3, alarmC = 40.0)
    var warningC by mutableStateOf(37.3)
        private set
    var alarmC by mutableStateOf(40.0)
        private set
    var alarmLevel by mutableStateOf(AlarmLevel.NONE)
        private set

    /** 兼容旧字段 */
    val thresholdC: Float
        get() = warningC.toFloat()
    val alarm: Boolean
        get() = alarmLevel != AlarmLevel.NONE

    var useCelsius by mutableStateOf(true)

    /** 预览帧率（实测） */
    var fps by mutableStateOf(0f)
        private set
    private var fpsFrames = 0
    private var fpsWindowStart = 0L

    // ---- 录像 / 回放 ----
    var isRecording by mutableStateOf(false)
        private set
    var recordingFrames by mutableStateOf(0)
        private set
    var lastRecordingFile by mutableStateOf<File?>(null)
        private set
    private var recorder: ThermalRecorder? = null
    var playbackMode by mutableStateOf(false)

    /** 参考防疫宝：preSet → USB 权限/打开 → initCallback → setAlarmEnable → 预览流 */
    fun start(context: Context) {
        appContext = context
        source.preSet(context)
        source.openUsb(context) { ok ->
            if (ok) {
                source.open()
                source.setAlarmEnable(true)
                source.startPreview { f ->
                    mainHandler.post { onFrame(f) }
                }
            } else {
                Log.w(TAG, "openUsb failed, fallback to SoftwareFrameSource")
                refreshUsbFlags()
                Log.i(TAG, "openUsbResult=false, usbPermissionGranted=$usbPermissionGranted, deviceConnected=$deviceConnected, usbDeviceCount=${usbDeviceCount()}")
                val fb = SoftwareFrameSource()
                fallback = fb
                fb.startPreview { f ->
                    mainHandler.post { onFrame(f) }
                }
            }
        }
    }

    private fun onFrame(f: ThermalFrame) {
        maybeLogColdStart()
        frame = f
        frameSink?.invoke(f)
        processFrame(f)
        updateFps()
    }

    private fun processFrame(f: ThermalFrame) {
        val s = MeasurementEngine.analyzeFrame(f)
        summary = s
        pointCoord?.let { (x, y) ->
            point = pointTemperature(f, x, y)?.let { PointResult(x, y, it) }
        }
        if (multiPointCoords.isNotEmpty()) {
            multiPoints = MeasurementEngine.pointsTemperature(f, multiPointCoords.toList())
        }
        if (rois.isNotEmpty()) {
            roiResults = rois.map { spec ->
                if (spec.kind == "CIRCLE") {
                    val c = MeasurementEngine.circleStats(f, spec.cx, spec.cy, spec.w / 2)
                    RoiResultView(spec, c.minT, c.maxT, c.avgT, c.maxPoint?.x, c.maxPoint?.y)
                } else {
                    val x = spec.cx - spec.w / 2
                    val y = spec.cy - spec.h / 2
                    val r = regionStats(f, x, y, spec.w, spec.h)
                    RoiResultView(spec, r.minT, r.maxT, r.avgT, r.maxPoint?.x, r.maxPoint?.y)
                }
            }
        }
        linePoints?.let { (a, b) ->
            lineResult = lineStats(f, a.first, a.second, b.first, b.second)
        }
        if (s != null) {
            val now = SystemClock.uptimeMillis()
            trendBuffer.add(TrendSample(now, s.maxT, s.minT, s.avgT))
            trend = trendBuffer.snapshot()
            histogram = MeasurementEngine.histogram(f, 32)
            alarmLevel = alarmMachine.update(s.maxT, now)
        }
        recorder?.let { rec ->
            rec.add(f)
            recordingFrames = rec.framesWritten
        }
    }

    /** 触摸预览：按当前工具模式添加测温元素（坐标已映射到帧像素）。 */
    fun handleTap(x: Int, y: Int) {
        val f = frame ?: return
        if (x < 0 || y < 0 || x >= f.width || y >= f.height) return
        when (toolMode) {
            ToolMode.POINT -> {
                pointCoord = x to y
                point = pointTemperature(f, x, y)?.let { PointResult(x, y, it) }
            }
            ToolMode.MULTI_POINT -> {
                if (multiPointCoords.size < 8) {
                    multiPointCoords.add(x to y)
                    multiPoints = MeasurementEngine.pointsTemperature(f, multiPointCoords.toList())
                }
            }
            ToolMode.RECT -> {
                rois = rois + RoiSpec(nextRoiId++, "RECT", x, y, 32, 32)
                recomputeRois(f)
            }
            ToolMode.CIRCLE -> {
                rois = rois + RoiSpec(nextRoiId++, "CIRCLE", x, y, 32, 32)
                recomputeRois(f)
            }
            ToolMode.LINE -> {
                val start = lineStart
                if (start == null) {
                    lineStart = x to y
                    linePoints = null
                    lineResult = null
                } else {
                    linePoints = start to (x to y)
                    lineStart = null
                    lineResult = lineStats(f, start.first, start.second, x, y)
                }
            }
            ToolMode.NONE -> Unit
        }
    }

    private fun recomputeRois(f: ThermalFrame) {
        roiResults = rois.map { spec ->
            if (spec.kind == "CIRCLE") {
                val c = MeasurementEngine.circleStats(f, spec.cx, spec.cy, spec.w / 2)
                RoiResultView(spec, c.minT, c.maxT, c.avgT, c.maxPoint?.x, c.maxPoint?.y)
            } else {
                val r = regionStats(f, spec.cx - spec.w / 2, spec.cy - spec.h / 2, spec.w, spec.h)
                RoiResultView(spec, r.minT, r.maxT, r.avgT, r.maxPoint?.x, r.maxPoint?.y)
            }
        }
    }

    fun clearMeasurements() {
        pointCoord = null
        point = null
        multiPointCoords.clear()
        multiPoints = emptyList()
        rois = emptyList()
        roiResults = emptyList()
        lineStart = null
        linePoints = null
        lineResult = null
    }

    fun measurePoint(x: Int, y: Int) {
        pointCoord = x to y
        val f = frame ?: return
        point = pointTemperature(f, x, y)?.let { PointResult(x, y, it) }
    }

    fun setWarningThreshold(c: Double) {
        warningC = c
        alarmMachine.warningC = c
    }

    fun setAlarmThreshold(c: Double) {
        alarmC = c
        alarmMachine.alarmC = c
    }

    /** 兼容旧接口 */
    fun setThreshold(c: Float) {
        setWarningThreshold(c.toDouble())
    }

    fun selectMode(mode: DisplayMode) {
        this.mode = mode
    }

    fun toggleUnit() {
        useCelsius = !useCelsius
    }

    fun toggleRecording(context: Context) {
        if (isRecording) {
            recorder?.let { r ->
                val file = lastRecordingFile
                r.close()
                Log.i(TAG, "recording stopped: frames=${r.framesWritten} file=${file?.absolutePath}")
            }
            recorder = null
            isRecording = false
            return
        }
        val dir = File(context.filesDir, "recordings").apply { mkdirs() }
        val name = "rec_" + SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date()) + ".threc"
        val file = File(dir, name)
        recorder = ThermalRecorder(file)
        lastRecordingFile = file
        recordingFrames = 0
        isRecording = true
        Log.i(TAG, "recording started: ${file.absolutePath}")
    }

    // ---- 冷启动 / USB 状态 ----
    private var coldStartLogged = false
    private var usbPermissionGranted = false
    private var deviceConnected = false
    var appContext: Context? = null
        private set

    private fun refreshUsbFlags() {
        val ctx = appContext ?: return
        val usbManager = ctx.getSystemService(Context.USB_SERVICE) as? UsbManager ?: return
        val target = usbManager.deviceList.values.firstOrNull { VendorSdkSource.isThermalDevice(it) }
        deviceConnected = target != null
        usbPermissionGranted = target?.let { usbManager.hasPermission(it) } ?: false
    }

    private fun usbDeviceCount(): Int {
        val ctx = appContext ?: return 0
        val usbManager = ctx.getSystemService(Context.USB_SERVICE) as? UsbManager ?: return 0
        return usbManager.deviceList.size
    }

    val isUsbConnected: Boolean
        get() = deviceConnected

    private fun maybeLogColdStart() {
        val start = ThermalApplication.coldStartNanos ?: return
        if (!coldStartLogged) {
            coldStartLogged = true
            refreshUsbFlags()
            val ms = (System.nanoTime() - start) / 1_000_000.0
            val x = String.format(Locale.US, "%.0f", ms)
            val msg = "Cold start: first frame after ${x} ms, usbPermissionGranted=$usbPermissionGranted, deviceConnected=$deviceConnected, usbDeviceCount=${usbDeviceCount()}"
            Log.i(TAG, msg)
        }
    }

    private fun updateFps() {
        val now = SystemClock.uptimeMillis()
        if (fpsWindowStart == 0L) fpsWindowStart = now
        fpsFrames++
        val dt = now - fpsWindowStart
        if (dt >= 1000) {
            fps = fpsFrames * 1000f / dt
            fpsFrames = 0
            fpsWindowStart = now
        }
    }

    override fun onCleared() {
        super.onCleared()
        runCatching { recorder?.close() }
        source.close()
    }

    companion object {
        private const val TAG = "ThermalViewModel"
    }
}
