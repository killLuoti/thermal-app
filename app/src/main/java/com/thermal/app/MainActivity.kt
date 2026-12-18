package com.thermal.app

import android.Manifest
import android.content.pm.PackageManager
import android.os.Bundle
import android.util.Log
import android.view.KeyEvent
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import com.thermal.analysis.PaletteLuts
import com.thermal.core.PaletteId
import com.thermal.hardware.UvcSource

class MainActivity : ComponentActivity() {
    private lateinit var thermal: ThermalViewModel
    private lateinit var paletteVm: PaletteViewModel

    override fun onCreate(savedInstanceState: Bundle?) {
        // 专业暗色全屏：无 ActionBar，状态栏/导航栏与界面背景同色
        setTheme(android.R.style.Theme_DeviceDefault_NoActionBar)
        super.onCreate(savedInstanceState)
        window.statusBarColor = android.graphics.Color.parseColor("#0A0E14")
        window.navigationBarColor = android.graphics.Color.parseColor("#0A0E14")
        window.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(android.graphics.Color.parseColor("#0A0E14")))
        // 保持应用在前台时屏幕不超时（禁止屏幕超时）
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        loadPaletteLuts()
        thermal = ThermalViewModel()
        paletteVm = PaletteViewModel()
        val reportVm = ReportViewModel()
        UvcSource.bind(this)
        val perm = Manifest.permission.CAMERA
        val granted = checkSelfPermission(perm)
        val rationale = shouldShowRequestPermissionRationale(perm)
        Log.i("MainActivity", "CAMERA permission check: name=$perm, result=$granted, shouldShowRequestPermissionRationale=$rationale")
        if (granted != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(perm), REQ_CAMERA)
        } else {
            thermal.start(this)
        }
        setContent {
            ThermalApp(thermal, paletteVm, reportVm)
        }
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if (keyCode == KeyEvent.KEYCODE_DPAD_RIGHT &&
            event.action == KeyEvent.ACTION_DOWN &&
            event.repeatCount == 0
        ) {
            return cyclePalette()
        }
        return super.onKeyDown(keyCode, event)
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.keyCode == KeyEvent.KEYCODE_DPAD_RIGHT &&
            event.action == KeyEvent.ACTION_DOWN &&
            event.repeatCount == 0
        ) {
            return cyclePalette()
        }
        return super.dispatchKeyEvent(event)
    }

    /** KEYCODE_DPAD_RIGHT（按下且非重复）按下一调色板循环（index+1，末尾回绕）。 */
    private fun cyclePalette(): Boolean {
        if (!::paletteVm.isInitialized) return false
        val list = paletteVm.palettes
        if (list.isEmpty()) return false
        val idx = list.indexOfFirst { it.id == paletteVm.selectedPaletteId }
        val next = list[(if (idx < 0) 0 else idx + 1) % list.size]
        paletteVm.selectPalette(next.id)
        return true
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQ_CAMERA && grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
            thermal.start(this)
        }
    }

    /** 载入防疫宝 assets 的 .rgba 调色板 LUT */
    private fun loadPaletteLuts() {
        val map = mapOf(
            PaletteId.IR to "whitehot.rgba",
            PaletteId.IR_WHITE_HOT to "whitehot.rgba",
            PaletteId.IR_BLACK_HOT to "blackhot.rgba",
            PaletteId.IR_IRONBOW to "ironbow1.rgba",
            PaletteId.IR_RAINBOW to "rainbow.rgba",
            PaletteId.IR_LAVA to "redhot.rgba",
            PaletteId.IR_ARCTIC to "icefire.rgba",
            PaletteId.IR_MEDICAL to "glowbow.rgba",
            PaletteId.IR_HIGH_CONTRAST to "sepia.rgba"
        )
        for ((id, name) in map) {
            try {
                assets.open(name).use { PaletteLuts.register(id, it.readBytes()) }
            } catch (e: Throwable) {
                Log.w("MainActivity", "load palette $name failed: ${e.message}")
            }
        }
    }

    companion object {
        private const val REQ_CAMERA = 1
    }
}
