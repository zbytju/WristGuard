package com.wristguard.app.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Bluetooth
import androidx.compose.material.icons.rounded.BluetoothConnected
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.NotificationsActive
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.Snooze
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material.icons.rounded.Watch
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.wristguard.app.data.BluetoothDeviceUiInfo
import com.wristguard.app.data.GuardRuntimeState
import com.wristguard.app.data.GuardSettings
import com.wristguard.app.data.RssiProbeState
import com.wristguard.app.ui.components.SectionCard
import com.wristguard.app.ui.components.SwitchSettingRow

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun HomeScreen(
    settings: GuardSettings,
    runtime: GuardRuntimeState,
    hasBluetoothPermission: Boolean,
    onRequestPermissions: () -> Unit,
    onToggleArmed: () -> Unit,
    onSnoozeMinutes: (Int) -> Unit,
    onCancelSnooze: () -> Unit,
    onStopAlarm: () -> Unit,
    onCancelCountdown: () -> Unit,
    onTestAlarmNow: () -> Unit,
    onTestLockScreenAlarm: () -> Unit,
    onToggleWatchDevice: (BluetoothDeviceUiInfo) -> Unit,
    onToggleMonitorAll: (Boolean) -> Unit,
    onRefreshDevices: () -> Unit,
    onPairCompanionDevice: () -> Unit
) {
    val now = System.currentTimeMillis()
    val snoozed = settings.isSnoozed(now)
    val isRinging = runtime.activeAlarmDeviceName != null
    val isCountdown = runtime.countdownDeviceName != null && runtime.countdownRemainingSec > 0
    val watchedSet = settings.watchedAddresses.map { it.uppercase() }.toSet()
    val effectiveWatchedDevices = if (settings.monitorAllDevices) {
        runtime.knownDevices
    } else {
        runtime.knownDevices.filter { watchedSet.contains(it.address.uppercase()) }
    }
    val liveConnectedWatchedCount = effectiveWatchedDevices.count { it.isConnected }
    val liveTotalWatchedCount = effectiveWatchedDevices.size

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        // 1. Hero Shield Card
        item {
            val gradientColors = when {
                isRinging -> listOf(Color(0xFFB91C1C), Color(0xFF7F1D1D))
                isCountdown -> listOf(Color(0xFFD97706), Color(0xFF92400E))
                !settings.isArmed -> listOf(Color(0xFF334155), Color(0xFF1E293B))
                snoozed -> listOf(Color(0xFF0284C7), Color(0xFF1E3A8A))
                else -> listOf(Color(0xFF059669), Color(0xFF065F46))
            }

            Card(
                shape = RoundedCornerShape(24.dp),
                elevation = CardDefaults.cardElevation(defaultElevation = 4.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(Brush.linearGradient(gradientColors))
                        .padding(20.dp)
                ) {
                    Column {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Box(
                                    modifier = Modifier
                                        .size(48.dp)
                                        .clip(CircleShape)
                                        .background(Color.White.copy(alpha = 0.2f)),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Icon(
                                        imageVector = when {
                                            isRinging -> Icons.Rounded.Warning
                                            snoozed -> Icons.Rounded.Snooze
                                            else -> Icons.Rounded.Shield
                                        },
                                        contentDescription = null,
                                        tint = Color.White,
                                        modifier = Modifier.size(28.dp)
                                    )
                                }
                                Spacer(Modifier.width(14.dp))
                                Column {
                                    Text(
                                        text = when {
                                            isRinging -> "防丢警报正在响铃！"
                                            isCountdown -> "防抖倒计时 ${runtime.countdownRemainingSec} 秒"
                                            !settings.isArmed -> "警戒已暂停"
                                            snoozed -> {
                                                val mins = ((settings.snoozeUntilMs - now) / 60_000L).coerceAtLeast(1L)
                                                "小睡暂停中（余 ${mins} 分）"
                                            }
                                            else -> "机守卫 · 全天候布防中"
                                        },
                                        color = Color.White,
                                        fontSize = 20.sp,
                                        fontWeight = FontWeight.ExtraBold
                                    )
                                    Spacer(Modifier.height(2.dp))
                                    Text(
                                        text = when {
                                            isRinging -> if (runtime.activeAlarmIsRssi) {
                                                "${runtime.activeAlarmDeviceName} 信号持续过弱"
                                            } else {
                                                "${runtime.activeAlarmDeviceName} 已断开连接"
                                            }
                                            isCountdown -> "${runtime.countdownDeviceName} 断开，重连将自动取消"
                                            runtime.rssiWarningStatusText != null && settings.isArmed && !snoozed ->
                                                "${runtime.rssiWarningDeviceName ?: "手表"} · ${runtime.rssiWarningStatusText}"
                                            !runtime.isBluetoothEnabled -> "手机蓝牙当前处于关闭状态"
                                            runtime.suppressionStatus != null && settings.isArmed && !snoozed ->
                                                "场景规则生效：${runtime.suppressionStatus}"
                                            liveConnectedWatchedCount > 0 ->
                                                "当前 ${liveConnectedWatchedCount}/${liveTotalWatchedCount} 台监控设备在线 · 后台常驻运行"
                                            else -> "后台服务运行中 · 请在下方勾选要监控的手表"
                                        },
                                        color = Color.White.copy(alpha = 0.88f),
                                        style = MaterialTheme.typography.bodySmall
                                    )
                                }
                            }
                        }

                        Spacer(Modifier.height(16.dp))

                        Row(
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            when {
                                isRinging -> {
                                    Button(
                                        onClick = onStopAlarm,
                                        colors = ButtonDefaults.buttonColors(
                                            containerColor = Color.White,
                                            contentColor = Color(0xFF991B1B)
                                        ),
                                        shape = RoundedCornerShape(14.dp),
                                        modifier = Modifier.weight(1f)
                                    ) {
                                        Text("立即停止警报", fontWeight = FontWeight.ExtraBold)
                                    }
                                }
                                isCountdown -> {
                                    Button(
                                        onClick = onCancelCountdown,
                                        colors = ButtonDefaults.buttonColors(
                                            containerColor = Color.White,
                                            contentColor = Color(0xFF92400E)
                                        ),
                                        shape = RoundedCornerShape(14.dp),
                                        modifier = Modifier.weight(1f)
                                    ) {
                                        Text("取消本次倒计时", fontWeight = FontWeight.Bold)
                                    }
                                }
                                snoozed -> {
                                    Button(
                                        onClick = onCancelSnooze,
                                        colors = ButtonDefaults.buttonColors(
                                            containerColor = Color.White,
                                            contentColor = Color(0xFF1E3A8A)
                                        ),
                                        shape = RoundedCornerShape(14.dp),
                                        modifier = Modifier.weight(1f)
                                    ) {
                                        Text("立即恢复警戒", fontWeight = FontWeight.Bold)
                                    }
                                }
                                else -> {
                                    Button(
                                        onClick = onToggleArmed,
                                        colors = ButtonDefaults.buttonColors(
                                            containerColor = Color.White,
                                            contentColor = if (settings.isArmed) Color(0xFF065F46) else Color(0xFF1E293B)
                                        ),
                                        shape = RoundedCornerShape(14.dp),
                                        modifier = Modifier.weight(1f)
                                    ) {
                                        Text(
                                            text = if (settings.isArmed) "暂停警戒" else "一键启用警戒",
                                            fontWeight = FontWeight.Bold
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        // 2. Permission Alert Banner if Bluetooth permission missing
        if (!hasBluetoothPermission) {
            item {
                Card(
                    shape = RoundedCornerShape(18.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer)
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(16.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                            Text(
                                "需要蓝牙与通知权限",
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.onErrorContainer
                            )
                            Text(
                                "授予权限后即可实时识别智能手表 / 手环连接状态并常驻通知栏",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onErrorContainer
                            )
                        }
                        Button(onClick = onRequestPermissions) {
                            Text("立即授权")
                        }
                    }
                }
            }
        }

        // 3. Quick Snooze & Lock-Screen Test Tools
        item {
            SectionCard(
                title = "快捷控制与实测演练",
                subtitle = "通知栏也提供一键暂停与小睡按钮；推荐先用「5秒锁屏测试」验证锁屏响铃效果"
            ) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    AssistChip(
                        onClick = { onSnoozeMinutes(15) },
                        label = { Text("小睡 15 分钟") },
                        leadingIcon = { Icon(Icons.Rounded.Snooze, null, Modifier.size(18.dp)) }
                    )
                    AssistChip(
                        onClick = { onSnoozeMinutes(30) },
                        label = { Text("小睡 30 分钟") },
                        leadingIcon = { Icon(Icons.Rounded.Snooze, null, Modifier.size(18.dp)) }
                    )
                    AssistChip(
                        onClick = { onSnoozeMinutes(60) },
                        label = { Text("小睡 1 小时") },
                        leadingIcon = { Icon(Icons.Rounded.Snooze, null, Modifier.size(18.dp)) }
                    )
                }

                Spacer(Modifier.height(12.dp))

                Row(
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    FilledTonalButton(
                        onClick = onTestLockScreenAlarm,
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(14.dp)
                    ) {
                        Icon(Icons.Rounded.NotificationsActive, null, Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("5秒锁屏测试", fontWeight = FontWeight.SemiBold)
                    }
                    OutlinedButton(
                        onClick = onTestAlarmNow,
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(14.dp)
                    ) {
                        Text("立即试响", fontWeight = FontWeight.SemiBold)
                    }
                }
            }
        }

        // 4. Bluetooth Device Whitelist Section
        item {
            SectionCard(
                title = "监控蓝牙设备列表",
                subtitle = "支持经典蓝牙与 BLE 双模智能穿戴设备"
            ) {
                SwitchSettingRow(
                    title = "监控所有已连接蓝牙设备",
                    subtitle = "关闭时仅监控下方勾选的白名单设备（推荐关闭，避免摘耳机误报）",
                    checked = settings.monitorAllDevices,
                    onCheckedChange = onToggleMonitorAll,
                    showDivider = false
                )

                Spacer(Modifier.height(8.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    FilledTonalButton(
                        onClick = onPairCompanionDevice,
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        Icon(Icons.Rounded.Link, null, Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("硬件级伴随绑定", maxLines = 1)
                    }
                    IconButton(onClick = onRefreshDevices) {
                        Icon(Icons.Rounded.Refresh, contentDescription = "刷新设备")
                    }
                }
            }
        }

        if (runtime.knownDevices.isEmpty()) {
            item {
                Card(
                    shape = RoundedCornerShape(18.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(24.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Icon(
                            Icons.Rounded.Bluetooth,
                            contentDescription = null,
                            modifier = Modifier.size(40.dp),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Spacer(Modifier.height(8.dp))
                        Text(
                            "未发现已配对或已连接的蓝牙设备",
                            fontWeight = FontWeight.SemiBold
                        )
                        Spacer(Modifier.height(4.dp))
                        Text(
                            "请确认手机蓝牙已开启，并且智能手表 / 手环已与手机配对或连接",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        } else {
            items(runtime.knownDevices, key = { it.address }) { device ->
                val isWatchedNow = watchedSet.contains(device.address.uppercase())
                BluetoothDeviceCard(
                    device = device.copy(isWatched = isWatchedNow),
                    isCompanionLinked = runtime.companionAssociatedAddresses.contains(device.address),
                    monitorAll = settings.monitorAllDevices,
                    rssiThresholdDbm = if (settings.enableRssiMonitor) settings.rssiThresholdDbm else null,
                    onToggle = { onToggleWatchDevice(device) }
                )
            }
        }

        if (runtime.boundBeacons.isNotEmpty()) {
            item {
                SectionCard(
                    title = "已绑定随身 BLE 测距信标（双保险）",
                    subtitle = "与上方手表经典蓝牙断连监控并存，提供实时近距离 dBm 测距"
                ) {
                    runtime.boundBeacons.forEach { beacon ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = beacon.name,
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.Bold
                                )
                                Text(
                                    text = "${beacon.address} · ${beacon.rssiSource ?: "BLE信标"}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Surface(
                                shape = RoundedCornerShape(999.dp),
                                color = if (beacon.isActive && beacon.rssiDbm != null) {
                                    Color(0xFF10B981).copy(alpha = 0.16f)
                                } else {
                                    MaterialTheme.colorScheme.surfaceVariant
                                }
                            ) {
                                Text(
                                    text = if (beacon.isActive && beacon.rssiDbm != null) "${beacon.rssiDbm} dBm" else "等待广播",
                                    color = if (beacon.isActive && beacon.rssiDbm != null) Color(0xFF059669)
                                    else MaterialTheme.colorScheme.onSurfaceVariant,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Bold,
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                                )
                            }
                        }
                    }
                }
            }
        }

        item { Spacer(Modifier.height(16.dp)) }
    }
}

@Composable
private fun BluetoothDeviceCard(
    device: BluetoothDeviceUiInfo,
    isCompanionLinked: Boolean,
    monitorAll: Boolean,
    rssiThresholdDbm: Int?,
    onToggle: () -> Unit
) {
    val activeHighlight = device.isWatched || monitorAll
    Card(
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(
            containerColor = if (activeHighlight) {
                MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.35f)
            } else {
                MaterialTheme.colorScheme.surface
            }
        ),
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onToggle)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(44.dp)
                    .clip(CircleShape)
                    .background(
                        if (device.isConnected) Color(0xFF10B981).copy(alpha = 0.18f)
                        else MaterialTheme.colorScheme.surfaceVariant
                    ),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = when {
                        device.isWatchLikely -> Icons.Rounded.Watch
                        device.isConnected -> Icons.Rounded.BluetoothConnected
                        else -> Icons.Rounded.Bluetooth
                    },
                    contentDescription = null,
                    tint = if (device.isConnected) Color(0xFF10B981) else MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            Spacer(Modifier.width(12.dp))

            Column(modifier = Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = device.name,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                    Spacer(Modifier.width(6.dp))
                    Surface(
                        shape = RoundedCornerShape(999.dp),
                        color = if (device.isConnected) Color(0xFF10B981) else MaterialTheme.colorScheme.surfaceVariant
                    ) {
                        Text(
                            text = if (device.isConnected) "已连接" else "未连接",
                            color = if (device.isConnected) Color.White else MaterialTheme.colorScheme.onSurfaceVariant,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
                        )
                    }
                    if (device.isConnected && device.rssiDbm != null) {
                        Spacer(Modifier.width(5.dp))
                        val isWeak = rssiThresholdDbm != null && device.rssiDbm < rssiThresholdDbm
                        val isMedium = rssiThresholdDbm != null && device.rssiDbm < (rssiThresholdDbm + 6)
                        val rssiColor = when {
                            isWeak -> Color(0xFFEF4444)
                            isMedium -> Color(0xFFF59E0B)
                            else -> Color(0xFF2563EB)
                        }
                        Surface(
                            shape = RoundedCornerShape(999.dp),
                            color = rssiColor.copy(alpha = 0.16f)
                        ) {
                            Text(
                                text = "${device.rssiDbm} dBm",
                                color = rssiColor,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp)
                            )
                        }
                    }
                }
                Spacer(Modifier.height(3.dp))
                Text(
                    text = buildString {
                        append(device.typeLabel)
                        if (device.isGattConnected) append(" · BLE GATT")
                        if (device.rssiSource != null) {
                            append(" · 信号(${device.rssiSource})")
                        } else if (rssiThresholdDbm != null && device.isConnected && activeHighlight) {
                            when (device.rssiProbeState) {
                                RssiProbeState.PROBING -> append(" · 正在读取RSSI")
                                RssiProbeState.UNAVAILABLE -> append(" · 经典蓝牙(无BLE信号)")
                                else -> Unit
                            }
                        }
                        if (isCompanionLinked) append(" · 硬件伴随已绑")
                        append(" · ${device.address}")
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            Checkbox(
                checked = device.isWatched || monitorAll,
                onCheckedChange = { onToggle() },
                enabled = !monitorAll
            )
        }
    }
}
