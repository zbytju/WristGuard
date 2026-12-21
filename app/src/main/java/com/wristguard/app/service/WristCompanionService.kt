package com.wristguard.app.service

import android.companion.AssociationInfo
import android.companion.CompanionDeviceService
import android.os.Build
import com.wristguard.app.WristGuardApp
import com.wristguard.app.data.LogCategory

/**
 * Hardware-level Bluetooth presence wake service.
 * When paired via CompanionDeviceManager, Android wakes this service even if the app process was killed.
 */
class WristCompanionService : CompanionDeviceService() {

    @Suppress("OVERRIDE_DEPRECATION")
    override fun onDeviceAppeared(associationInfo: AssociationInfo) {
        val addr = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            associationInfo.deviceMacAddress?.toString()?.uppercase()
        } else null
        notifyService(addr, appeared = true)
    }

    @Suppress("OVERRIDE_DEPRECATION")
    override fun onDeviceDisappeared(associationInfo: AssociationInfo) {
        val addr = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            associationInfo.deviceMacAddress?.toString()?.uppercase()
        } else null
        notifyService(addr, appeared = false)
    }

    @Deprecated("Deprecated in API 33")
    override fun onDeviceAppeared(address: String) {
        notifyService(address.uppercase(), appeared = true)
    }

    @Deprecated("Deprecated in API 33")
    override fun onDeviceDisappeared(address: String) {
        notifyService(address.uppercase(), appeared = false)
    }

    private fun notifyService(address: String?, appeared: Boolean) {
        val app = runCatching { WristGuardApp.instance }.getOrNull()
        app?.eventLogRepository?.add(
            LogCategory.KEEPALIVE,
            if (appeared) "CompanionDevice 硬件上线信号" else "CompanionDevice 硬件断连信号",
            address ?: "未知地址"
        )
        GuardForegroundService.sendCommand(
            this,
            if (appeared) GuardForegroundService.CMD_COMPANION_APPEARED
            else GuardForegroundService.CMD_COMPANION_DISAPPEARED
        ) {
            if (!address.isNullOrBlank()) {
                putExtra(GuardForegroundService.EXTRA_DEVICE_ADDRESS, address)
            }
        }
    }
}
