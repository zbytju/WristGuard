package com.wristguard.app.engine

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.Context
import com.wristguard.app.data.BluetoothDeviceUiInfo
import com.wristguard.app.data.GuardSettings

object BluetoothDeviceInspector {

    private val earbudKeywords = listOf(
        "FREEBUDS", "BUDS", "EARBUD", "EARPHONE", "AIRPOD", "PODS",
        "HEADSET", "HEADPHONE", "ENCO", "TWS", "WF-", "WH-", "耳机"
    )

    private val nonWatchKeywords = listOf(
        "FREEBUDS", "BUDS", "EARBUD", "EARPHONE", "AIRPOD", "PODS",
        "HEADSET", "HEADPHONE", "PAD", "TABLET", "SPEAKER", "SOUND",
        "AUDIO", "CAR", "AUTO", "TV", "LAPTOP", "BOOK", "PHONE",
        "MOUSE", "KEYBOARD", "耳机", "音箱", "平板", "车载", "汽车"
    )

    private val watchSubstringKeywords = listOf(
        "WATCH", "BAND", "GARMIN", "AMAZFIT", "ZEPP", "WEAR OS",
        "SMARTWATCH", "手表", "手环", "腕表"
    )

    private val watchExactTokens = setOf(
        "FIT", "GT", "GT2", "GT3", "GT4", "GT5", "BIP", "VENU", "FENIX", "FORERUNNER"
    )

    fun isBluetoothEnabled(context: Context): Boolean {
        val manager = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
        return manager?.adapter?.isEnabled == true
    }

    @SuppressLint("MissingPermission")
    fun inspectDevices(
        context: Context,
        settings: GuardSettings,
        aclConnectedHint: Map<String, Long> = emptyMap(),
        profileConnectedHint: Set<String> = emptySet(),
        nowMs: Long = System.currentTimeMillis()
    ): List<BluetoothDeviceUiInfo> {
        if (!SystemContextHelper.hasBluetoothPermissions(context)) return emptyList()
        val manager = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
            ?: return emptyList()
        val adapter = manager.adapter ?: return emptyList()

        val watchedNormalized = settings.watchedAddresses.map { it.uppercase() }.toSet()
        val gattConnectedAddresses = getGattConnectedAddresses(manager)
        val devicesMap = LinkedHashMap<String, BluetoothDeviceUiInfo>()

        // 1. All bonded (paired) devices — covers smartwatches, earbuds, cars, etc.
        val bonded = runCatching { adapter.bondedDevices.orEmpty() }.getOrDefault(emptySet())
        for (device in bonded) {
            val addr = device.address?.uppercase() ?: continue
            val name = safeDeviceName(device) ?: settings.watchedNames[addr] ?: "未知蓝牙设备 ($addr)"
            val reflectionConnected = isDeviceConnectedViaReflection(device)
            val isGatt = gattConnectedAddresses.contains(addr)
            val isProfile = profileConnectedHint.contains(addr)
            val isConnected = ConnectionStateResolver.isConnected(
                reflectionConnected = reflectionConnected,
                isGattConnected = isGatt,
                isProfileConnected = isProfile,
                aclHintTimestampMs = aclConnectedHint[addr],
                nowMs = nowMs
            )
            val typeLabel = deviceTypeLabel(device.type)

            devicesMap[addr] = BluetoothDeviceUiInfo(
                address = addr,
                name = name,
                typeLabel = typeLabel,
                isBonded = true,
                isConnected = isConnected,
                isGattConnected = isGatt,
                isWatched = watchedNormalized.contains(addr),
                isWatchLikely = isWatchLikelyName(name),
                isEarbudLikely = isEarbudLikelyName(name)
            )
        }

        // 2. Active BLE GATT devices that may not be classically bonded
        for (device in getGattConnectedDevices(manager)) {
            val addr = device.address?.uppercase() ?: continue
            if (devicesMap.containsKey(addr)) continue
            val name = safeDeviceName(device) ?: settings.watchedNames[addr] ?: "BLE 设备 ($addr)"
            devicesMap[addr] = BluetoothDeviceUiInfo(
                address = addr,
                name = name,
                typeLabel = "BLE 低功耗",
                isBonded = device.bondState == BluetoothDevice.BOND_BONDED,
                isConnected = true,
                isGattConnected = true,
                isWatched = watchedNormalized.contains(addr),
                isWatchLikely = isWatchLikelyName(name),
                isEarbudLikely = isEarbudLikelyName(name)
            )
        }

        // 3. Previously watched addresses that are currently unbonded/offline
        for (watchedAddr in watchedNormalized) {
            val addr = watchedAddr.uppercase()
            if (!devicesMap.containsKey(addr)) {
                val savedName = settings.watchedNames[addr] ?: "已保存设备 ($addr)"
                devicesMap[addr] = BluetoothDeviceUiInfo(
                    address = addr,
                    name = savedName,
                    typeLabel = "已保存",
                    isBonded = false,
                    isConnected = false,
                    isGattConnected = false,
                    isWatched = true,
                    isWatchLikely = isWatchLikelyName(savedName),
                    isEarbudLikely = isEarbudLikelyName(savedName)
                )
            }
        }

        return devicesMap.values.sortedWith(
            compareByDescending<BluetoothDeviceUiInfo> { it.isWatched }
                .thenByDescending { it.isConnected }
                .thenByDescending { it.isWatchLikely }
                .thenBy { it.name.lowercase() }
        )
    }

    @SuppressLint("MissingPermission")
    fun isDeviceStillConnected(
        context: Context,
        address: String,
        profileConnectedHint: Set<String> = emptySet()
    ): Boolean {
        if (!SystemContextHelper.hasBluetoothPermissions(context)) return false
        val manager = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
            ?: return false
        val adapter = manager.adapter ?: return false
        if (!adapter.isEnabled) return false

        val normalized = address.uppercase()
        if (getGattConnectedAddresses(manager).contains(normalized)) {
            return true
        }
        if (profileConnectedHint.contains(normalized)) {
            return true
        }
        val device = runCatching { adapter.getRemoteDevice(normalized) }.getOrNull() ?: return false
        return isDeviceConnectedViaReflection(device) == true
    }

    @SuppressLint("MissingPermission")
    fun findConnectedGattDevice(
        context: Context,
        targetAddress: String,
        targetName: String,
        excludedAddresses: Set<String> = emptySet()
    ): BluetoothDevice? {
        if (!SystemContextHelper.hasBluetoothPermissions(context)) return null
        val manager = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
            ?: return null
        val gattDevices = getGattConnectedDevices(manager)
        val normalizedTarget = targetAddress.uppercase()

        // 1. Exact MAC match among active GATT connections
        gattDevices.firstOrNull { it.address?.equals(normalizedTarget, ignoreCase = true) == true }
            ?.let { return it }

        // 2. Strict watch-name match (handles dual-mode wearables whose BLE GATT link uses a secondary/RPA MAC or BLE hex suffix)
        val cleanTarget = targetName.trim()
        if (cleanTarget.isBlank()) return null
        val singleTarget = mapOf(normalizedTarget to cleanTarget)
        return gattDevices.firstOrNull { dev ->
            val addr = dev.address?.uppercase() ?: return@firstOrNull false
            val devName = safeDeviceName(dev)
            RssiTargetMatcher.matchTarget(
                advAddress = addr,
                advName = devName,
                targets = singleTarget,
                knownOtherAddresses = excludedAddresses
            ) != null
        }
    }

    @SuppressLint("MissingPermission")
    fun resolveDeviceName(context: Context, device: BluetoothDevice?, savedNames: Map<String, String>): String {
        val addr = device?.address?.uppercase() ?: return "蓝牙设备"
        val liveName = if (SystemContextHelper.hasBluetoothPermissions(context)) {
            safeDeviceName(device)
        } else null
        return liveName ?: savedNames[addr] ?: "蓝牙设备 ($addr)"
    }

    @SuppressLint("MissingPermission")
    private fun safeDeviceName(device: BluetoothDevice?): String? {
        if (device == null) return null
        return runCatching {
            val alias = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R) {
                device.alias
            } else null
            val candidate = alias?.takeIf { it.isNotBlank() } ?: device.name?.takeIf { it.isNotBlank() }
            candidate?.trim()
        }.getOrNull()
    }

    @SuppressLint("MissingPermission")
    private fun getGattConnectedDevices(manager: BluetoothManager): List<BluetoothDevice> {
        val list = mutableListOf<BluetoothDevice>()
        runCatching { list.addAll(manager.getConnectedDevices(BluetoothProfile.GATT)) }
        runCatching { list.addAll(manager.getConnectedDevices(BluetoothProfile.GATT_SERVER)) }
        return list
    }

    private fun getGattConnectedAddresses(manager: BluetoothManager): Set<String> {
        return getGattConnectedDevices(manager).mapNotNull { it.address?.uppercase() }.toSet()
    }

    private fun isDeviceConnectedViaReflection(device: BluetoothDevice): Boolean? {
        return runCatching {
            val method = device.javaClass.getMethod("isConnected")
            (method.invoke(device) as? Boolean) == true
        }.getOrNull()
    }

    private fun deviceTypeLabel(type: Int): String = when (type) {
        BluetoothDevice.DEVICE_TYPE_CLASSIC -> "经典蓝牙"
        BluetoothDevice.DEVICE_TYPE_LE -> "BLE 低功耗"
        BluetoothDevice.DEVICE_TYPE_DUAL -> "双模（经典+BLE）"
        else -> "蓝牙设备"
    }

    internal fun isWatchLikelyName(name: String): Boolean {
        val upper = name.uppercase()
        if (nonWatchKeywords.any { upper.contains(it) }) {
            return false
        }
        if (watchSubstringKeywords.any { upper.contains(it) }) {
            return true
        }
        val tokens = upper.split(Regex("[^A-Z0-9\\u4E00-\\u9FFF]+")).filter { it.isNotBlank() }
        return tokens.any { it in watchExactTokens }
    }

    internal fun isEarbudLikelyName(name: String): Boolean {
        val upper = name.uppercase()
        return earbudKeywords.any { upper.contains(it) }
    }
}
