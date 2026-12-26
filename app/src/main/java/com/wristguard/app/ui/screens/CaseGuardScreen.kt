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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.BluetoothSearching
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Headphones
import androidx.compose.material.icons.rounded.Radar
import androidx.compose.material.icons.rounded.RecordVoiceOver
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.wristguard.app.data.CaseAlertMode
import com.wristguard.app.data.CaseDetectionTrack
import com.wristguard.app.data.CaseGuardPhase
import com.wristguard.app.data.CaseProbeCandidateUi
import com.wristguard.app.data.CaseProbeStep
import com.wristguard.app.data.ClosedCaseAlertMode
import com.wristguard.app.data.GuardRuntimeState
import com.wristguard.app.data.GuardSettings
import com.wristguard.app.data.ProbeConfidence
import com.wristguard.app.ui.components.ChipSelectorRow
import com.wristguard.app.ui.components.SectionCard
import com.wristguard.app.ui.components.SliderSettingRow
import com.wristguard.app.ui.components.SwitchSettingRow
import kotlin.math.roundToInt

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun CaseGuardScreen(
    settings: GuardSettings,
    runtime: GuardRuntimeState,
    onUpdateSettings: ((GuardSettings) -> GuardSettings) -> Unit,
    onToggleTriggerEarbud: (String, String) -> Unit,
    onStartNearProbe: () -> Unit,
    onStartFarProbe: () -> Unit,
    onResetProbe: () -> Unit,
    onBindNativeCandidate: (CaseProbeCandidateUi) -> Unit,
    onClearNativeSignature: () -> Unit,
    onToggleNearbyBleScan: (Boolean) -> Unit,
    onBindCaseBeacon: (String, String) -> Unit,
    onClearCaseBeacon: () -> Unit,
    onDismissCaseSession: () -> Unit,
    onTestCaseAlert: () -> Unit,
    onTestClosedCaseAlert: () -> Unit,
    onRefreshDevices: () -> Unit
) {
    val caseRt = runtime.caseGuard
    var ttsDraft by remember(settings.caseAlertTtsText) { mutableStateOf(settings.caseAlertTtsText) }
    val triggerSet = settings.caseTriggerEarbudAddresses.map { it.uppercase() }.toSet()

    val sortedDevices = remember(runtime.knownDevices, triggerSet) {
        runtime.knownDevices.sortedWith(
            compareByDescending<com.wristguard.app.data.BluetoothDeviceUiInfo> { triggerSet.contains(it.address.uppercase()) }
                .thenByDescending { it.isEarbudLikely }
                .thenByDescending { it.isConnected }
                .thenBy { it.name.lowercase() }
        )
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        // 1. Hero Status Card
        item {
            val gradient = when (caseRt.phase) {
                CaseGuardPhase.PROTECTED_NEAR,
                CaseGuardPhase.CLOSED_PROTECTED_NEAR -> listOf(Color(0xFF059669), Color(0xFF047857))
                CaseGuardPhase.GRACE_PERIOD,
                CaseGuardPhase.VERIFYING_MISSING,
                CaseGuardPhase.CLOSED_VERIFYING_MISSING -> listOf(Color(0xFFD97706), Color(0xFF92400E))
                CaseGuardPhase.ALERTING,
                CaseGuardPhase.CLOSED_ALERTING -> listOf(Color(0xFFDC2626), Color(0xFF991B1B))
                CaseGuardPhase.WAITING_EARBUDS,
                CaseGuardPhase.CLOSED_WAITING_SEEN -> listOf(Color(0xFF0284C7), Color(0xFF1E3A8A))
                else -> listOf(Color(0xFF334155), Color(0xFF1E293B))
            }

            Card(
                shape = RoundedCornerShape(24.dp),
                elevation = CardDefaults.cardElevation(defaultElevation = 4.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(Brush.linearGradient(gradient))
                        .padding(20.dp)
                ) {
                    Column {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(48.dp)
                                    .clip(CircleShape)
                                    .background(Color.White.copy(alpha = 0.2f)),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = if (caseRt.phase == CaseGuardPhase.ALERTING ||
                                        caseRt.phase == CaseGuardPhase.CLOSED_ALERTING
                                    ) {
                                        Icons.Rounded.Warning
                                    } else {
                                        Icons.Rounded.Headphones
                                    },
                                    contentDescription = null,
                                    tint = Color.White,
                                    modifier = Modifier.size(26.dp)
                                )
                            }
                            Spacer(Modifier.width(14.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "耳机盒防遗落 · ${caseRt.phase.label}",
                                    color = Color.White,
                                    fontSize = 18.sp,
                                    fontWeight = FontWeight.ExtraBold
                                )
                                Spacer(Modifier.height(2.dp))
                                Text(
                                    text = caseRt.statusDetail,
                                    color = Color.White.copy(alpha = 0.9f),
                                    style = MaterialTheme.typography.bodySmall
                                )
                            }
                        }

                        if (caseRt.caseRssiDbm != null) {
                            val activeThreshold = if (caseRt.activeEarbudAddress == null && settings.enableClosedCaseGuard) {
                                settings.closedCaseRssiThresholdDbm
                            } else {
                                settings.caseRssiThresholdDbm
                            }
                            Spacer(Modifier.height(10.dp))
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = Color.White.copy(alpha = 0.16f)
                            ) {
                                Text(
                                    text = "实时信号：${caseRt.caseRssiDbm} dBm · 来源：${caseRt.caseSignalSource ?: "BLE"} · 阈值 ${activeThreshold} dBm",
                                    color = Color.White,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                                )
                            }
                        }

                        Spacer(Modifier.height(14.dp))

                        Row(
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Button(
                                onClick = {
                                    onUpdateSettings { it.copy(enableCaseGuard = !it.enableCaseGuard) }
                                },
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = Color.White,
                                    contentColor = Color(0xFF0F172A)
                                ),
                                shape = RoundedCornerShape(14.dp),
                                modifier = Modifier.weight(1f)
                            ) {
                                Text(
                                    text = if (settings.enableCaseGuard) "关闭耳机盒守护" else "开启耳机盒守护",
                                    fontWeight = FontWeight.Bold
                                )
                            }

                            if (caseRt.phase == CaseGuardPhase.ALERTING ||
                                caseRt.phase == CaseGuardPhase.VERIFYING_MISSING ||
                                caseRt.phase == CaseGuardPhase.CLOSED_ALERTING ||
                                caseRt.phase == CaseGuardPhase.CLOSED_VERIFYING_MISSING
                            ) {
                                Button(
                                    onClick = onDismissCaseSession,
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = Color.White.copy(alpha = 0.22f),
                                        contentColor = Color.White
                                    ),
                                    shape = RoundedCornerShape(14.dp)
                                ) {
                                    Text("本次忽略", fontWeight = FontWeight.Bold)
                                }
                            } else {
                                Button(
                                    onClick = onTestCaseAlert,
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = Color.White.copy(alpha = 0.22f),
                                        contentColor = Color.White
                                    ),
                                    shape = RoundedCornerShape(14.dp)
                                ) {
                                    Icon(Icons.Rounded.RecordVoiceOver, null, Modifier.size(16.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text("试听播报", fontWeight = FontWeight.SemiBold)
                                }
                            }
                        }
                    }
                }
            }
        }

        // 2. Step 1: Select Trigger Earbuds
        item {
            SectionCard(
                title = "① 选择触发耳机（戴上才唤醒检测）",
                subtitle = "平时不戴耳机彻底停止扫描、零额外耗电；仅当下方勾选的耳机连接手机时自动监测耳机盒"
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "已勾选 ${triggerSet.size} 台耳机",
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.primary,
                        fontWeight = FontWeight.Bold
                    )
                    IconButton(onClick = onRefreshDevices) {
                        Icon(Icons.Rounded.Refresh, contentDescription = "刷新蓝牙列表")
                    }
                }

                if (sortedDevices.isEmpty()) {
                    Text(
                        text = "未发现已配对蓝牙设备，请先在系统蓝牙设置中连接你的无线耳机。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                } else {
                    sortedDevices.take(10).forEachIndexed { idx, dev ->
                        val checked = triggerSet.contains(dev.address.uppercase())
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { onToggleTriggerEarbud(dev.address, dev.name) }
                                .padding(vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(
                                        text = dev.name,
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f, fill = false)
                                    )
                                    if (dev.isEarbudLikely) {
                                        Spacer(Modifier.width(6.dp))
                                        Surface(
                                            shape = RoundedCornerShape(999.dp),
                                            color = MaterialTheme.colorScheme.primaryContainer
                                        ) {
                                            Text(
                                                text = "耳机",
                                                fontSize = 10.sp,
                                                fontWeight = FontWeight.Bold,
                                                color = MaterialTheme.colorScheme.onPrimaryContainer,
                                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                            )
                                        }
                                    }
                                    if (dev.isConnected) {
                                        Spacer(Modifier.width(6.dp))
                                        Surface(
                                            shape = RoundedCornerShape(999.dp),
                                            color = Color(0xFF10B981)
                                        ) {
                                            Text(
                                                text = "已连接",
                                                fontSize = 10.sp,
                                                fontWeight = FontWeight.Bold,
                                                color = Color.White,
                                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                            )
                                        }
                                    }
                                }
                                Text(
                                    text = "${dev.typeLabel} · ${dev.address}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Checkbox(
                                checked = checked,
                                onCheckedChange = { onToggleTriggerEarbud(dev.address, dev.name) }
                            )
                        }
                        if (idx < sortedDevices.take(10).lastIndex) {
                            HorizontalDivider(color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f))
                        }
                    }
                }
            }
        }

        // 3. Track 1: Two-Step Differential Probe for Native Case Broadcast
        item {
            SectionCard(
                title = "② 轨道一：耳机盒原生 BLE 差分探针（零外设实测）",
                subtitle = "实测空耳机盒合盖后是否发出独立 BLE 广播；通过「盒在手边 vs 盒拿走」两步差分，自动剔除你耳朵上耳机本体的干扰信号"
            ) {
                if (settings.hasCaseNativeBound()) {
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = Color(0xFF10B981).copy(alpha = 0.12f),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier.padding(12.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(Icons.Rounded.CheckCircle, null, tint = Color(0xFF059669))
                            Spacer(Modifier.width(10.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "已绑定原生指纹：${settings.caseNativeLabel.ifBlank { "充电盒 BLE" }}",
                                    fontWeight = FontWeight.Bold,
                                    style = MaterialTheme.typography.bodyMedium
                                )
                                Text(
                                    text = buildString {
                                        if (settings.caseNativeAddress.isNotBlank()) append("MAC:${settings.caseNativeAddress}")
                                        if (settings.caseNativeMfgId >= 0) {
                                            if (isNotEmpty()) append(" · ")
                                            append(String.format("厂商 0x%04X", settings.caseNativeMfgId))
                                            if (settings.caseNativeMfgPrefixHex.isNotBlank()) {
                                                append(" (${settings.caseNativeMfgPrefixHex})")
                                            }
                                        }
                                    },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            IconButton(onClick = onClearNativeSignature) {
                                Icon(Icons.Rounded.DeleteOutline, contentDescription = "清除原生绑定")
                            }
                        }
                    }
                    Spacer(Modifier.height(10.dp))
                }

                Text(
                    text = "实测步骤：\n" +
                        "1. 先戴上耳机并连接手机，把合盖的空耳机盒贴在手机背面（<20cm），点「第一步：近场采样」；\n" +
                        "2. 保持耳机仍戴在耳中，把空耳机盒拿远到 8～10 米外（另一个房间），点「第二步：远场对照」。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    lineHeight = 19.sp
                )

                Spacer(Modifier.height(10.dp))

                val isScanning = caseRt.probeStep == CaseProbeStep.SCANNING_NEAR ||
                    caseRt.probeStep == CaseProbeStep.SCANNING_FAR

                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Button(
                        onClick = onStartNearProbe,
                        enabled = !isScanning,
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(Icons.Rounded.Radar, null, Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text(
                            text = if (caseRt.probeStep == CaseProbeStep.SCANNING_NEAR) {
                                "近场采样 ${caseRt.probeRemainingSec}s"
                            } else {
                                "1. 近场采样"
                            },
                            maxLines = 1
                        )
                    }

                    FilledTonalButton(
                        onClick = onStartFarProbe,
                        enabled = !isScanning && (
                            caseRt.probeStep == CaseProbeStep.NEAR_CAPTURED ||
                                caseRt.probeStep == CaseProbeStep.DIFF_READY
                            ),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        Text(
                            text = if (caseRt.probeStep == CaseProbeStep.SCANNING_FAR) {
                                "远场对照 ${caseRt.probeRemainingSec}s"
                            } else {
                                "2. 远场对照"
                            },
                            maxLines = 1
                        )
                    }

                    if (caseRt.probeStep != CaseProbeStep.IDLE && !isScanning) {
                        OutlinedButton(
                            onClick = onResetProbe,
                            shape = RoundedCornerShape(12.dp),
                            contentPadding = PaddingValues(horizontal = 10.dp)
                        ) {
                            Text("重置")
                        }
                    }
                }

                if (!caseRt.probeSummary.isNullOrBlank()) {
                    Spacer(Modifier.height(10.dp))
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.65f),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(modifier = Modifier.padding(12.dp)) {
                            Text(
                                text = caseRt.probeSummary,
                                style = MaterialTheme.typography.bodySmall,
                                lineHeight = 19.sp
                            )
                            if (caseRt.probeNearPacketTotal > 0 || caseRt.probeFarPacketTotal > 0) {
                                Spacer(Modifier.height(4.dp))
                                Text(
                                    text = "采样统计：近场 ${caseRt.probeNearPacketTotal} 包 · 远场 ${caseRt.probeFarPacketTotal} 包",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.primary
                                )
                            }
                        }
                    }
                }

                if (caseRt.probeCandidates.isNotEmpty()) {
                    Spacer(Modifier.height(10.dp))
                    caseRt.probeCandidates.forEach { cand ->
                        ProbeCandidateRow(
                            candidate = cand,
                            onBind = { onBindNativeCandidate(cand) }
                        )
                        Spacer(Modifier.height(6.dp))
                    }
                }
            }
        }

        // 4. Track 2: Micro External BLE Beacon (100% Reliable)
        item {
            SectionCard(
                title = "③ 轨道二：外置微型 BLE 信标（100% 稳定推荐）",
                subtitle = "在耳机保护套挂扣上挂/贴一枚十几元的微型固定 MAC 蓝牙信标（如通用 iBeacon / 防丢贴片），息屏也能由硬件 Filter 精准测距、不挑耳机品牌"
            ) {
                if (settings.hasCaseBeaconBound()) {
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = Color(0xFF2563EB).copy(alpha = 0.12f),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier.padding(12.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(Icons.Rounded.CheckCircle, null, tint = Color(0xFF2563EB))
                            Spacer(Modifier.width(10.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = settings.caseBeaconName.ifBlank { "已绑定耳机盒 BLE 信标" },
                                    fontWeight = FontWeight.Bold,
                                    style = MaterialTheme.typography.bodyMedium
                                )
                                Text(
                                    text = "固定 MAC：${settings.caseBeaconAddress}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            IconButton(onClick = onClearCaseBeacon) {
                                Icon(Icons.Rounded.DeleteOutline, contentDescription = "解绑信标")
                            }
                        }
                    }
                    Spacer(Modifier.height(10.dp))
                }

                FilledTonalButton(
                    onClick = { onToggleNearbyBleScan(!runtime.isScanningNearbyBle) },
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Icon(Icons.Rounded.BluetoothSearching, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = if (runtime.isScanningNearbyBle) {
                            "正在扫描附近 BLE 信标…（点击停止）"
                        } else {
                            "扫描附近 BLE 信标（贴近手机排第一）"
                        }
                    )
                }

                if (runtime.nearbyBleDevices.isNotEmpty()) {
                    Spacer(Modifier.height(10.dp))
                    runtime.nearbyBleDevices.take(10).forEach { dev ->
                        val isBound = settings.caseBeaconAddress.equals(dev.address, ignoreCase = true)
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = dev.name,
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = "${dev.rssiDbm} dBm · ${dev.vendorLabel} · ${dev.address}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            FilledTonalButton(
                                onClick = { onBindCaseBeacon(dev.address, dev.name) },
                                enabled = !isBound,
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                                shape = RoundedCornerShape(10.dp)
                            ) {
                                Text(if (isBound) "已绑定" else "绑为盒信标", fontSize = 12.sp)
                            }
                        }
                        HorizontalDivider(color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f))
                    }
                }
            }
        }

        // 5. Detection Strategy, Threshold & In-Ear Voice Settings
        item {
            SectionCard(
                title = "④ 检测策略与耳机内语音提醒",
                subtitle = "默认戴上耳机全天候守护（不区分在不在家）；触发时优先走蓝牙耳机内闪避语音播报"
            ) {
                ChipSelectorRow(
                    title = "探测轨道优先级",
                    subtitle = settings.caseDetectionTrack.subtitle,
                    options = CaseDetectionTrack.entries.map { it to it.label },
                    selected = settings.caseDetectionTrack,
                    onSelect = { track -> onUpdateSettings { it.copy(caseDetectionTrack = track) } }
                )

                ChipSelectorRow(
                    title = "遗落提醒方式",
                    subtitle = settings.caseAlertMode.subtitle,
                    options = CaseAlertMode.entries.map { it to it.label },
                    selected = settings.caseAlertMode,
                    onSelect = { mode -> onUpdateSettings { it.copy(caseAlertMode = mode) } }
                )

                Spacer(Modifier.height(8.dp))
                Text(
                    text = "耳机内语音播报内容",
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.Medium
                )
                Spacer(Modifier.height(6.dp))
                OutlinedTextField(
                    value = ttsDraft,
                    onValueChange = {
                        ttsDraft = it
                        onUpdateSettings { s -> s.copy(caseAlertTtsText = it) }
                    },
                    singleLine = true,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth()
                )

                Spacer(Modifier.height(6.dp))
                ChipSelectorRow(
                    title = "每次提醒播报遍数",
                    options = listOf(1 to "1 遍", 2 to "2 遍（推荐）", 3 to "3 遍"),
                    selected = settings.caseAlertRepeatCount,
                    onSelect = { c -> onUpdateSettings { it.copy(caseAlertRepeatCount = c) } }
                )

                SliderSettingRow(
                    title = "刚戴上耳机的初始宽限期",
                    valueLabel = "${settings.caseConnectGraceSeconds} 秒",
                    subtitle = "耳机连上手机后先宽限并主动搜索，超过此时长仍未检测到盒子即发出提醒",
                    value = settings.caseConnectGraceSeconds.toFloat(),
                    valueRange = 5f..60f,
                    steps = 10,
                    onValueChange = { v -> onUpdateSettings { it.copy(caseConnectGraceSeconds = v.roundToInt()) } }
                )

                SliderSettingRow(
                    title = "中途走远/信号消失复核时长",
                    valueLabel = "${settings.caseMissingTimeoutSeconds} 秒",
                    subtitle = "原生耳机盒约20秒脉冲休眠：30秒静默稳守低功耗，超30秒执行22秒满周期精准复核（抓到包即刻回落）",
                    value = settings.caseMissingTimeoutSeconds.toFloat().coerceIn(15f, 75f),
                    valueRange = 15f..75f,
                    onValueChange = { v -> onUpdateSettings { it.copy(caseMissingTimeoutSeconds = v.roundToInt()) } }
                )

                Text(
                    text = "快捷距离阈值预设",
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.Medium,
                    modifier = Modifier.padding(top = 6.dp)
                )
                Spacer(Modifier.height(6.dp))
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    listOf(
                        -72 to "贴身（-72 dBm · 约2~4m）",
                        -82 to "随身（-82 dBm · 约5~8m）",
                        -90 to "宽松（-90 dBm · 约10~14m）"
                    ).forEach { (dbm, label) ->
                        FilterChip(
                            selected = settings.caseRssiThresholdDbm == dbm,
                            onClick = { onUpdateSettings { it.copy(caseRssiThresholdDbm = dbm) } },
                            label = { Text(label) }
                        )
                    }
                }

                SliderSettingRow(
                    title = "自定义耳机盒信号阈值",
                    valueLabel = "${settings.caseRssiThresholdDbm} dBm",
                    subtitle = "信号弱于此值即视为未随身携带（恢复安全线为 ${(settings.caseRssiThresholdDbm + 5).coerceAtMost(-35)} dBm）",
                    value = settings.caseRssiThresholdDbm.toFloat(),
                    valueRange = -96f..-55f,
                    onValueChange = { v -> onUpdateSettings { it.copy(caseRssiThresholdDbm = v.roundToInt()) } }
                )

                ChipSelectorRow(
                    title = "同次佩戴重复提醒冷却",
                    subtitle = "提醒后若未点忽略也未找回盒子，间隔多久再提醒一次",
                    options = listOf(60 to "1 分钟", 120 to "2 分钟（推荐）", 300 to "5 分钟"),
                    selected = settings.caseAlertCooldownSeconds,
                    onSelect = { sec -> onUpdateSettings { it.copy(caseAlertCooldownSeconds = sec) } }
                )

                SwitchSettingRow(
                    title = "手机静止防误报（硬件运动门控）",
                    subtitle = "推荐开启：通过手机硬件显著运动传感器（零权限/近零耗电），手机全程静止且耳机盒原在手边时自动追加二次满周期确认；人起身走动则按正常速度果断报警",
                    checked = settings.caseMotionAntiFalseAlarm,
                    onCheckedChange = { v -> onUpdateSettings { it.copy(caseMotionAntiFalseAlarm = v) } }
                )

                SwitchSettingRow(
                    title = "连接信任 Wi-Fi 时暂停提醒（可选）",
                    subtitle = "默认关闭（全天候检测）；开启后在「防误报」中配置的信任 Wi-Fi 下不会触发耳机盒提醒",
                    checked = settings.caseSkipOnTrustedWifi,
                    onCheckedChange = { v -> onUpdateSettings { it.copy(caseSkipOnTrustedWifi = v) } },
                    showDivider = false
                )
            }
        }

        // 6. Whole-Case Closed-Lid Anti-Lost Mode (When Not Wearing Earbuds)
        item {
            SectionCard(
                title = "⑤ 合盖整盒防丢（没戴耳机也能守整盒）",
                subtitle = "耳机放回盒内合盖（未连接）时，自动监听充电盒独立 BLE 广播与耳机合盖固定 MAC 广播；先确认整盒带在身边，离开后遗落即在手机端提醒"
            ) {
                SwitchSettingRow(
                    title = "开启「合盖整盒防丢」模式",
                    subtitle = "采用低功耗硬件 Filter 扫描（息屏可用）；未带在身边时保持待布防状态，绝不乱报",
                    checked = settings.enableClosedCaseGuard,
                    onCheckedChange = { v -> onUpdateSettings { it.copy(enableClosedCaseGuard = v) } }
                )

                if (settings.enableClosedCaseGuard) {
                    ChipSelectorRow(
                        title = "合盖整盒遗落提醒方式",
                        subtitle = settings.closedCaseAlertMode.subtitle,
                        options = ClosedCaseAlertMode.entries.map { it to it.label },
                        selected = settings.closedCaseAlertMode,
                        onSelect = { m -> onUpdateSettings { it.copy(closedCaseAlertMode = m) } }
                    )

                    SliderSettingRow(
                        title = "离开确认超时时长",
                        valueLabel = "${settings.closedCaseMissingTimeoutSeconds} 秒",
                        subtitle = "原生盒采用 30秒稳守低功耗 + 22秒满周期精准复核（抓到包即停，约52秒实锤报警；静止防误报开启且未移动时自动二次复核）",
                        value = settings.closedCaseMissingTimeoutSeconds.toFloat().coerceIn(20f, 90f),
                        valueRange = 20f..90f,
                        onValueChange = { v ->
                            onUpdateSettings { it.copy(closedCaseMissingTimeoutSeconds = v.roundToInt()) }
                        }
                    )

                    SliderSettingRow(
                        title = "合盖整盒信号阈值",
                        valueLabel = "${settings.closedCaseRssiThresholdDbm} dBm",
                        subtitle = "弱于此值即视为离身（恢复安全线为 ${(settings.closedCaseRssiThresholdDbm + 5).coerceAtMost(-35)} dBm）",
                        value = settings.closedCaseRssiThresholdDbm.toFloat(),
                        valueRange = -96f..-58f,
                        onValueChange = { v ->
                            onUpdateSettings { it.copy(closedCaseRssiThresholdDbm = v.roundToInt()) }
                        }
                    )

                    SwitchSettingRow(
                        title = "连接信任 Wi-Fi（在家/公司）免打扰",
                        subtitle = "推荐开启：在家把合盖耳机盒放桌上走动不误报，出门离开信任 Wi-Fi 自动进入守护",
                        checked = settings.closedCaseSkipOnTrustedWifi,
                        onCheckedChange = { v -> onUpdateSettings { it.copy(closedCaseSkipOnTrustedWifi = v) } }
                    )

                    Spacer(Modifier.height(8.dp))
                    OutlinedButton(
                        onClick = onTestClosedCaseAlert,
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("试听合盖整盒遗落手机提醒")
                    }
                }
            }
        }

        item { Spacer(Modifier.height(16.dp)) }
    }
}

@Composable
private fun ProbeCandidateRow(
    candidate: CaseProbeCandidateUi,
    onBind: () -> Unit
) {
    val badgeColor = when (candidate.confidence) {
        ProbeConfidence.HIGH -> Color(0xFF059669)
        ProbeConfidence.MEDIUM -> Color(0xFFD97706)
        ProbeConfidence.LOW -> Color(0xFF64748B)
    }
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = badgeColor.copy(alpha = 0.09f),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier.padding(12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Surface(
                        shape = RoundedCornerShape(6.dp),
                        color = badgeColor
                    ) {
                        Text(
                            text = when (candidate.confidence) {
                                ProbeConfidence.HIGH -> "高匹配"
                                ProbeConfidence.MEDIUM -> "中匹配"
                                ProbeConfidence.LOW -> "弱特征"
                            },
                            color = Color.White,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                        )
                    }
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = candidate.title,
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Spacer(Modifier.height(3.dp))
                Text(
                    text = candidate.reason,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                    text = buildString {
                        append("MAC: ${candidate.address}")
                        if (candidate.manufacturerHexPrefix.isNotBlank()) {
                            append(" · 前缀: ${candidate.manufacturerHexPrefix}")
                        }
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Button(
                onClick = onBind,
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                shape = RoundedCornerShape(10.dp)
            ) {
                Text("绑定指纹", fontSize = 12.sp)
            }
        }
    }
}
