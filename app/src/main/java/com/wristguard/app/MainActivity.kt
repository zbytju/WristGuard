package com.wristguard.app

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.companion.AssociationInfo
import android.companion.AssociationRequest
import android.companion.BluetoothDeviceFilter
import android.companion.CompanionDeviceManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.IntentSender
import android.media.RingtoneManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.OpenableColumns
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Headphones
import androidx.compose.material.icons.rounded.HealthAndSafety
import androidx.compose.material.icons.rounded.NotificationsActive
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.lifecycle.lifecycleScope
import com.wristguard.app.data.GuardSettings
import com.wristguard.app.data.GuardStateHolder
import com.wristguard.app.data.LogCategory
import com.wristguard.app.engine.KeepAliveAuditReport
import com.wristguard.app.engine.SystemContextHelper
import com.wristguard.app.service.GuardForegroundService
import com.wristguard.app.service.KeepAliveWatchdog
import com.wristguard.app.shizuku.ShizukuBluetoothManager
import com.wristguard.app.ui.screens.AlarmSettingsScreen
import com.wristguard.app.ui.screens.CaseGuardScreen
import com.wristguard.app.ui.screens.HomeScreen
import com.wristguard.app.ui.screens.KeepAliveAndLogScreen
import com.wristguard.app.ui.screens.RulesSettingsScreen
import com.wristguard.app.ui.theme.WristGuardTheme
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {

    private val app: WristGuardApp get() = WristGuardApp.instance
    private var auditState = mutableStateOf(KeepAliveAuditReport(0, emptyList()))

    private val runtimePermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) {
        refreshAuditAndService()
    }

    private val ringtonePickerLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            @Suppress("DEPRECATION")
            val uri: Uri? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                result.data?.getParcelableExtra(RingtoneManager.EXTRA_RINGTONE_PICKED_URI, Uri::class.java)
            } else {
                result.data?.getParcelableExtra(RingtoneManager.EXTRA_RINGTONE_PICKED_URI)
            }
            if (uri != null) {
                val title = runCatching { RingtoneManager.getRingtone(this, uri)?.getTitle(this) }
                    .getOrNull() ?: "自定义系统铃声"
                lifecycleScope.launch {
                    app.settingsRepository.updateSettings {
                        it.copy(systemRingtoneUri = uri.toString(), systemRingtoneTitle = title)
                    }
                }
            }
        }
    }

    private val customAudioLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            runCatching {
                contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            val displayName = queryDisplayName(uri) ?: "已选本地音频"
            lifecycleScope.launch {
                app.settingsRepository.updateSettings {
                    it.copy(customAudioUri = uri.toString(), customAudioTitle = displayName)
                }
            }
        }
    }

    private val companionPairLauncher = registerForActivityResult(
        ActivityResultContracts.StartIntentSenderForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            enableCompanionPresenceObservation()
            refreshAuditAndService()
            Toast.makeText(this, "硬件级伴随设备绑定成功！", Toast.LENGTH_SHORT).show()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        refreshAuditAndService()

        setContent {
            WristGuardTheme {
                MainAppScaffold(
                    auditReport = auditState.value,
                    onRefreshAudit = { refreshAuditAndService() },
                    onRequestRuntimePermissions = { requestCorePermissions() },
                    onPickSystemRingtone = { launchSystemRingtonePicker() },
                    onPickCustomAudio = { customAudioLauncher.launch(arrayOf("audio/*")) },
                    onPairCompanionDevice = { launchCompanionDeviceAssociation() },
                    onHandleAuditAction = { id -> handleAuditAction(id) },
                    onOpenHonorStartupManager = { SystemContextHelper.openHonorStartupManager(this) },
                    onCopyAdbCommands = { copyAdbCommandsToClipboard() },
                    onRequestShizukuPermission = { requestShizukuAuthorization() }
                )
            }
        }
    }

    override fun onResume() {
        super.onResume()
        refreshAuditAndService()
    }

    private fun refreshAuditAndService() {
        lifecycleScope.launch {
            val settings = app.settingsRepository.getCurrentSettings()
            auditState.value = SystemContextHelper.auditKeepAlive(
                this@MainActivity,
                enableTrustedWifi = settings.enableTrustedWifi
            )
        }
        GuardForegroundService.start(this, "activity_resume")
        GuardForegroundService.sendCommand(this, GuardForegroundService.CMD_REQUEST_SHIZUKU_BIND)
    }

    private fun requestCorePermissions() {
        val perms = mutableListOf(Manifest.permission.ACCESS_FINE_LOCATION)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            perms.add(Manifest.permission.BLUETOOTH_CONNECT)
            perms.add(Manifest.permission.BLUETOOTH_SCAN)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            perms.add(Manifest.permission.POST_NOTIFICATIONS)
        }
        runtimePermissionLauncher.launch(perms.toTypedArray())
    }

    private fun launchSystemRingtonePicker() {
        val intent = Intent(RingtoneManager.ACTION_RINGTONE_PICKER).apply {
            putExtra(RingtoneManager.EXTRA_RINGTONE_TYPE, RingtoneManager.TYPE_ALARM)
            putExtra(RingtoneManager.EXTRA_RINGTONE_TITLE, "选择防丢警报系统铃声")
            putExtra(RingtoneManager.EXTRA_RINGTONE_SHOW_SILENT, false)
            putExtra(RingtoneManager.EXTRA_RINGTONE_SHOW_DEFAULT, true)
        }
        runCatching { ringtonePickerLauncher.launch(intent) }
    }

    @SuppressLint("MissingPermission")
    private fun launchCompanionDeviceAssociation() {
        if (!SystemContextHelper.hasBluetoothPermissions(this)) {
            requestCorePermissions()
            return
        }
        val cdm = getSystemService(Context.COMPANION_DEVICE_SERVICE) as? CompanionDeviceManager
        if (cdm == null) {
            Toast.makeText(this, "当前系统不支持 CompanionDeviceManager", Toast.LENGTH_SHORT).show()
            return
        }
        val filter = BluetoothDeviceFilter.Builder().build()
        val request = AssociationRequest.Builder()
            .addDeviceFilter(filter)
            .build()

        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                cdm.associate(
                    request,
                    mainExecutor,
                    object : CompanionDeviceManager.Callback() {
                        override fun onAssociationPending(intentSender: IntentSender) {
                            companionPairLauncher.launch(IntentSenderRequest.Builder(intentSender).build())
                        }

                        override fun onAssociationCreated(associationInfo: AssociationInfo) {
                            enableCompanionPresenceObservation()
                            refreshAuditAndService()
                            Toast.makeText(this@MainActivity, "已绑定伴随设备！", Toast.LENGTH_SHORT).show()
                        }

                        override fun onFailure(error: CharSequence?) {
                            Toast.makeText(this@MainActivity, "伴随绑定失败：${error ?: "未知错误"}", Toast.LENGTH_SHORT).show()
                        }
                    }
                )
            } else {
                @Suppress("DEPRECATION")
                cdm.associate(
                    request,
                    object : CompanionDeviceManager.Callback() {
                        @Deprecated("Deprecated in API 33")
                        override fun onDeviceFound(chooserLauncher: IntentSender) {
                            companionPairLauncher.launch(IntentSenderRequest.Builder(chooserLauncher).build())
                        }

                        override fun onFailure(error: CharSequence?) {
                            Toast.makeText(this@MainActivity, "伴随绑定失败：${error ?: "未知错误"}", Toast.LENGTH_SHORT).show()
                        }
                    },
                    null
                )
            }
        }.onFailure {
            Toast.makeText(this, "伴随配对启动失败：${it.localizedMessage}", Toast.LENGTH_SHORT).show()
        }
    }

    private fun enableCompanionPresenceObservation() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return
        val cdm = getSystemService(Context.COMPANION_DEVICE_SERVICE) as? CompanionDeviceManager ?: return
        val addrs = SystemContextHelper.getCompanionAssociatedAddresses(this)
        addrs.forEach { addr ->
            runCatching {
                @Suppress("DEPRECATION")
                cdm.startObservingDevicePresence(addr)
            }
        }
    }

    @SuppressLint("BatteryLife")
    private fun handleAuditAction(id: String) {
        when (id) {
            "bluetooth", "notification", "location" -> requestCorePermissions()
            "battery" -> {
                val intent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
                    data = Uri.parse("package:$packageName")
                }
                runCatching { startActivity(intent) }
                    .onFailure { SystemContextHelper.openAppDetailsSettings(this) }
            }
            "fullscreen" -> {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                    val intent = Intent(Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT).apply {
                        data = Uri.parse("package:$packageName")
                    }
                    runCatching { startActivity(intent) }.onFailure { SystemContextHelper.openAppDetailsSettings(this) }
                }
            }
            "dnd" -> runCatching { startActivity(Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS)) }
            "overlay" -> {
                val intent = Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION).apply {
                    data = Uri.parse("package:$packageName")
                }
                runCatching { startActivity(intent) }
            }
            "exact_alarm" -> {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    val intent = Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM).apply {
                        data = Uri.parse("package:$packageName")
                    }
                    runCatching { startActivity(intent) }
                }
            }
            "nls" -> runCatching { startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)) }
            "accessibility" -> runCatching { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
            "companion" -> launchCompanionDeviceAssociation()
            "adb_secure" -> copyAdbCommandsToClipboard()
        }
    }

    private fun copyAdbCommandsToClipboard() {
        val pkg = packageName
        val commands = """
            adb shell dumpsys deviceidle whitelist +$pkg
            adb shell cmd appops set $pkg RUN_IN_BACKGROUND allow
            adb shell cmd appops set $pkg RUN_ANY_IN_BACKGROUND allow
            adb shell cmd appops set $pkg START_FOREGROUND allow
            adb shell cmd appops set $pkg SYSTEM_ALERT_WINDOW allow
            adb shell cmd appops set $pkg USE_FULL_SCREEN_INTENT allow
            adb shell cmd appops set $pkg SCHEDULE_EXACT_ALARM allow
            adb shell am set-standby-bucket $pkg active
            adb shell pm grant $pkg android.permission.BLUETOOTH_CONNECT
            adb shell pm grant $pkg android.permission.BLUETOOTH_SCAN
            adb shell pm grant $pkg android.permission.POST_NOTIFICATIONS
            adb shell pm grant $pkg android.permission.ACCESS_FINE_LOCATION
            adb shell pm grant $pkg android.permission.WRITE_SECURE_SETTINGS
            adb shell cmd notification allow_dnd $pkg
            adb shell cmd notification allow_listener $pkg/com.wristguard.app.service.GuardNotificationListenerService
        """.trimIndent()
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        cm?.setPrimaryClip(ClipData.newPlainText("WristGuard ADB Commands", commands))
        Toast.makeText(this, "已复制一键 ADB 放权命令到剪贴板！", Toast.LENGTH_LONG).show()
    }

    private fun requestShizukuAuthorization() {
        val helper = ShizukuBluetoothManager(this) {}
        val status = helper.currentStatus()
        when (status) {
            com.wristguard.app.data.ShizukuStatus.NOT_INSTALLED -> {
                Toast.makeText(this, "未检测到 Shizuku，正在打开官方下载页", Toast.LENGTH_LONG).show()
                runCatching {
                    startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://shizuku.rikka.app/download/")))
                }
            }
            com.wristguard.app.data.ShizukuStatus.NOT_RUNNING -> {
                Toast.makeText(this, "Shizuku 已安装但未启动，正在为你打开 Shizuku", Toast.LENGTH_LONG).show()
                val launch = packageManager.getLaunchIntentForPackage(ShizukuBluetoothManager.SHIZUKU_PACKAGE)
                if (launch != null) {
                    runCatching { startActivity(launch) }
                }
            }
            com.wristguard.app.data.ShizukuStatus.UNAUTHORIZED -> {
                val ok = helper.requestPermission()
                if (!ok) {
                    Toast.makeText(this, "请在 Shizuku 的「已授权应用」中打开机守卫开关", Toast.LENGTH_LONG).show()
                    val launch = packageManager.getLaunchIntentForPackage(ShizukuBluetoothManager.SHIZUKU_PACKAGE)
                    if (launch != null) {
                        runCatching { startActivity(launch) }
                    }
                }
            }
            com.wristguard.app.data.ShizukuStatus.AUTHORIZED,
            com.wristguard.app.data.ShizukuStatus.BOUND -> {
                GuardForegroundService.sendCommand(this, GuardForegroundService.CMD_REQUEST_SHIZUKU_BIND)
                Toast.makeText(this, "Shizuku 已授权，正在挂载系统级蓝牙底层通道", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun queryDisplayName(uri: Uri): String? {
        return runCatching {
            contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) cursor.getString(0) else null
            }
        }.getOrNull()
    }
}

private enum class MainTab(val title: String, val icon: ImageVector) {
    HOME("哨兵", Icons.Rounded.Shield),
    CASE_GUARD("耳机盒", Icons.Rounded.Headphones),
    ALARM("警报", Icons.Rounded.NotificationsActive),
    RULES("防误报", Icons.Rounded.Tune),
    KEEPALIVE("保活", Icons.Rounded.HealthAndSafety)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun MainAppScaffold(
    auditReport: KeepAliveAuditReport,
    onRefreshAudit: () -> Unit,
    onRequestRuntimePermissions: () -> Unit,
    onPickSystemRingtone: () -> Unit,
    onPickCustomAudio: () -> Unit,
    onPairCompanionDevice: () -> Unit,
    onHandleAuditAction: (String) -> Unit,
    onOpenHonorStartupManager: () -> Unit,
    onCopyAdbCommands: () -> Unit,
    onRequestShizukuPermission: () -> Unit
) {
    val app = WristGuardApp.instance
    val scope = rememberCoroutineScope()
    val settings by app.settingsRepository.settingsFlow.collectAsState(initial = GuardSettings())
    val runtime by GuardStateHolder.state.collectAsState()
    val logs by app.eventLogRepository.logs.collectAsState()
    var selectedTab by remember { mutableIntStateOf(0) }

    LaunchedEffect(Unit) {
        GuardForegroundService.sendCommand(app, GuardForegroundService.CMD_REFRESH)
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    val tab = MainTab.entries[selectedTab]
                    Text(
                        text = if (tab == MainTab.HOME) "机守卫 · 全能蓝牙防丢哨兵" else "机守卫 · ${tab.title}",
                        fontWeight = FontWeight.Bold
                    )
                }
            )
        },
        bottomBar = {
            NavigationBar {
                MainTab.entries.forEachIndexed { index, tab ->
                    NavigationBarItem(
                        selected = selectedTab == index,
                        onClick = {
                            selectedTab = index
                            if (tab == MainTab.KEEPALIVE) onRefreshAudit()
                        },
                        icon = { Icon(tab.icon, contentDescription = tab.title) },
                        label = { Text(tab.title) }
                    )
                }
            }
        }
    ) { innerPadding ->
        Box(modifier = Modifier.padding(innerPadding)) {
            when (MainTab.entries[selectedTab]) {
                MainTab.HOME -> HomeScreen(
                    settings = settings,
                    runtime = runtime,
                    hasBluetoothPermission = SystemContextHelper.hasBluetoothPermissions(app),
                    onRequestPermissions = onRequestRuntimePermissions,
                    onToggleArmed = {
                        scope.launch {
                            var armed = true
                            app.settingsRepository.updateSettings { s ->
                                armed = !s.isArmed
                                s.copy(isArmed = armed, snoozeUntilMs = 0L)
                            }
                            if (!armed) app.alarmEngine.stopAlarm(manualDismiss = true, reason = "主界面暂停警戒")
                            app.eventLogRepository.add(
                                LogCategory.SYSTEM,
                                if (armed) "主界面开启警戒" else "主界面暂停警戒"
                            )
                            GuardForegroundService.sendCommand(app, GuardForegroundService.CMD_REFRESH)
                        }
                    },
                    onSnoozeMinutes = { mins ->
                        scope.launch {
                            val until = System.currentTimeMillis() + mins * 60_000L
                            app.settingsRepository.updateSettings { it.copy(isArmed = true, snoozeUntilMs = until) }
                            KeepAliveWatchdog.scheduleSnoozeResume(app, until)
                            app.eventLogRepository.add(LogCategory.SYSTEM, "开启临时小睡 $mins 分钟")
                            GuardForegroundService.sendCommand(app, GuardForegroundService.CMD_CANCEL_COUNTDOWN)
                        }
                    },
                    onCancelSnooze = {
                        scope.launch {
                            app.settingsRepository.updateSettings { it.copy(isArmed = true, snoozeUntilMs = 0L) }
                            app.eventLogRepository.add(LogCategory.SYSTEM, "提前结束小睡并恢复警戒")
                            GuardForegroundService.sendCommand(app, GuardForegroundService.CMD_REFRESH)
                        }
                    },
                    onStopAlarm = {
                        app.alarmEngine.stopAlarm(manualDismiss = true, reason = "主界面停止警报")
                        GuardForegroundService.sendCommand(app, GuardForegroundService.CMD_REFRESH)
                    },
                    onCancelCountdown = {
                        GuardForegroundService.sendCommand(app, GuardForegroundService.CMD_CANCEL_COUNTDOWN)
                    },
                    onTestAlarmNow = {
                        GuardForegroundService.sendCommand(app, GuardForegroundService.CMD_TEST_ALARM_NOW)
                    },
                    onTestLockScreenAlarm = {
                        Toast.makeText(app, "5秒后触发锁屏警报，请立即按电源键锁屏！", Toast.LENGTH_LONG).show()
                        GuardForegroundService.sendCommand(app, GuardForegroundService.CMD_TEST_ALARM_DELAYED) {
                            putExtra(GuardForegroundService.EXTRA_DELAY_SECONDS, 5)
                        }
                    },
                    onToggleWatchDevice = { dev ->
                        scope.launch {
                            app.settingsRepository.toggleWatchedDevice(dev.address, dev.name)
                            GuardForegroundService.sendCommand(app, GuardForegroundService.CMD_REFRESH)
                        }
                    },
                    onToggleMonitorAll = { all ->
                        scope.launch {
                            app.settingsRepository.updateSettings { it.copy(monitorAllDevices = all) }
                        }
                    },
                    onRefreshDevices = {
                        GuardForegroundService.sendCommand(app, GuardForegroundService.CMD_REFRESH)
                    },
                    onPairCompanionDevice = onPairCompanionDevice
                )

                MainTab.CASE_GUARD -> CaseGuardScreen(
                    settings = settings,
                    runtime = runtime,
                    onUpdateSettings = { transform ->
                        scope.launch {
                            app.settingsRepository.updateSettings(transform)
                            GuardForegroundService.sendCommand(app, GuardForegroundService.CMD_REFRESH)
                        }
                    },
                    onToggleTriggerEarbud = { addr, name ->
                        scope.launch {
                            app.settingsRepository.toggleCaseTriggerEarbud(addr, name)
                            GuardForegroundService.sendCommand(app, GuardForegroundService.CMD_REFRESH)
                        }
                    },
                    onStartNearProbe = {
                        GuardForegroundService.sendCommand(app, GuardForegroundService.CMD_CASE_PROBE_START_NEAR)
                    },
                    onStartFarProbe = {
                        GuardForegroundService.sendCommand(app, GuardForegroundService.CMD_CASE_PROBE_START_FAR)
                    },
                    onResetProbe = {
                        GuardForegroundService.sendCommand(app, GuardForegroundService.CMD_CASE_PROBE_RESET)
                    },
                    onBindNativeCandidate = { cand ->
                        scope.launch {
                            app.settingsRepository.bindCaseNativeSignature(
                                address = cand.address,
                                mfgId = cand.manufacturerId,
                                mfgPrefixHex = cand.manufacturerHexPrefix,
                                serviceUuid = cand.serviceUuid,
                                label = cand.title
                            )
                            app.eventLogRepository.add(
                                LogCategory.CASE_GUARD,
                                "已绑定耳机盒原生 BLE 指纹：${cand.title}",
                                cand.reason
                            )
                            Toast.makeText(app, "已绑定原生指纹：${cand.title}", Toast.LENGTH_SHORT).show()
                            GuardForegroundService.sendCommand(app, GuardForegroundService.CMD_REFRESH)
                        }
                    },
                    onClearNativeSignature = {
                        scope.launch {
                            app.settingsRepository.clearCaseNativeSignature()
                            GuardForegroundService.sendCommand(app, GuardForegroundService.CMD_REFRESH)
                        }
                    },
                    onToggleNearbyBleScan = { start ->
                        GuardForegroundService.sendCommand(
                            app,
                            if (start) GuardForegroundService.CMD_START_NEARBY_BLE_SCAN
                            else GuardForegroundService.CMD_STOP_NEARBY_BLE_SCAN
                        )
                    },
                    onBindCaseBeacon = { addr, name ->
                        scope.launch {
                            app.settingsRepository.bindCaseBeacon(addr, name)
                            app.eventLogRepository.add(
                                LogCategory.CASE_GUARD,
                                "已绑定耳机盒外置 BLE 信标：$name",
                                addr
                            )
                            Toast.makeText(app, "已绑定耳机盒信标：$name", Toast.LENGTH_SHORT).show()
                            GuardForegroundService.sendCommand(app, GuardForegroundService.CMD_REFRESH)
                        }
                    },
                    onClearCaseBeacon = {
                        scope.launch {
                            app.settingsRepository.clearCaseBeacon()
                            GuardForegroundService.sendCommand(app, GuardForegroundService.CMD_REFRESH)
                        }
                    },
                    onDismissCaseSession = {
                        GuardForegroundService.sendCommand(app, GuardForegroundService.CMD_DISMISS_CASE_SESSION)
                    },
                    onTestCaseAlert = {
                        Toast.makeText(app, "正在通过蓝牙耳机播报测试语音…", Toast.LENGTH_SHORT).show()
                        GuardForegroundService.sendCommand(app, GuardForegroundService.CMD_TEST_CASE_ALERT)
                    },
                    onTestClosedCaseAlert = {
                        Toast.makeText(app, "已触发合盖整盒防丢手机提醒试听", Toast.LENGTH_SHORT).show()
                        GuardForegroundService.sendCommand(app, GuardForegroundService.CMD_TEST_CLOSED_CASE_ALERT)
                    },
                    onRefreshDevices = {
                        GuardForegroundService.sendCommand(app, GuardForegroundService.CMD_REFRESH)
                    }
                )

                MainTab.ALARM -> AlarmSettingsScreen(
                    settings = settings,
                    onUpdateSettings = { transform ->
                        scope.launch { app.settingsRepository.updateSettings(transform) }
                    },
                    onPickSystemRingtone = onPickSystemRingtone,
                    onPickCustomAudio = onPickCustomAudio,
                    onTestAlarmNow = {
                        GuardForegroundService.sendCommand(app, GuardForegroundService.CMD_TEST_ALARM_NOW)
                    }
                )

                MainTab.RULES -> RulesSettingsScreen(
                    settings = settings,
                    runtime = runtime,
                    onUpdateSettings = { transform ->
                        scope.launch { app.settingsRepository.updateSettings(transform) }
                    },
                    onWatchDevice = { addr, name ->
                        scope.launch {
                            app.settingsRepository.addWatchedDevice(addr, name)
                            GuardForegroundService.sendCommand(app, GuardForegroundService.CMD_REFRESH)
                        }
                    },
                    onReprobeRssi = {
                        GuardForegroundService.sendCommand(app, GuardForegroundService.CMD_REPROBE_RSSI)
                    },
                    onAddRssiBeacon = { addr, name ->
                        scope.launch {
                            app.settingsRepository.addRssiBeacon(addr, name)
                            GuardForegroundService.sendCommand(app, GuardForegroundService.CMD_REFRESH)
                        }
                    },
                    onRemoveRssiBeacon = { addr ->
                        scope.launch {
                            app.settingsRepository.removeRssiBeacon(addr)
                            GuardForegroundService.sendCommand(app, GuardForegroundService.CMD_REFRESH)
                        }
                    },
                    onToggleNearbyBleScan = { start ->
                        GuardForegroundService.sendCommand(
                            app,
                            if (start) GuardForegroundService.CMD_START_NEARBY_BLE_SCAN
                            else GuardForegroundService.CMD_STOP_NEARBY_BLE_SCAN
                        )
                    },
                    onRequestShizukuPermission = onRequestShizukuPermission,
                    onRunShizukuDiagnostic = {
                        Toast.makeText(app, "正在读取系统蓝牙底层栈…", Toast.LENGTH_SHORT).show()
                        GuardForegroundService.sendCommand(app, GuardForegroundService.CMD_REQUEST_SHIZUKU_BIND)
                        GuardForegroundService.sendCommand(app, GuardForegroundService.CMD_RUN_SHIZUKU_DIAGNOSTIC)
                    }
                )

                MainTab.KEEPALIVE -> KeepAliveAndLogScreen(
                    settings = settings,
                    runtime = runtime,
                    auditReport = auditReport,
                    logs = logs,
                    onRefreshAudit = onRefreshAudit,
                    onHandleAuditAction = onHandleAuditAction,
                    onOpenHonorStartupManager = onOpenHonorStartupManager,
                    onCopyAdbCommands = onCopyAdbCommands,
                    onUpdateSettings = { transform ->
                        scope.launch { app.settingsRepository.updateSettings(transform) }
                    },
                    onClearLogs = {
                        scope.launch { app.eventLogRepository.clear() }
                    }
                )
            }
        }
    }
}
