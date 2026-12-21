package com.wristguard.app.engine

import android.Manifest
import android.app.AlarmManager
import android.app.KeyguardManager
import android.app.NotificationManager
import android.companion.CompanionDeviceManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.media.AudioManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.net.wifi.WifiInfo
import android.net.wifi.WifiManager
import android.os.BatteryManager
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.core.content.ContextCompat
import com.wristguard.app.service.GuardAccessibilityService
import com.wristguard.app.service.GuardNotificationListenerService
import java.util.Calendar

data class KeepAliveAuditItem(
    val id: String,
    val title: String,
    val subtitle: String,
    val granted: Boolean,
    val critical: Boolean,
    val actionLabel: String
)

data class KeepAliveAuditReport(
    val score: Int,
    val items: List<KeepAliveAuditItem>
)

object SystemContextHelper {

    fun isScreenLocked(context: Context): Boolean {
        val km = context.getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager
        val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
        val locked = km?.isKeyguardLocked == true
        val screenOff = pm?.isInteractive == false
        return locked || screenOff
    }

    fun isScreenInteractive(context: Context): Boolean {
        val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
        return pm?.isInteractive == true
    }

    fun isCharging(context: Context): Boolean {
        val intent = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val plugged = intent?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0
        return plugged != 0
    }

    fun isAirplaneModeOn(context: Context): Boolean {
        return runCatching {
            Settings.Global.getInt(context.contentResolver, Settings.Global.AIRPLANE_MODE_ON, 0) != 0
        }.getOrDefault(false)
    }

    fun isInPhoneCall(context: Context): Boolean {
        val am = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return false
        return am.mode == AudioManager.MODE_IN_CALL ||
            am.mode == AudioManager.MODE_IN_COMMUNICATION ||
            am.mode == AudioManager.MODE_RINGTONE
    }

    @Suppress("DEPRECATION")
    fun getCurrentWifiSsid(context: Context): String? {
        if (!hasLocationPermission(context)) return null
        return runCatching {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            val network = cm?.activeNetwork
            val caps = if (network != null) cm.getNetworkCapabilities(network) else null
            if (caps?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) != true) {
                return null
            }
            var raw: String? = null
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val transportInfo = caps.transportInfo
                if (transportInfo is WifiInfo) {
                    raw = transportInfo.ssid
                }
            }
            if (raw.isNullOrBlank() || raw == "<unknown ssid>") {
                val wm = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
                raw = wm?.connectionInfo?.ssid
            }
            val cleaned = raw?.trim()?.removePrefix("\"")?.removeSuffix("\"")
            if (cleaned.isNullOrBlank() || cleaned.equals("<unknown ssid>", ignoreCase = true)) null
            else cleaned
        }.getOrNull()
    }

    fun isWithinQuietHours(startMinutes: Int, endMinutes: Int): Boolean {
        val cal = Calendar.getInstance()
        val nowMinutes = cal.get(Calendar.HOUR_OF_DAY) * 60 + cal.get(Calendar.MINUTE)
        return if (startMinutes <= endMinutes) {
            nowMinutes in startMinutes until endMinutes
        } else {
            nowMinutes >= startMinutes || nowMinutes < endMinutes
        }
    }

    fun hasBluetoothPermissions(context: Context): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_CONNECT) ==
                PackageManager.PERMISSION_GRANTED &&
                ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_SCAN) ==
                PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
    }

    fun hasNotificationPermission(context: Context): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) ==
                PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
    }

    fun hasLocationPermission(context: Context): Boolean {
        return ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED
    }

    fun isIgnoringBatteryOptimizations(context: Context): Boolean {
        val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return false
        return pm.isIgnoringBatteryOptimizations(context.packageName)
    }

    fun canUseFullScreenIntent(context: Context): Boolean {
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return false
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            nm.canUseFullScreenIntent()
        } else {
            true
        }
    }

    fun canDrawOverlays(context: Context): Boolean = Settings.canDrawOverlays(context)

    fun hasDndAccess(context: Context): Boolean {
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return false
        return nm.isNotificationPolicyAccessGranted
    }

    fun canScheduleExactAlarms(context: Context): Boolean {
        val am = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return false
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            am.canScheduleExactAlarms()
        } else {
            true
        }
    }

    fun hasWriteSecureSettings(context: Context): Boolean {
        return ContextCompat.checkSelfPermission(context, Manifest.permission.WRITE_SECURE_SETTINGS) ==
            PackageManager.PERMISSION_GRANTED
    }

    fun isNotificationListenerEnabled(context: Context): Boolean {
        val flat = Settings.Secure.getString(context.contentResolver, "enabled_notification_listeners")
            ?: return false
        val expected = ComponentName(context, GuardNotificationListenerService::class.java).flattenToString()
        val shortExpected = ComponentName(context, GuardNotificationListenerService::class.java).flattenToShortString()
        return flat.split(":").any { it.equals(expected, true) || it.equals(shortExpected, true) }
    }

    fun isAccessibilityServiceEnabled(context: Context): Boolean {
        val flat = Settings.Secure.getString(context.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)
            ?: return false
        val expected = ComponentName(context, GuardAccessibilityService::class.java).flattenToString()
        val shortExpected = ComponentName(context, GuardAccessibilityService::class.java).flattenToShortString()
        return flat.split(":").any { it.equals(expected, true) || it.equals(shortExpected, true) }
    }

    fun getCompanionAssociatedAddresses(context: Context): Set<String> {
        return runCatching {
            val cdm = context.getSystemService(Context.COMPANION_DEVICE_SERVICE) as? CompanionDeviceManager
                ?: return emptySet()
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                cdm.myAssociations.mapNotNull { it.deviceMacAddress?.toString()?.uppercase() }.toSet()
            } else {
                @Suppress("DEPRECATION")
                cdm.associations.map { it.uppercase() }.toSet()
            }
        }.getOrDefault(emptySet())
    }

    fun auditKeepAlive(context: Context, enableTrustedWifi: Boolean = false): KeepAliveAuditReport {
        val items = listOf(
            KeepAliveAuditItem(
                id = "bluetooth",
                title = "蓝牙连接与扫描权限",
                subtitle = "实时识别智能手表经典蓝牙与 BLE 连接状态",
                granted = hasBluetoothPermissions(context),
                critical = true,
                actionLabel = "授权"
            ),
            KeepAliveAuditItem(
                id = "notification",
                title = "常驻通知栏权限",
                subtitle = "在状态栏常驻守护，并提供一键开关警戒按钮",
                granted = hasNotificationPermission(context),
                critical = true,
                actionLabel = "开启"
            ),
            KeepAliveAuditItem(
                id = "battery",
                title = "忽略电池优化（Doze 白名单）",
                subtitle = "防止锁屏深度休眠时中断监听（ADB 可一键授予）",
                granted = isIgnoringBatteryOptimizations(context),
                critical = true,
                actionLabel = "设置"
            ),
            KeepAliveAuditItem(
                id = "fullscreen",
                title = "锁屏全屏强提醒权限",
                subtitle = "Android 14/15/16 锁屏亮屏弹起警报界面必需",
                granted = canUseFullScreenIntent(context),
                critical = true,
                actionLabel = "开启"
            ),
            KeepAliveAuditItem(
                id = "dnd",
                title = "勿扰与静音穿透权限",
                subtitle = "确保手机处于静音/勿扰模式也能拉满音量报警",
                granted = hasDndAccess(context),
                critical = true,
                actionLabel = "授权"
            ),
            KeepAliveAuditItem(
                id = "overlay",
                title = "悬浮窗 / 后台弹出界面权限",
                subtitle = "增强主流 Android 定制系统锁屏与后台拉起警报页面的成功率",
                granted = canDrawOverlays(context),
                critical = false,
                actionLabel = "开启"
            ),
            KeepAliveAuditItem(
                id = "exact_alarm",
                title = "精准定时守护闹钟权限",
                subtitle = "用于在被系统强杀后按时拉活后台服务与小睡恢复",
                granted = canScheduleExactAlarms(context),
                critical = false,
                actionLabel = "开启"
            ),
            KeepAliveAuditItem(
                id = "nls",
                title = "系统通知监听服务绑定（强保活）",
                subtitle = "由 Android 系统层托管进程生命周期，被杀后自动重绑",
                granted = isNotificationListenerEnabled(context),
                critical = false,
                actionLabel = "绑定"
            ),
            KeepAliveAuditItem(
                id = "accessibility",
                title = "无障碍防杀守护绑定（极端保活）",
                subtitle = "最高优先级系统保活通道，仅保活不读取任何屏幕内容",
                granted = isAccessibilityServiceEnabled(context),
                critical = false,
                actionLabel = "绑定"
            ),
            KeepAliveAuditItem(
                id = "companion",
                title = "CompanionDevice 硬件级伴随绑定",
                subtitle = "由蓝牙底层硬件直接唤醒 App，无惧进程回收",
                granted = getCompanionAssociatedAddresses(context).isNotEmpty(),
                critical = false,
                actionLabel = "配对"
            ),
            KeepAliveAuditItem(
                id = "location",
                title = "定位权限（仅用于读 Wi-Fi 名，不启 GPS）",
                subtitle = if (enableTrustedWifi) {
                    "您已开启可信 Wi-Fi，系统要求此权限才能读取 SSID（零 GPS 耗电）"
                } else {
                    "当前未启用可信 Wi-Fi，可不授予；App 从不调用 GPS 定位"
                },
                granted = !enableTrustedWifi || hasLocationPermission(context),
                critical = false,
                actionLabel = "授权"
            ),
            KeepAliveAuditItem(
                id = "adb_secure",
                title = "ADB 放权标识（WRITE_SECURE_SETTINGS）",
                subtitle = "运行电脑端一键 ADB 脚本后点亮，表示已解锁全权限",
                granted = hasWriteSecureSettings(context),
                critical = false,
                actionLabel = "查看脚本"
            )
        )

        val totalWeight = items.sumOf { if (it.critical) 12 else 6 }
        val earnedWeight = items.sumOf { if (it.granted) (if (it.critical) 12 else 6) else 0 }
        val score = if (totalWeight == 0) 100 else ((earnedWeight * 100f) / totalWeight).toInt().coerceIn(0, 100)
        return KeepAliveAuditReport(score = score, items = items)
    }

    fun openHonorStartupManager(context: Context): Boolean {
        val candidates = listOf(
            ComponentName("com.hihonor.systemmanager", "com.hihonor.systemmanager.startupmgr.ui.StartupNormalAppListActivity"),
            ComponentName("com.hihonor.systemmanager", "com.hihonor.systemmanager.optimize.bootstart.BootStartActivity"),
            ComponentName("com.huawei.systemmanager", "com.huawei.systemmanager.startupmgr.ui.StartupNormalAppListActivity"),
            ComponentName("com.huawei.systemmanager", "com.huawei.systemmanager.optimize.process.ProtectActivity")
        )
        for (cn in candidates) {
            val intent = Intent().apply {
                component = cn
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            if (runCatching { context.startActivity(intent) }.isSuccess) {
                return true
            }
        }
        openAppDetailsSettings(context)
        return false
    }

    fun openAppDetailsSettings(context: Context) {
        val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
            data = Uri.parse("package:${context.packageName}")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        runCatching { context.startActivity(intent) }
    }
}
