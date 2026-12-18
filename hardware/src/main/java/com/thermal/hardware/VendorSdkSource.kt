package com.thermal.hardware

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbManager
import android.os.Build
import android.util.Log
import java.io.File
import java.io.FileOutputStream
import com.thermal.core.*
import com.sun.jna.*

/**
 * 直接通过 JNA 调用防疫宝的厂商 SDK（lib_thermal_module.so / libthermalmodule.so）。
 *
 * 严格按防疫宝 smali 还原：
 *  - com.hik.hctypecsdk.HCUSBCameraSDKByJNA：
 *      thermal_init_thermal_module() -> I
 *      thermal_function_stream_realtime_init(FStreamCallBack) -> I   // invoke(Pointer, Int) -> Int
 *      thermal_function_alarm_init(FAlarmCallBack) -> I              // invoke(Int, Pointer, Int) -> Int
 *      thermal_function_set_msg(Pointer) -> I                        // Pointer = THERMAL_MSG_Config*
 *      thermal_function_get_msg(Pointer) -> I
 *  - 防疫宝 USB 流程（hik.business.ga.yunfangyi.util.USBModel / com.hik.mobiletypec.InfraredActivity）：
 *      1) UsbManager.getDeviceList() 找 vendor=11231(0x2BDF) product=320..329 的设备
 *      2) 无权限则 requestPermission（PendingIntent broadcast）
 *      3) UsbManager.openDevice() → UsbDeviceConnection.getFileDescriptor() 得到 fd
 *      4) device.getDeviceName() 形如 /dev/bus/usb/001/003 → 取 busnum / devaddr
 *      5) set_msg(THERMAL_MSG_TYPE_SET_ISP_ADDR) 传 cacheDir + "/"（THERMAL_MSG_FOR_ISP_ADDR.ispAlgAddr[128]）
 *      6) set_msg(THERMAL_MSG_TYPE_SET_USB) 传 THERMAL_MSG_FOR_USB{byUsbfs[64], fd, pid, vid, busnum, devaddr, usbfsLen, bReconnect}
 *      7) alarm_init / stream_realtime_init / thermal_init_thermal_module → set_msg(SEND_STREAM_REALTIME_ENABLE, 1)
 */
class VendorSdkSource : ThermalSource {
    override val capabilities: DeviceCapabilities = DeviceCapabilities(
        deviceType = ThermalDeviceType.HIKMICRO,
        supportedDisplayModes = setOf(DisplayMode.THERMAL, DisplayMode.FUSION, DisplayMode.PICTURE_IN_PICTURE, DisplayMode.EDGE_ENHANCE),
        supportedPalettes = PALETTE_IDS,
        maxPreviewFps = 30,
        supportsTemperature = true,
        supportsAi = true,
        supportsReport = true,
        supportsCapture = true
    )

    @Structure.FieldOrder("type", "devInfo", "len")
    open class ThermalMsgConfig : Structure() {
        @JvmField var type: Int = 0
        @JvmField var devInfo: Pointer? = null
        @JvmField var len: Int = 0
    }

    @Structure.FieldOrder("enable")
    open class MsgStreamRealtimeEnable : Structure() {
        @JvmField var enable: Int = 0
    }

    @Structure.FieldOrder("paletteMode", "res")
    open class MsgPalette : Structure() {
        @JvmField var paletteMode: Byte = 0
        @JvmField var res: ByteArray = ByteArray(3)
    }

    @Structure.FieldOrder("res")
    open class MsgShutter : Structure() {
        @JvmField var res: ByteArray = ByteArray(4)
    }

    @Structure.FieldOrder("byUsbfs", "fd", "pid", "vid", "busnum", "devaddr", "usbfsLen", "bReconnect")
    open class MsgUsb : Structure() {
        @JvmField var byUsbfs: ByteArray = ByteArray(0x40)
        @JvmField var fd: Int = 0
        @JvmField var pid: Int = 0
        @JvmField var vid: Int = 0
        @JvmField var busnum: Int = 0
        @JvmField var devaddr: Int = 0
        @JvmField var usbfsLen: Int = 0
        @JvmField var bReconnect: Int = 0
    }

    @Structure.FieldOrder("ispAlgAddr")
    open class MsgIspAddr : Structure() {
        @JvmField var ispAlgAddr: ByteArray = ByteArray(0x80)
    }

    @Structure.FieldOrder("dwYear", "dwMon", "dwDay", "dwHour", "dwMin", "dwSec", "dwMs", "res")
    open class SystemTime : Structure() {
        @JvmField var dwYear: Short = 0
        @JvmField var dwMon: Short = 0
        @JvmField var dwDay: Short = 0
        @JvmField var dwHour: Short = 0
        @JvmField var dwMin: Short = 0
        @JvmField var dwSec: Short = 0
        @JvmField var dwMs: Short = 0
        @JvmField var res: Short = 0
    }

    @Structure.FieldOrder("pYUV", "nYUVLen", "nYUVType", "nWidth", "nHeight", "nFrameTime", "systemTime")
    open class YuvInfo : Structure() {
        @JvmField var pYUV: Pointer? = null
        @JvmField var nYUVLen: Int = 0
        @JvmField var nYUVType: Int = 0
        @JvmField var nWidth: Int = 0
        @JvmField var nHeight: Int = 0
        @JvmField var nFrameTime: Int = 0
        @JvmField var systemTime: SystemTime = SystemTime()
    }

    @Structure.FieldOrder("enable", "res_1", "regiontype", "res_2", "minTmp", "maxTmp", "avrTmp", "res_3")
    open class IfrOutcomeInfo : Structure() {
        @JvmField var enable: Byte = 0
        @JvmField var res_1: ByteArray = ByteArray(0x23)
        @JvmField var regiontype: Int = 0
        @JvmField var res_2: ByteArray = ByteArray(0x24)
        @JvmField var minTmp: Float = 0f
        @JvmField var maxTmp: Float = 0f
        @JvmField var avrTmp: Float = 0f
        @JvmField var res_3: ByteArray = ByteArray(0x78)
    }

    @Structure.FieldOrder(
        "yuvInfo", "privateInfo_header", "centerTmp", "minTmp", "maxTmp", "avrTmp",
        "res_1", "pointNum", "boxNum", "lineNum", "total", "reserved", "ifrOutcome"
    )
    open class ThermalDataInfo(p: Pointer? = null) : Structure(p) {
        @JvmField var yuvInfo: YuvInfo = YuvInfo()
        @JvmField var privateInfo_header: ByteArray = ByteArray(0xa0)
        @JvmField var centerTmp: Float = 0f
        @JvmField var minTmp: Float = 0f
        @JvmField var maxTmp: Float = 0f
        @JvmField var avrTmp: Float = 0f
        @JvmField var res_1: ByteArray = ByteArray(0xbc)
        @JvmField var pointNum: Byte = 0
        @JvmField var boxNum: Byte = 0
        @JvmField var lineNum: Byte = 0
        @JvmField var total: Byte = 0
        @JvmField var reserved: ByteArray = ByteArray(8)
        @JvmField var ifrOutcome: Array<IfrOutcomeInfo> = Array(0x15) { IfrOutcomeInfo() }
    }

    interface FStreamCallBack : Callback {
        fun invoke(pFrameInfo: Pointer?, len: Int): Int
    }

    interface FAlarmCallBack : Callback {
        fun invoke(id: Int, p: Pointer?, len: Int): Int
    }

    interface ThermalModuleLib : Library {
        companion object {
            init {
                // 系统 /system/lib 中的 libjnidispatch.so 为 5.0.0（防疫宝自带），
                // 与 JNA 5.14.0 期望的 7.0.0 不兼容；强制 JNA 使用 APK 内自带的 jnidispatch。
                System.setProperty("jna.nosys", "true")
            }

            val INSTANCE: ThermalModuleLib by lazy {
                Native.load("thermalmodule", ThermalModuleLib::class.java)
            }
        }

        fun thermal_init_thermal_module(): Int
        fun thermal_function_stream_realtime_init(cb: FStreamCallBack): Int
        fun thermal_function_alarm_init(cb: FAlarmCallBack): Int
        fun thermal_function_set_msg(pMsg: Pointer): Int
        fun thermal_function_get_msg(pMsg: Pointer): Int
    }

    companion object {
        private const val TAG = "VendorSdkSource"

        // ThermalTypeSet 枚举值
        const val MSG_TYPE_SET_PALETTES = 0
        const val MSG_TYPE_SET_MANUAL_SHUTTER_CORRECT = 1
        const val MSG_TYPE_SET_TEMP_CTRL = 2
        const val MSG_TYPE_SET_TEMP_RULE_INFO = 3
        const val MSG_TYPE_SET_SEND_TEMP_ALARM_ENABLE = 4
        const val MSG_TYPE_SET_SEND_STREAM_REALTIME_ENABLE = 5
        const val MSG_TYPE_SET_USB = 6
        const val MSG_TYPE_SET_ISP_ADDR = 7
        const val MSG_TYPE_SET_PHONE_FLIP = 8
        const val MSG_TYPE_SET_BODY_TEMP_COMP = 9
        const val MSG_TYPE_SET_GLOBLE_TEMP_SHOW = 10
        const val MSG_TYPE_SET_EXPERT_LIST_INFO = 11
        const val MSG_TYPE_SET_TEMP_SHOW_CONTROL = 12
        const val MSG_TYPE_SET_MCU_UPDATE = 13
        const val MSG_TYPE_SET_DEV_DETTACH = 14
        const val MSG_TYPE_SET_APP_BEHIND = 15

        // usb_device_filter.xml：vendor 11231 (0x2BDF) product 320..329，或 vendor 1317
        const val VENDOR_HIKMICRO = 11231
        const val VENDOR_OTHER = 1317

        val PALETTE_IDS = listOf(
            PaletteId.NONE, PaletteId.IR, PaletteId.IR_IRONBOW, PaletteId.IR_RAINBOW,
            PaletteId.IR_WHITE_HOT, PaletteId.IR_BLACK_HOT, PaletteId.IR_LAVA,
            PaletteId.IR_ARCTIC, PaletteId.IR_MEDICAL, PaletteId.IR_HIGH_CONTRAST
        )

        fun isThermalDevice(d: UsbDevice): Boolean =
            (d.vendorId == VENDOR_HIKMICRO && d.productId in 320..329) || d.vendorId == VENDOR_OTHER
    }

    private var initialized = false
    private var previewCallback: ((ThermalFrame) -> Unit)? = null
    private var frameCount = 0
    private var appContext: Context? = null
    private var usbConnection: UsbDeviceConnection? = null
    private var usbReceiver: BroadcastReceiver? = null

    private val streamCallback = object : FStreamCallBack {
        override fun invoke(pFrameInfo: Pointer?, len: Int): Int {
            frameCount++
            if (frameCount == 1) {
                try {
                    Log.i(TAG, "JNA sizes: info=${ThermalDataInfo().size()} yuv=${YuvInfo().size()} ifr=${IfrOutcomeInfo().size()} cbLen=$len")
                } catch (_: Throwable) {}
            }
            try {
                if (pFrameInfo != null) {
                    val info = ThermalDataInfo(pFrameInfo)
                    info.read()
                    val yuv = info.yuvInfo
                    // 日志采样：默认每 10 帧输出一次，避免刷屏；测帧间隔时可临时放开
                    if (frameCount <= 3 || frameCount % 10 == 0) {
                        Log.i(TAG, "frame #$frameCount len=$len w=${yuv.nWidth} h=${yuv.nHeight} yuvLen=${yuv.nYUVLen} yuvType=${yuv.nYUVType} max=${info.maxTmp} min=${info.minTmp} center=${info.centerTmp} avg=${info.avrTmp} pYUV=${yuv.pYUV}")
                    }
                    var w = yuv.nWidth
                    var h = yuv.nHeight
                    val yuvLen = yuv.nYUVLen
                    val p = yuv.pYUV
                    if (p != null && w > 0 && h > 0 && yuvLen > 0) {
                        val buf = p.getByteArray(0, yuvLen)
                        // 实际数据仅 28800B（=120x160 YUV420），nWidth/nHeight 报的是 240x320；按有效数据长度判定真实分辨率
                        var end = buf.size - 1
                        while (end > 0 && buf[end].toInt() == 0) end--
                        val dataLen = end + 1
                        if (dataLen != w * h * 3 / 2 && dataLen == (w / 2) * (h / 2) * 3 / 2) {
                            w /= 2
                            h /= 2
                        }
                        // YUV420: 前 w*h 字节是 Y 平面（亮度/温度强度）
                        val yBytes = buf.copyOfRange(0, w * h)
                        if (frameCount == 30) {
                            try {
                                appContext?.let { ctx -> File(ctx.cacheDir, "frame_y.bin").writeBytes(yBytes) }
                            } catch (_: Throwable) {}
                        }
                        val frame = ThermalFrame(
                            width = w,
                            height = h,
                            y = yBytes,
                            timestamp = System.currentTimeMillis(),
                            maxTemp = info.maxTmp,
                            minTemp = info.minTmp,
                            centerTemp = info.centerTmp
                        )
                        previewCallback?.invoke(frame)
                    }
                } else if (frameCount <= 3) {
                    Log.w(TAG, "frame #$frameCount null pointer len=$len")
                }
            } catch (e: Throwable) {
                if (frameCount <= 3 || frameCount % 100 == 0) Log.e(TAG, "parse frame failed", e)
            }
            return 0
        }
    }

    private val alarmCallback = object : FAlarmCallBack {
        override fun invoke(id: Int, p: Pointer?, len: Int): Int {
            Log.i(TAG, "alarm callback: id=$id len=$len ptr=$p")
            // 防疫宝 USBModel$initAlarmCallback$1：id==5 时 setPreviewEnable(true) 并 getDeviceInfo()
            if (id == 5) {
                setStreamRealtimeEnable(true)
            }
            return 0
        }
    }

    // ---- 与防疫宝 USBModel.initCallback() 相同顺序：alarm_init → stream_realtime_init → thermal_init_thermal_module ----
    override fun open(): Boolean {
        return try {
            val lib = ThermalModuleLib.INSTANCE
            val rAlarm = lib.thermal_function_alarm_init(alarmCallback)
            val rStream = lib.thermal_function_stream_realtime_init(streamCallback)
            val rModule = lib.thermal_init_thermal_module()
            Log.i(TAG, "open: alarm_init=$rAlarm stream_init=$rStream module_init=$rModule")
            initialized = true
            true
        } catch (e: Throwable) {
            Log.e(TAG, "open failed", e)
            false
        }
    }

    /**
     * 按防疫宝 USBModel.getActionUSBPermission()/initUSBData() 流程：找设备 → 权限 → openDevice → fd → setISPAddress + SET_USB。
     */
    fun openUsb(context: Context, onResult: ((Boolean) -> Unit)? = null) {
        val usbManager = context.getSystemService(Context.USB_SERVICE) as? UsbManager
        if (usbManager == null) {
            Log.e(TAG, "UsbManager unavailable")
            onResult?.invoke(false)
            return
        }
        val device = usbManager.deviceList.values.firstOrNull { isThermalDevice(it) }
        if (device == null) {
            Log.w(TAG, "no thermal USB device in list=${usbManager.deviceList.keys}")
            onResult?.invoke(false)
            return
        }
        Log.i(TAG, "found USB device ${device.deviceName} vid=${device.vendorId} pid=${device.productId}")
        if (usbManager.hasPermission(device)) {
            connectUsb(context, usbManager, device, onResult)
        } else {
            val action = "${context.packageName}.USB_PERMISSION"
            val receiver = object : BroadcastReceiver() {
                override fun onReceive(c: Context, intent: Intent) {
                    if (intent.action != action) return
                    try { c.unregisterReceiver(this) } catch (_: Throwable) {}
                    usbReceiver = null
                    val granted = intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false)
                    Log.i(TAG, "USB permission granted=$granted")
                    if (granted) connectUsb(context, usbManager, device, onResult) else onResult?.invoke(false)
                }
            }
            usbReceiver = receiver
            val filter = IntentFilter(action)
            if (Build.VERSION.SDK_INT >= 33) {
                context.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
            } else {
                context.registerReceiver(receiver, filter)
            }
            val flags = PendingIntent.FLAG_UPDATE_CURRENT or
                (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)
            val pi = PendingIntent.getBroadcast(context, 0, Intent(action).setPackage(context.packageName), flags)
            usbManager.requestPermission(device, pi)
        }
    }

    private fun connectUsb(context: Context, usbManager: UsbManager, device: UsbDevice, onResult: ((Boolean) -> Unit)?) {
        try {
            val conn = usbManager.openDevice(device)
            if (conn == null) {
                Log.e(TAG, "openDevice failed")
                onResult?.invoke(false)
                return
            }
            usbConnection = conn
            val fd = conn.fileDescriptor
            val path = device.deviceName
            val parts = path.split("/")
            val busnum = parts.getOrNull(parts.size - 2)?.toIntOrNull() ?: 0
            val devaddr = parts.lastOrNull()?.toIntOrNull() ?: 0
            Log.i(TAG, "openDevice ok fd=$fd path=$path vId=${device.vendorId} pId=${device.productId} busnum=$busnum devaddr=$devaddr")

            // 防疫宝在 openUsb 前调用 setISPAddress(context)：cacheDir + "/"
            setIspAddress(context.cacheDir.absolutePath + "/")

            val ret = attachUsb(path, fd, device.productId, device.vendorId, busnum, devaddr, 0)
            Log.i(TAG, "openUsb(SET_USB) ret=$ret")
            onResult?.invoke(ret == 0)
        } catch (e: Throwable) {
            Log.e(TAG, "connectUsb failed", e)
            onResult?.invoke(false)
        }
    }

    /** 发送 THERMAL_MSG_TYPE_SET_USB（type=6，len=0x5c） */
    fun attachUsb(path: String, fd: Int, pid: Int, vid: Int, busnum: Int, devaddr: Int, reconnect: Int): Int {
        val bytes = path.toByteArray(Charsets.UTF_8)
        val msg = MsgUsb().apply {
            System.arraycopy(bytes, 0, byUsbfs, 0, minOf(bytes.size, byUsbfs.size - 1))
            this.fd = fd
            this.pid = pid
            this.vid = vid
            this.busnum = busnum
            this.devaddr = devaddr
            this.usbfsLen = bytes.size + 1
            this.bReconnect = reconnect
            write()
        }
        return sendMsg(MSG_TYPE_SET_USB, msg)
    }

    /** 发送 THERMAL_MSG_TYPE_SET_ISP_ADDR（type=7，len=0x80） */
    fun setIspAddress(dir: String): Int {
        val b = dir.toByteArray(Charsets.UTF_8)
        val msg = MsgIspAddr().apply {
            System.arraycopy(b, 0, ispAlgAddr, 0, minOf(b.size, ispAlgAddr.size - 1))
            write()
        }
        val ret = sendMsg(MSG_TYPE_SET_ISP_ADDR, msg)
        Log.i(TAG, "setIspAddress($dir) ret=$ret")
        return ret
    }

    /**
     * 对应防疫宝 USBModel.preSet(context)：
     *  1) 写 sys/kernel/dmdp_switch/m6_switch = "1"（打开热成像模组 USB 开关/供电）
     *  2) 把标定文件 SJMZ_E7_F1_F10_0953530102.bin / _LB.bin 从 assets 复制到 cacheDir
     */
    fun preSet(context: Context) {
        appContext = context
        for (name in arrayOf("SJMZ_E7_F1_F10_0953530102.bin", "SJMZ_E7_F1_F10_0953530102_LB.bin")) {
            val dst = File(context.cacheDir, name)
            if (!dst.exists()) {
                try {
                    context.assets.open(name).use { input -> dst.outputStream().use { input.copyTo(it) } }
                    Log.i(TAG, "copied asset $name -> ${dst.absolutePath}")
                } catch (e: Throwable) {
                    Log.w(TAG, "copy asset $name failed: ${e.message}")
                }
            }
        }
        writeSwitch("1")
    }

    fun writeSwitch(value: String) {
        try {
            FileOutputStream("/sys/kernel/dmdp_switch/m6_switch").use { it.write(value.toByteArray()) }
            Log.i(TAG, "m6_switch=$value ok")
        } catch (e: Throwable) {
            Log.w(TAG, "m6_switch=$value failed: ${e.message}")
        }
    }

    /** 对应防疫宝 USBModel.setAlarmEnable：type=4 SET_SEND_TEMP_ALARM_ENABLE，payload {int enable} */
    fun setAlarmEnable(enable: Boolean) {
        try {
            val payload = MsgStreamRealtimeEnable().apply {
                this.enable = if (enable) 1 else 0
                write()
            }
            val ret = sendMsg(MSG_TYPE_SET_SEND_TEMP_ALARM_ENABLE, payload)
            Log.i(TAG, "setAlarmEnable($enable) ret=$ret")
        } catch (e: Throwable) {
            Log.e(TAG, "setAlarmEnable failed", e)
        }
    }

    override fun startPreview(callback: (ThermalFrame) -> Unit) {
        previewCallback = callback
        if (!initialized) return
        setStreamRealtimeEnable(true)
    }

    fun setStreamRealtimeEnable(enable: Boolean) {
        try {
            val payload = MsgStreamRealtimeEnable().apply {
                this.enable = if (enable) 1 else 0
                write()
            }
            val ret = sendMsg(MSG_TYPE_SET_SEND_STREAM_REALTIME_ENABLE, payload)
            Log.i(TAG, "setStreamRealtimeEnable($enable) ret=$ret")
        } catch (e: Throwable) {
            Log.e(TAG, "setStreamRealtimeEnable failed", e)
        }
    }

    fun setPalette(mode: Int) {
        try {
            val payload = MsgPalette().apply {
                paletteMode = mode.toByte()
                write()
            }
            val ret = sendMsg(MSG_TYPE_SET_PALETTES, payload)
            Log.i(TAG, "setPalette($mode) ret=$ret")
        } catch (e: Throwable) {
            Log.e(TAG, "setPalette failed", e)
        }
    }

    fun triggerShutter() {
        try {
            val payload = MsgShutter().apply { write() }
            val ret = sendMsg(MSG_TYPE_SET_MANUAL_SHUTTER_CORRECT, payload)
            Log.i(TAG, "triggerShutter ret=$ret")
        } catch (e: Throwable) {
            Log.e(TAG, "triggerShutter failed", e)
        }
    }

    private fun sendMsg(type: Int, payload: Structure): Int {
        val cfg = ThermalMsgConfig().apply {
            this.type = type
            this.devInfo = payload.pointer
            this.len = payload.size()
            write()
        }
        val ret = ThermalModuleLib.INSTANCE.thermal_function_set_msg(cfg.pointer)
        cfg.write()
        return ret
    }

    override fun getRadiometricFrame(): ThermalFrame? = null

    override fun close() {
        if (initialized) {
            setStreamRealtimeEnable(false)
            initialized = false
        }
        try { usbConnection?.close() } catch (_: Throwable) {}
        usbConnection = null
    }
}
