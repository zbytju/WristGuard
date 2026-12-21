package com.wristguard.app.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.BluetoothSearching
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.GpsFixed
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.SignalCellularAlt
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.InputChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.wristguard.app.data.GuardRuntimeState
import com.wristguard.app.data.GuardSettings
import com.wristguard.app.data.RssiAlarmAction
import com.wristguard.app.data.RssiSmoothingMode
import com.wristguard.app.data.ShizukuStatus
import com.wristguard.app.data.UnlockedBehavior
import com.wristguard.app.engine.RssiPanelUiState
import com.wristguard.app.engine.resolveRssiPanelUiState
import com.wristguard.app.ui.components.ChipSelectorRow
import com.wristguard.app.ui.components.SectionCard
import com.wristguard.app.ui.components.SliderSettingRow
import com.wristguard.app.ui.components.SwitchSettingRow
import kotlin.math.roundToInt

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun RulesSettingsScreen(
    settings: GuardSettings,
    runtime: GuardRuntimeState,
    onUpdateSettings: ((GuardSettings) -> GuardSettings) -> Unit,
    onWatchDevice: (address: String, name: String) -> Unit = { _, _ -> },
    onReprobeRssi: () -> Unit = {},
    onAddRssiBeacon: (address: String, name: String) -> Unit = { _, _ -> },
    onRemoveRssiBeacon: (address: String) -> Unit = {},
    onToggleNearbyBleScan: (Boolean) -> Unit = {},
    onRequestShizukuPermission: () -> Unit = {},
    onRunShizukuDiagnostic: () -> Unit = {}
) {
    var manualWifiInput by remember { mutableStateOf("") }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        // 0. Bluetooth Signal Strength (RSSI) Proximity Alarm
        item {
            val rssiState = resolveRssiPanelUiState(settings, runtime)
            val liveDbm = (rssiState as? RssiPanelUiState.Live)?.dbm

            SectionCard(
                title = "蓝牙信号强度（RSSI）提前防丢",
                subtitle = "不等彻底断连，走出设定距离、信号低于阈值即触发预警或警报（双通道低功耗采集）"
            ) {
                SwitchSettingRow(
                    title = "启用蓝牙弱信号提前报警",
                    subtitle = when (rssiState) {
                        is RssiPanelUiState.Disabled ->
                            rssiState.connectedWatchedDevice?.let {
                                "已关闭弱信号采集（「${it.name}」仍受常规蓝牙断连防丢保护）"
                            } ?: "已关闭蓝牙弱信号提前报警，开启后将自动采集实时 dBm"
                        is RssiPanelUiState.Live ->
                            "当前「${rssiState.device.name}」实时信号：${rssiState.dbm} dBm（${rssiState.device.rssiSource ?: "BLE"}）"
                        is RssiPanelUiState.ConnectedProbing ->
                            "「${rssiState.device.name}」已连接，正在通过 GATT / 低功耗扫描采集实时 dBm"
                        is RssiPanelUiState.ConnectedUnavailable ->
                            "「${rssiState.device.name}」已连接，暂未获取到 BLE 信号（断连防丢仍正常工作，不会误报）"
                        is RssiPanelUiState.ConnectedButUnwatched ->
                            "已检测到「${rssiState.suggestedDevice.name}」已连接，但尚未在监控白名单中勾选"
                        RssiPanelUiState.BluetoothOff ->
                            "手机蓝牙未开启，开启蓝牙并连接监控手表后自动采集"
                        is RssiPanelUiState.WaitingForWatchedConnection ->
                            "已连接监控手表后自动采集实时 dBm 信号强度"
                    },
                    checked = settings.enableRssiMonitor,
                    onCheckedChange = { v -> onUpdateSettings { it.copy(enableRssiMonitor = v) } },
                    showDivider = settings.enableRssiMonitor
                )

                if (settings.enableRssiMonitor) {
                    Spacer(Modifier.height(10.dp))

                    // Live RSSI meter + honest connection diagnostic + 1-tap action/calibration
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(modifier = Modifier.padding(12.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    modifier = Modifier.weight(1f)
                                ) {
                                    Icon(
                                        Icons.Rounded.SignalCellularAlt,
                                        contentDescription = null,
                                        tint = when (rssiState) {
                                            is RssiPanelUiState.ConnectedButUnwatched -> Color(0xFFD97706)
                                            else -> MaterialTheme.colorScheme.primary
                                        },
                                        modifier = Modifier.size(18.dp)
                                    )
                                    Spacer(Modifier.width(6.dp))
                                    Text(
                                        text = when (rssiState) {
                                            is RssiPanelUiState.Disabled ->
                                                "弱信号监测未启用"
                                            is RssiPanelUiState.Live ->
                                                "实时信号：${rssiState.dbm} dBm (${rssiQualityLabel(rssiState.dbm)})"
                                            is RssiPanelUiState.ConnectedProbing ->
                                                "「${rssiState.device.name}」已连接 · 正在读取 RSSI..."
                                            is RssiPanelUiState.ConnectedUnavailable ->
                                                "「${rssiState.device.name}」已连接 · 暂无 BLE RSSI"
                                            is RssiPanelUiState.ConnectedButUnwatched ->
                                                "「${rssiState.suggestedDevice.name}」已连接，但未勾选监控"
                                            RssiPanelUiState.BluetoothOff ->
                                                "手机蓝牙当前未开启"
                                            is RssiPanelUiState.WaitingForWatchedConnection ->
                                                "等待已勾选的监控手表连接..."
                                        },
                                        style = MaterialTheme.typography.labelLarge,
                                        fontWeight = FontWeight.Bold
                                    )
                                }
                                Spacer(Modifier.width(8.dp))
                                Text(
                                    text = "阈值 ${settings.rssiThresholdDbm} dBm",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.primary
                                )
                            }

                            if (rssiState is RssiPanelUiState.ConnectedButUnwatched && rssiState.offlineWatchedCount > 0) {
                                Spacer(Modifier.height(4.dp))
                                Text(
                                    text = "当前勾选的 ${rssiState.offlineWatchedCount} 台设备均处于未连接状态，请先勾选实际在线的手表。",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            } else if (rssiState is RssiPanelUiState.ConnectedUnavailable) {
                                Spacer(Modifier.height(4.dp))
                                Text(
                                    text = "该手表当前通过经典蓝牙连接，暂未开放 BLE 信号强度读取；常规蓝牙断连防丢依然生效，且不会因无 RSSI 触发误报。",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }

                            Spacer(Modifier.height(8.dp))
                            val normalized = if (liveDbm != null) {
                                ((liveDbm + 100f) / 55f).coerceIn(0.05f, 1f)
                            } else 0f
                            val barColor = when {
                                liveDbm == null -> MaterialTheme.colorScheme.primary
                                liveDbm < settings.rssiThresholdDbm -> Color(0xFFEF4444)
                                liveDbm < settings.rssiThresholdDbm + settings.rssiHysteresisDbm -> Color(0xFFF59E0B)
                                else -> Color(0xFF10B981)
                            }
                            if (rssiState is RssiPanelUiState.ConnectedProbing) {
                                LinearProgressIndicator(
                                    color = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(7.dp)
                                        .clip(RoundedCornerShape(4.dp))
                                )
                            } else {
                                LinearProgressIndicator(
                                    progress = { normalized },
                                    color = barColor,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(7.dp)
                                        .clip(RoundedCornerShape(4.dp))
                                )
                            }

                            Spacer(Modifier.height(10.dp))
                            when (rssiState) {
                                is RssiPanelUiState.Live -> {
                                    FilledTonalButton(
                                        onClick = {
                                            val calibrated = rssiState.dbm.coerceIn(-100, -45)
                                            onUpdateSettings { it.copy(rssiThresholdDbm = calibrated) }
                                        },
                                        modifier = Modifier.fillMaxWidth(),
                                        shape = RoundedCornerShape(10.dp)
                                    ) {
                                        Icon(Icons.Rounded.GpsFixed, null, Modifier.size(16.dp))
                                        Spacer(Modifier.width(6.dp))
                                        Text(
                                            text = "一键校准：将当前距离 (${rssiState.dbm} dBm) 设为报警阈值",
                                            fontSize = 12.sp
                                        )
                                    }
                                }

                                is RssiPanelUiState.ConnectedButUnwatched -> {
                                    FilledTonalButton(
                                        onClick = {
                                            onWatchDevice(
                                                rssiState.suggestedDevice.address,
                                                rssiState.suggestedDevice.name
                                            )
                                        },
                                        modifier = Modifier.fillMaxWidth(),
                                        shape = RoundedCornerShape(10.dp)
                                    ) {
                                        Icon(Icons.Rounded.CheckCircle, null, Modifier.size(16.dp))
                                        Spacer(Modifier.width(6.dp))
                                        Text(
                                            text = "一键勾选监控「${rssiState.suggestedDevice.name}」并采集信号",
                                            fontSize = 12.sp
                                        )
                                    }
                                }

                                is RssiPanelUiState.ConnectedProbing,
                                is RssiPanelUiState.ConnectedUnavailable -> {
                                    OutlinedButton(
                                        onClick = onReprobeRssi,
                                        modifier = Modifier.fillMaxWidth(),
                                        shape = RoundedCornerShape(10.dp)
                                    ) {
                                        Icon(Icons.Rounded.Refresh, null, Modifier.size(16.dp))
                                        Spacer(Modifier.width(6.dp))
                                        Text(
                                            text = if (rssiState is RssiPanelUiState.ConnectedProbing) {
                                                "手表已连接，正在探测信号（点此立即重探）"
                                            } else {
                                                "重新探测手表 BLE 实时信号"
                                            },
                                            fontSize = 12.sp
                                        )
                                    }
                                }

                                is RssiPanelUiState.Disabled,
                                RssiPanelUiState.BluetoothOff,
                                is RssiPanelUiState.WaitingForWatchedConnection -> {
                                    FilledTonalButton(
                                        onClick = {},
                                        enabled = false,
                                        modifier = Modifier.fillMaxWidth(),
                                        shape = RoundedCornerShape(10.dp)
                                    ) {
                                        Icon(Icons.Rounded.GpsFixed, null, Modifier.size(16.dp))
                                        Spacer(Modifier.width(6.dp))
                                        Text(
                                            text = if (rssiState is RssiPanelUiState.BluetoothOff) {
                                                "请先开启手机蓝牙"
                                            } else {
                                                "请先连接并勾选要监控的手表"
                                            },
                                            fontSize = 12.sp
                                        )
                                    }
                                }
                            }
                        }
                    }

                    Spacer(Modifier.height(6.dp))

                    ChipSelectorRow(
                        title = "快捷距离预设",
                        subtitle = "数值越负表示距离越远（受墙体/口袋遮挡略有差异，建议用上方一键校准）",
                        options = listOf(
                            -72 to "近距 (-72 dBm · 约3~5m)",
                            -82 to "中距 (-82 dBm · 约6~10m)",
                            -90 to "远距 (-90 dBm · 约12~15m)"
                        ),
                        selected = settings.rssiThresholdDbm,
                        onSelect = { dbm -> onUpdateSettings { it.copy(rssiThresholdDbm = dbm) } }
                    )

                    SliderSettingRow(
                        title = "自定义信号报警阈值",
                        valueLabel = "${settings.rssiThresholdDbm} dBm",
                        subtitle = "平滑信号低于此值即开始计时（安全恢复线为 ${settings.rssiThresholdDbm + settings.rssiHysteresisDbm} dBm）",
                        value = settings.rssiThresholdDbm.toFloat(),
                        valueRange = -100f..-50f,
                        steps = 49,
                        onValueChange = { v -> onUpdateSettings { it.copy(rssiThresholdDbm = v.roundToInt()) } }
                    )

                    ChipSelectorRow(
                        title = "弱信号触发后的警报等级",
                        subtitle = settings.rssiAlarmAction.subtitle,
                        options = RssiAlarmAction.entries.map { it to it.label },
                        selected = settings.rssiAlarmAction,
                        onSelect = { act -> onUpdateSettings { it.copy(rssiAlarmAction = act) } }
                    )

                    if (settings.rssiAlarmAction == RssiAlarmAction.TWO_STAGE_ESCALATE) {
                        SliderSettingRow(
                            title = "分级升级等待时长",
                            valueLabel = "${settings.rssiEscalateAfterSeconds} 秒",
                            subtitle = "温和预警后若超过该秒数仍未走近手机，自动升级为全音量锁屏红屏警报",
                            value = settings.rssiEscalateAfterSeconds.toFloat(),
                            valueRange = 5f..30f,
                            steps = 24,
                            onValueChange = { v ->
                                onUpdateSettings { it.copy(rssiEscalateAfterSeconds = v.roundToInt()) }
                            }
                        )
                    }

                    SliderSettingRow(
                        title = "抗误报持续时间（连续低于阈值）",
                        valueLabel = "${settings.rssiHoldSeconds} 秒",
                        subtitle = "防止转身、进裤兜导致的瞬时信号跌落误报（推荐 5~8 秒）",
                        value = settings.rssiHoldSeconds.toFloat(),
                        valueRange = 1f..30f,
                        steps = 28,
                        onValueChange = { v -> onUpdateSettings { it.copy(rssiHoldSeconds = v.roundToInt()) } }
                    )

                    SliderSettingRow(
                        title = "滞回防反复触发缓冲（Hysteresis）",
                        valueLabel = "+${settings.rssiHysteresisDbm} dBm",
                        subtitle = "信号回升超过「阈值 + 缓冲」才算恢复安全，避免在边界反复触发",
                        value = settings.rssiHysteresisDbm.toFloat(),
                        valueRange = 2f..12f,
                        steps = 9,
                        onValueChange = { v -> onUpdateSettings { it.copy(rssiHysteresisDbm = v.roundToInt()) } }
                    )

                    ChipSelectorRow(
                        title = "抗人体遮挡平滑滤波等级",
                        subtitle = "越稳健越不容易因瞬间遮挡误报，略微增加 1~2 秒响应平滑时间",
                        options = RssiSmoothingMode.entries.map { it to it.label },
                        selected = settings.rssiSmoothingMode,
                        onSelect = { m -> onUpdateSettings { it.copy(rssiSmoothingMode = m) } }
                    )

                    ChipSelectorRow(
                        title = "RSSI 信号采样间隔",
                        subtitle = "默认 2 秒一次，GATT 通道下耗电微乎其微",
                        options = listOf(1 to "1秒", 2 to "2秒（推荐）", 3 to "3秒", 5 to "5秒", 10 to "10秒"),
                        selected = settings.rssiSampleIntervalSeconds,
                        onSelect = { sec -> onUpdateSettings { it.copy(rssiSampleIntervalSeconds = sec) } }
                    )

                    SwitchSettingRow(
                        title = "信号回升到安全区自动停止弱信号警报",
                        subtitle = "折返靠近手机、信号高于恢复线后自动解除警报并轻响确认",
                        checked = settings.rssiAutoStopOnRecovery,
                        onCheckedChange = { v -> onUpdateSettings { it.copy(rssiAutoStopOnRecovery = v) } }
                    )

                    SwitchSettingRow(
                        title = "复用场景防误报规则（可信 Wi-Fi / 充电 / 亮屏等）",
                        subtitle = "在家连着可信 Wi-Fi 或正拿着手机时，同样自动抑制弱信号误报",
                        checked = settings.rssiRespectSuppressionRules,
                        onCheckedChange = { v -> onUpdateSettings { it.copy(rssiRespectSuppressionRules = v) } },
                        showDivider = false
                    )
                }
            }
        }

        // 0.5. Four Independent Signal & Probing Channels + BLE Beacon Claiming
        item {
            SectionCard(
                title = "四大独立测距与探活通道",
                subtitle = "所有通道均可独立开关组合，支持随身 BLE 信标与手表经典断连并存互不冲突"
            ) {
                FilledTonalButton(
                    onClick = {
                        onUpdateSettings {
                            it.copy(
                                enableRssiMonitor = true,
                                enableRssiGattChannel = true,
                                rssiEnableScanFallback = true,
                                enableBeaconLostAlarm = true,
                                enableRssiShizukuChannel = true,
                                enableShizukuLstoEarlyAlarm = true,
                                enableClassicFastProbe = true,
                                classicProbeIntervalSeconds = 3,
                                gracePeriodSeconds = 2
                            )
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Text("一键开启「三方案满血协同」预设（极速探活 + 信标 + Shizuku LSTO）", fontSize = 12.sp)
                }
                Spacer(Modifier.height(8.dp))

                // Channel 1: BLE GATT
                SwitchSettingRow(
                    title = "通道 1 · 标准 BLE GATT 主动读 RSSI",
                    subtitle = "直接附着手表 BLE GATT 链路读取实时 dBm（最省电，需手表开放 BLE GATT）",
                    checked = settings.enableRssiGattChannel,
                    onCheckedChange = { v -> onUpdateSettings { it.copy(enableRssiGattChannel = v) } }
                )

                // Channel 2: BLE Scan + Independent Beacon Binding
                SwitchSettingRow(
                    title = "通道 2 · BLE 广播扫描与独立信标认领",
                    subtitle = "扫描手表副 BLE 广播，或绑定一个随身 BLE 防丢扣专门测距（与手表断连监控并存）",
                    checked = settings.rssiEnableScanFallback,
                    onCheckedChange = { v -> onUpdateSettings { it.copy(rssiEnableScanFallback = v) } },
                    showDivider = !settings.rssiEnableScanFallback
                )

                if (settings.rssiEnableScanFallback) {
                    Spacer(Modifier.height(6.dp))
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(modifier = Modifier.padding(12.dp)) {
                            Text(
                                text = "已绑定的独立 BLE 测距信标 / 副广播（${runtime.boundBeacons.size}）",
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.Bold
                            )
                            Spacer(Modifier.height(4.dp))
                            if (runtime.boundBeacons.isEmpty()) {
                                Text(
                                    text = "尚未绑定独立信标。如果手表仅走经典蓝牙无 BLE 信号，可点下方扫描绑定手表隐藏广播或随身 BLE 防丢扣。",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            } else {
                                runtime.boundBeacons.forEach { beacon ->
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(vertical = 4.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.SpaceBetween
                                    ) {
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(
                                                text = beacon.name,
                                                style = MaterialTheme.typography.bodyMedium,
                                                fontWeight = FontWeight.SemiBold
                                            )
                                            Text(
                                                text = buildString {
                                                    append(beacon.address)
                                                    if (beacon.rssiDbm != null && beacon.isActive) {
                                                        append(" · 实时 ${beacon.rssiDbm} dBm")
                                                    } else {
                                                        append(" · 等待广播")
                                                    }
                                                },
                                                style = MaterialTheme.typography.bodySmall,
                                                color = if (beacon.isActive) Color(0xFF059669) else MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        }
                                        IconButton(onClick = { onRemoveRssiBeacon(beacon.address) }) {
                                            Icon(Icons.Rounded.DeleteOutline, contentDescription = "解绑信标")
                                        }
                                    }
                                }

                                SwitchSettingRow(
                                    title = "信标广播消失超时也触发防丢警报",
                                    subtitle = "人走远后信标完全收不到广播时自动拉响警报",
                                    checked = settings.enableBeaconLostAlarm,
                                    onCheckedChange = { v -> onUpdateSettings { it.copy(enableBeaconLostAlarm = v) } },
                                    showDivider = false
                                )
                                if (settings.enableBeaconLostAlarm) {
                                    ChipSelectorRow(
                                        title = "信标失联超时",
                                        options = listOf(10 to "10秒", 20 to "20秒（推荐）", 30 to "30秒", 45 to "45秒"),
                                        selected = settings.beaconLostTimeoutSeconds,
                                        onSelect = { sec -> onUpdateSettings { it.copy(beaconLostTimeoutSeconds = sec) } },
                                        showDivider = false
                                    )
                                }
                            }

                            Spacer(Modifier.height(8.dp))
                            FilledTonalButton(
                                onClick = { onToggleNearbyBleScan(!runtime.isScanningNearbyBle) },
                                modifier = Modifier.fillMaxWidth(),
                                shape = RoundedCornerShape(10.dp)
                            ) {
                                Icon(Icons.Rounded.BluetoothSearching, null, Modifier.size(16.dp))
                                Spacer(Modifier.width(6.dp))
                                Text(
                                    text = if (runtime.isScanningNearbyBle) "正在扫描附近 BLE 广播（点此停止）"
                                    else "扫描附近 BLE 信标 / 防丢扣（部分手表连运动健康时会关闭 BLE 广播）",
                                    fontSize = 12.sp
                                )
                            }

                            if (runtime.isScanningNearbyBle) {
                                Spacer(Modifier.height(6.dp))
                                LinearProgressIndicator(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(4.dp)
                                        .clip(RoundedCornerShape(2.dp))
                                )
                            }

                            if (runtime.nearbyBleDevices.isNotEmpty()) {
                                Spacer(Modifier.height(8.dp))
                                Text(
                                    text = "附近 BLE 广播（按信号由近到远，点右侧绑定）：",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                Spacer(Modifier.height(4.dp))
                                val boundSet = settings.rssiBeaconAddresses.map { it.uppercase() }.toSet()
                                runtime.nearbyBleDevices.take(8).forEach { dev ->
                                    val alreadyBound = boundSet.contains(dev.address.uppercase())
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(vertical = 4.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.SpaceBetween
                                    ) {
                                        Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                                            Text(
                                                text = "${dev.name}  (${dev.rssiDbm} dBm)",
                                                style = MaterialTheme.typography.bodySmall,
                                                fontWeight = FontWeight.SemiBold
                                            )
                                            Text(
                                                text = "${dev.vendorLabel} · ${dev.address}",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        }
                                        OutlinedButton(
                                            onClick = {
                                                if (alreadyBound) onRemoveRssiBeacon(dev.address)
                                                else onAddRssiBeacon(dev.address, dev.name)
                                            },
                                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp)
                                        ) {
                                            Text(if (alreadyBound) "已绑" else "绑定", fontSize = 12.sp)
                                        }
                                    }
                                }
                            }
                        }
                    }
                    Spacer(Modifier.height(10.dp))
                    HorizontalDivider(color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.65f))
                }

                // Channel 3: Shizuku System-Level Bluetooth Stack
                SwitchSettingRow(
                    title = "通道 3 · Shizuku 系统级蓝牙底层通道",
                    subtitle = "当前状态：${runtime.shizukuStatus.label}（免 Root 读取系统蓝牙栈信息、发现手表隐藏副 BLE 地址与底层 RSSI）",
                    checked = settings.enableRssiShizukuChannel,
                    onCheckedChange = { v -> onUpdateSettings { it.copy(enableRssiShizukuChannel = v) } },
                    showDivider = !settings.enableRssiShizukuChannel
                )

                if (settings.enableRssiShizukuChannel) {
                    Spacer(Modifier.height(6.dp))
                    SwitchSettingRow(
                        title = "芯片 Approach LSTO 预断连提前预警（支持 BQR 芯片）",
                        subtitle = "当蓝牙芯片在彻底断连前几秒上报 Approach LSTO 时，立即触发提前预警/警报",
                        checked = settings.enableShizukuLstoEarlyAlarm,
                        onCheckedChange = { v -> onUpdateSettings { it.copy(enableShizukuLstoEarlyAlarm = v) } },
                        showDivider = false
                    )
                    Spacer(Modifier.height(4.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        FilledTonalButton(
                            onClick = onRequestShizukuPermission,
                            modifier = Modifier.weight(1f),
                            shape = RoundedCornerShape(10.dp)
                        ) {
                            Icon(Icons.Rounded.Security, null, Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text(
                                text = when (runtime.shizukuStatus) {
                                    ShizukuStatus.BOUND -> "Shizuku 已挂载"
                                    ShizukuStatus.UNAUTHORIZED -> "请求 Shizuku 授权"
                                    else -> "连接 Shizuku"
                                },
                                fontSize = 12.sp,
                                maxLines = 1
                            )
                        }
                        OutlinedButton(
                            onClick = onRunShizukuDiagnostic,
                            enabled = !runtime.isRunningShizukuDiagnostic,
                            modifier = Modifier.weight(1f),
                            shape = RoundedCornerShape(10.dp)
                        ) {
                            Text(
                                text = if (runtime.isRunningShizukuDiagnostic) "诊断中..." else "诊断手表蓝牙栈",
                                fontSize = 12.sp,
                                maxLines = 1
                            )
                        }
                    }
                    if (!runtime.shizukuDiagnosticSummary.isNullOrBlank()) {
                        Spacer(Modifier.height(8.dp))
                        Surface(
                            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(
                                text = runtime.shizukuDiagnosticSummary,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(10.dp)
                            )
                        }
                    }
                    Spacer(Modifier.height(10.dp))
                    HorizontalDivider(color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.65f))
                }

                // Channel 4: Classic Bluetooth Fast Disconnect Probing
                val activeClassicRttText = runtime.classicProbeRttMs.entries.firstOrNull()?.let { (_, rtt) ->
                    " · 实时主动探活 RTT ${rtt}ms"
                } ?: ""
                SwitchSettingRow(
                    title = "通道 4 · 经典蓝牙主动心跳探活",
                    subtitle = "专为双模手表经典蓝牙优化：周期唤醒 Sniff 休眠链路、实测链路响应延迟并加速远距离掉线感知$activeClassicRttText",
                    checked = settings.enableClassicFastProbe,
                    onCheckedChange = { v -> onUpdateSettings { it.copy(enableClassicFastProbe = v) } },
                    showDivider = false
                )

                if (settings.enableClassicFastProbe) {
                    ChipSelectorRow(
                        title = "经典蓝牙探活巡检周期",
                        subtitle = "越小断连感知越快（建议 3~5 秒）",
                        options = listOf(3 to "3秒（极速）", 5 to "5秒（推荐）", 8 to "8秒", 10 to "10秒"),
                        selected = settings.classicProbeIntervalSeconds,
                        onSelect = { sec -> onUpdateSettings { it.copy(classicProbeIntervalSeconds = sec) } },
                        showDivider = false
                    )
                    Spacer(Modifier.height(4.dp))
                    OutlinedButton(
                        onClick = { onUpdateSettings { it.copy(gracePeriodSeconds = 2) } },
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(10.dp)
                    ) {
                        Text("配合使用：一键将断连防抖设为 2 秒极速响应", fontSize = 12.sp)
                    }
                }
            }
        }

        // 1. Grace Period & Dual-mode Anti-Jitter
        item {
            SectionCard(
                title = "断连防抖与双模蓝牙优化",
                subtitle = "消除短时间穿墙走动、信号抖动或单通道重连造成的误报"
            ) {
                SliderSettingRow(
                    title = "断连防抖延迟（重连宽限期）",
                    valueLabel = if (settings.gracePeriodSeconds == 0) "0 秒（立刻响）" else "${settings.gracePeriodSeconds} 秒",
                    subtitle = "设备断开后等待该时长，期间重连则静默取消警报（建议 5~10 秒）",
                    value = settings.gracePeriodSeconds.toFloat(),
                    valueRange = 0f..60f,
                    steps = 59,
                    onValueChange = { v -> onUpdateSettings { it.copy(gracePeriodSeconds = v.roundToInt()) } }
                )

                SwitchSettingRow(
                    title = "防抖倒计时在通知栏实时提示",
                    subtitle = "在通知栏显示剩余秒数，并支持一键取消本次警报",
                    checked = settings.showCountdownNotification,
                    onCheckedChange = { v -> onUpdateSettings { it.copy(showCountdownNotification = v) } }
                )

                SwitchSettingRow(
                    title = "双模全通道断连才报警（适配双模智能手表）",
                    subtitle = "通话蓝牙(HFP)偶发断开但低功耗蓝牙(BLE)仍在线时，不误报",
                    checked = settings.requireAllChannelsDisconnected,
                    onCheckedChange = { v -> onUpdateSettings { it.copy(requireAllChannelsDisconnected = v) } }
                )

                SliderSettingRow(
                    title = "手动关闭警报后的防重触冷却期",
                    valueLabel = if (settings.alarmCooldownSeconds == 0) "关闭" else "${settings.alarmCooldownSeconds} 秒",
                    subtitle = "手动关掉警报后，在此时间内蓝牙波动不会立刻再次拉响",
                    value = settings.alarmCooldownSeconds.toFloat(),
                    valueRange = 0f..120f,
                    steps = 23,
                    onValueChange = { v ->
                        onUpdateSettings { it.copy(alarmCooldownSeconds = (v / 5f).roundToInt() * 5) }
                    },
                    showDivider = false
                )
            }
        }

        // 2. Screen & Phone State Rules
        item {
            SectionCard(
                title = "屏幕与系统状态防误报",
                subtitle = "你正在使用手机、充电、通话或主动关闭蓝牙时智能抑制误报"
            ) {
                SwitchSettingRow(
                    title = "仅锁屏/熄屏状态下触发警报",
                    subtitle = "开启后，只要手机处于亮屏解锁使用状态就绝不拉响大音量警报",
                    checked = settings.onlyTriggerWhenLocked,
                    onCheckedChange = { v -> onUpdateSettings { it.copy(onlyTriggerWhenLocked = v) } }
                )

                if (!settings.onlyTriggerWhenLocked) {
                    ChipSelectorRow(
                        title = "手机已解锁使用时的断连策略",
                        subtitle = "当你正拿着手机刷视频/聊天时手表断连该如何处理",
                        options = UnlockedBehavior.entries.map { it to it.label },
                        selected = settings.unlockedBehavior,
                        onSelect = { b -> onUpdateSettings { it.copy(unlockedBehavior = b) } }
                    )
                }

                SwitchSettingRow(
                    title = "手机主动关闭蓝牙时不误报",
                    subtitle = "当你手动在控制中心关闭蓝牙开关时自动跳过报警",
                    checked = settings.ignoreManualBluetoothOff,
                    onCheckedChange = { v -> onUpdateSettings { it.copy(ignoreManualBluetoothOff = v) } }
                )

                SwitchSettingRow(
                    title = "飞行模式开启时不误报",
                    subtitle = "开启飞行模式（登机/夜间断网）自动暂停报警",
                    checked = settings.ignoreAirplaneMode,
                    onCheckedChange = { v -> onUpdateSettings { it.copy(ignoreAirplaneMode = v) } }
                )

                SwitchSettingRow(
                    title = "手机充电时自动暂停警报",
                    subtitle = "适合晚上床头充电或摘下手表充电，避免在家走动响铃",
                    checked = settings.pauseWhileCharging,
                    onCheckedChange = { v -> onUpdateSettings { it.copy(pauseWhileCharging = v) } }
                )

                SwitchSettingRow(
                    title = "正在通话时暂停警报",
                    subtitle = "接打电话或语音通话中不打断通话体验",
                    checked = settings.pauseDuringPhoneCall,
                    onCheckedChange = { v -> onUpdateSettings { it.copy(pauseDuringPhoneCall = v) } },
                    showDivider = false
                )
            }
        }

        // 3. Trusted Wi-Fi Whitelist
        item {
            SectionCard(
                title = "可信 Wi-Fi 安全区白名单",
                subtitle = "连着家里或办公室指定 Wi-Fi 时自动暂停报警，走出门断开 Wi-Fi 自动恢复警戒"
            ) {
                SwitchSettingRow(
                    title = "启用可信 Wi-Fi 自动暂停",
                    subtitle = runtime.currentWifiSsid?.let { "当前已连 Wi-Fi：$it" }
                        ?: "当前未检测到 Wi-Fi（需授予精确定位权限以读取 SSID）",
                    checked = settings.enableTrustedWifi,
                    onCheckedChange = { v -> onUpdateSettings { it.copy(enableTrustedWifi = v) } },
                    showDivider = settings.enableTrustedWifi
                )

                if (settings.enableTrustedWifi) {
                    Spacer(Modifier.height(8.dp))
                    if (!runtime.currentWifiSsid.isNullOrBlank()) {
                        FilledTonalButton(
                            onClick = {
                                val ssid = runtime.currentWifiSsid
                                onUpdateSettings { s -> s.copy(trustedWifiSsids = s.trustedWifiSsids + ssid) }
                            },
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(12.dp)
                        ) {
                            Icon(Icons.Rounded.Wifi, null, Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("一键添加当前 Wi-Fi「${runtime.currentWifiSsid}」")
                        }
                        Spacer(Modifier.height(10.dp))
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        OutlinedTextField(
                            value = manualWifiInput,
                            onValueChange = { manualWifiInput = it },
                            label = { Text("手动输入 Wi-Fi 名称 (SSID)") },
                            singleLine = true,
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier.weight(1f)
                        )
                        Spacer(Modifier.width(8.dp))
                        IconButton(
                            onClick = {
                                val clean = manualWifiInput.trim()
                                if (clean.isNotEmpty()) {
                                    onUpdateSettings { s -> s.copy(trustedWifiSsids = s.trustedWifiSsids + clean) }
                                    manualWifiInput = ""
                                }
                            }
                        ) {
                            Icon(Icons.Rounded.Add, contentDescription = "添加")
                        }
                    }

                    if (settings.trustedWifiSsids.isNotEmpty()) {
                        Spacer(Modifier.height(10.dp))
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            settings.trustedWifiSsids.sorted().forEach { ssid ->
                                InputChip(
                                    selected = ssid.equals(runtime.currentWifiSsid, ignoreCase = true),
                                    onClick = {
                                        onUpdateSettings { s -> s.copy(trustedWifiSsids = s.trustedWifiSsids - ssid) }
                                    },
                                    label = { Text(ssid) },
                                    trailingIcon = {
                                        Icon(Icons.Rounded.Close, contentDescription = "移除", Modifier.size(16.dp))
                                    }
                                )
                            }
                        }
                    }
                }
            }
        }

        // 4. Quiet Hours Schedule
        item {
            SectionCard(
                title = "免打扰时段计划",
                subtitle = "支持跨午夜时段（例如每天 23:00 至次日 07:00 自动暂停报警）"
            ) {
                SwitchSettingRow(
                    title = "启用定时免打扰",
                    subtitle = "当前设定：${formatMinutes(settings.quietStartMinutes)} - ${formatMinutes(settings.quietEndMinutes)}",
                    checked = settings.enableQuietHours,
                    onCheckedChange = { v -> onUpdateSettings { it.copy(enableQuietHours = v) } },
                    showDivider = settings.enableQuietHours
                )

                if (settings.enableQuietHours) {
                    Spacer(Modifier.height(10.dp))
                    TimeAdjustRow(
                        label = "开始时间",
                        minutes = settings.quietStartMinutes,
                        onAdjust = { delta ->
                            onUpdateSettings { s ->
                                val next = (s.quietStartMinutes + delta + 1440) % 1440
                                s.copy(quietStartMinutes = next)
                            }
                        }
                    )
                    Spacer(Modifier.height(8.dp))
                    TimeAdjustRow(
                        label = "结束时间",
                        minutes = settings.quietEndMinutes,
                        onAdjust = { delta ->
                            onUpdateSettings { s ->
                                val next = (s.quietEndMinutes + delta + 1440) % 1440
                                s.copy(quietEndMinutes = next)
                            }
                        }
                    )
                }
            }
        }

        item { Spacer(Modifier.height(16.dp)) }
    }
}

@Composable
private fun TimeAdjustRow(
    label: String,
    minutes: Int,
    onAdjust: (Int) -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(
            text = "$label：${formatMinutes(minutes)}",
            style = MaterialTheme.typography.bodyLarge,
            fontWeight = FontWeight.SemiBold
        )
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            OutlinedButton(
                onClick = { onAdjust(-60) },
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
            ) { Text("-1时") }
            OutlinedButton(
                onClick = { onAdjust(-15) },
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
            ) { Text("-15分") }
            OutlinedButton(
                onClick = { onAdjust(15) },
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
            ) { Text("+15分") }
            OutlinedButton(
                onClick = { onAdjust(60) },
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
            ) { Text("+1时") }
        }
    }
}

private fun formatMinutes(totalMinutes: Int): String {
    val safe = ((totalMinutes % 1440) + 1440) % 1440
    val h = safe / 60
    val m = safe % 60
    return String.format("%02d:%02d", h, m)
}

private fun rssiQualityLabel(dbm: Int): String = when {
    dbm >= -62 -> "极近 · 信号极强"
    dbm >= -74 -> "近距离 · 信号良好"
    dbm >= -84 -> "中距离 · 信号一般"
    dbm >= -92 -> "较远 · 信号偏弱"
    else -> "极弱 · 即将断连"
}
