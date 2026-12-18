package com.thermal.hardware

import com.thermal.core.*

object VendorIds {
    const val HIKMICRO_VENDOR_ID = 11231
    const val INFIRAY_VENDOR_ID = 0x2EE8
    const val FLIR_VENDOR_ID = 0x2C71
    const val SEEK_VENDOR_ID = 0x2C77
}

fun detectDevice(vendorId: Int, productId: Int): ThermalDeviceType? {
    return when (vendorId) {
        VendorIds.HIKMICRO_VENDOR_ID -> ThermalDeviceType.HIKMICRO
        VendorIds.INFIRAY_VENDOR_ID -> ThermalDeviceType.INFIRAY
        VendorIds.FLIR_VENDOR_ID -> ThermalDeviceType.FLIR
        VendorIds.SEEK_VENDOR_ID -> ThermalDeviceType.SEEK
        else -> null
    }
}
