package com.thermal.core

interface ThermalSource {
    val capabilities: DeviceCapabilities
    fun open(): Boolean
    fun startPreview(callback: (ThermalFrame) -> Unit)
    fun getRadiometricFrame(): ThermalFrame?
    fun close()
}
