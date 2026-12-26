package com.wristguard.app.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.automirrored.rounded.Launch
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.wristguard.app.data.EventLogEntry
import com.wristguard.app.data.GuardRuntimeState
import com.wristguard.app.data.GuardSettings
import com.wristguard.app.data.LogCategory
import com.wristguard.app.engine.KeepAliveAuditItem
import com.wristguard.app.engine.KeepAliveAuditReport
import com.wristguard.app.ui.components.ChipSelectorRow
import com.wristguard.app.ui.components.SectionCard
import com.wristguard.app.ui.components.SwitchSettingRow
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun KeepAliveAndLogScreen(
    settings: GuardSettings,
    runtime: GuardRuntimeState,
    auditReport: KeepAliveAuditReport,
    logs: List<EventLogEntry>,
    onRefreshAudit: () -> Unit,
    onHandleAuditAction: (String) -> Unit,
    onOpenHonorStartupManager: () -> Unit,
    onCopyAdbCommands: () -> Unit,
    onUpdateSettings: ((GuardSettings) -> GuardSettings) -> Unit,
    onClearLogs: () -> Unit
) {
    val timeFormatter = remember { SimpleDateFormat("MM-dd HH:mm:ss", Locale.getDefault()) }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        // 1. Keep-Alive Score Overview
        item {
            Card(
                shape = RoundedCornerShape(22.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
            ) {
                Column(modifier = Modifier.padding(18.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column {
                            Text(
                                "极端保活健康度体检",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold
                            )
                            Text(
                                text = when {
                                    auditReport.score >= 90 -> "满血防杀状态，后台锁屏稳如磐石"
                                    auditReport.score >= 70 -> "核心权限已就绪，建议补齐剩余系统层保活"
                                    else -> "存在关键保活缺口，强烈建议运行一键 ADB 脚本"
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                text = "${auditReport.score}分",
                                fontSize = 26.sp,
                                fontWeight = FontWeight.ExtraBold,
                                color = when {
                                    auditReport.score >= 85 -> Color(0xFF10B981)
                                    auditReport.score >= 60 -> Color(0xFFF59E0B)
                                    else -> Color(0xFFEF4444)
                                }
                            )
                            IconButton(onClick = onRefreshAudit) {
                                Icon(Icons.Rounded.Refresh, contentDescription = "刷新体检")
                            }
                        }
                    }

                    Spacer(Modifier.height(10.dp))
                    LinearProgressIndicator(
                        progress = { auditReport.score / 100f },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(8.dp)
                            .clip(RoundedCornerShape(4.dp)),
                        color = when {
                            auditReport.score >= 85 -> Color(0xFF10B981)
                            auditReport.score >= 60 -> Color(0xFFF59E0B)
                            else -> Color(0xFFEF4444)
                        }
                    )

                    Spacer(Modifier.height(10.dp))
                    Text(
                        text = buildString {
                            append("主服务：${if (runtime.serviceRunning) "运行中" else "未运行"}")
                            append(" · 通知监听：${if (runtime.notificationListenerBound) "已系统绑定" else "未绑定"}")
                            append(" · 无障碍：${if (runtime.accessibilityServiceBound) "已系统绑定" else "未绑定"}")
                        },
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
            }
        }

        // 2. OEM Keep-Alive Guide & ADB Script Helper
        item {
            SectionCard(
                title = "主流 Android 定制系统满血防杀三步曲",
                subtitle = "配合 ADB 脚本 + 系统原生白名单，可做到连续多日锁屏永不掉后台"
            ) {
                Text(
                    text = "① 电脑连接手机运行项目目录里的 scripts/install_and_grant_adb.sh（自动放行 Doze、AppOps、全屏锁屏权限、勿扰穿透、通知监听与无障碍守护）。\n" +
                        "② 点下方按钮进入系统「应用启动管理」，关闭机守卫的“自动管理”，手动全开：允许自启动、允许关联启动、允许后台活动。\n" +
                        "③ 打开最近任务界面，下拉「机守卫」卡片加上小锁标志。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    lineHeight = 20.sp
                )
                Spacer(Modifier.height(12.dp))
                Row(
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Button(
                        onClick = onOpenHonorStartupManager,
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        Icon(Icons.AutoMirrored.Rounded.Launch, null, Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("应用启动管理", maxLines = 1)
                    }
                    FilledTonalButton(
                        onClick = onCopyAdbCommands,
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        Icon(Icons.Rounded.ContentCopy, null, Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("复制ADB命令", maxLines = 1)
                    }
                }
            }
        }

        // 3. Detailed 12-item Audit Checklist
        item {
            SectionCard(
                title = "12 项权限与系统保活层诊断",
                subtitle = "逐项实时检测，点击右侧按钮可快速跳转配置"
            ) {
                auditReport.items.forEachIndexed { idx, item ->
                    AuditChecklistRow(
                        item = item,
                        onAction = { onHandleAuditAction(item.id) }
                    )
                    if (idx < auditReport.items.lastIndex) {
                        HorizontalDivider(color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.65f))
                    }
                }
            }
        }

        // 4. Extreme Keep-Alive Engine Tuning Switches
        item {
            SectionCard(
                title = "极端保活引擎参数开关",
                subtitle = "自由组合多层防杀机制与蓝牙状态检测频率"
            ) {
                SwitchSettingRow(
                    title = "开机与重启后自动启动守护",
                    subtitle = "响应 BOOT_COMPLETED 与锁屏直启，重启手机免手动打开",
                    checked = settings.autoStartOnBoot,
                    onCheckedChange = { v -> onUpdateSettings { it.copy(autoStartOnBoot = v) } }
                )

                ChipSelectorRow(
                    title = "蓝牙状态主动轮询间隔",
                    subtitle = "补充 BLE 静默断连检测（间隔越短响应越快，3秒为续航与实时性平衡点）",
                    options = listOf(2 to "2秒（极速）", 3 to "3秒（推荐）", 5 to "5秒", 10 to "10秒（省电）"),
                    selected = settings.pollIntervalSeconds,
                    onSelect = { s -> onUpdateSettings { it.copy(pollIntervalSeconds = s) } }
                )

                SwitchSettingRow(
                    title = "AlarmManager 定时防杀拉活",
                    subtitle = "周期性唤醒巡检，若后台被系统回收则自动重启前台服务",
                    checked = settings.enableWatchdogAlarm,
                    onCheckedChange = { v -> onUpdateSettings { it.copy(enableWatchdogAlarm = v) } }
                )

                if (settings.enableWatchdogAlarm) {
                    ChipSelectorRow(
                        title = "守护闹钟巡检周期",
                        options = listOf(5 to "每 5 分钟", 15 to "每 15 分钟", 30 to "每 30 分钟"),
                        selected = settings.watchdogIntervalMinutes,
                        onSelect = { m -> onUpdateSettings { it.copy(watchdogIntervalMinutes = m) } }
                    )
                }

                SwitchSettingRow(
                    title = "通知监听服务联动拉活",
                    subtitle = "系统通知监听服务在检测到主进程掉线时立即唤醒恢复",
                    checked = settings.enableNotificationListenerWatchdog,
                    onCheckedChange = { v -> onUpdateSettings { it.copy(enableNotificationListenerWatchdog = v) } }
                )

                SwitchSettingRow(
                    title = "无障碍防杀守护联动拉活",
                    subtitle = "最高优先级系统绑定保活，不读取任何屏幕内容",
                    checked = settings.enableAccessibilityWatchdog,
                    onCheckedChange = { v -> onUpdateSettings { it.copy(enableAccessibilityWatchdog = v) } }
                )

                SwitchSettingRow(
                    title = "极简静音音频防冻结心跳（极端保活）",
                    subtitle = "以 0 音量持续维持极低功耗静音音频轨，防止极端省电策略冻结进程（响警报时自动让出，略微增加待机耗电）",
                    checked = settings.enableSilentAudioKeepAlive,
                    onCheckedChange = { v -> onUpdateSettings { it.copy(enableSilentAudioKeepAlive = v) } }
                )

                SwitchSettingRow(
                    title = "常驻通知栏显示详细规则摘要",
                    subtitle = "在通知栏副标题展示当前监控设备数、防抖秒数与锁屏策略",
                    checked = settings.showDetailedNotification,
                    onCheckedChange = { v -> onUpdateSettings { it.copy(showDetailedNotification = v) } },
                    showDivider = false
                )
            }
        }

        // 5. Event & Disconnect Logs
        item {
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "断连与保活事件日志（最近 ${logs.size} 条）",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold
                )
                if (logs.isNotEmpty()) {
                    OutlinedButton(
                        onClick = onClearLogs,
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp)
                    ) {
                        Icon(Icons.Rounded.DeleteOutline, null, Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("清空")
                    }
                }
            }
        }

        if (logs.isEmpty()) {
            item {
                Card(
                    shape = RoundedCornerShape(16.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
                ) {
                    Text(
                        text = "暂无运行日志，连接/断开手表或测试警报后会实时记录在这里。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(18.dp)
                    )
                }
            }
        } else {
            items(logs.take(80), key = { it.id }) { entry ->
                EventLogRow(entry = entry, timeFormatter = timeFormatter)
            }
        }

        item { Spacer(Modifier.height(16.dp)) }
    }
}

@Composable
private fun AuditChecklistRow(
    item: KeepAliveAuditItem,
    onAction: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            imageVector = if (item.granted) Icons.Rounded.CheckCircle else Icons.Rounded.ErrorOutline,
            contentDescription = null,
            tint = when {
                item.granted -> Color(0xFF10B981)
                item.critical -> Color(0xFFEF4444)
                else -> Color(0xFFF59E0B)
            },
            modifier = Modifier.size(22.dp)
        )
        Spacer(Modifier.width(10.dp))
        Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
            Text(
                text = item.title,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.SemiBold
            )
            Text(
                text = item.subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        if (item.granted) {
            Surface(
                color = Color(0xFF10B981).copy(alpha = 0.14f),
                shape = RoundedCornerShape(999.dp)
            ) {
                Text(
                    "已就绪",
                    color = Color(0xFF059669),
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                )
            }
        } else {
            FilledTonalButton(
                onClick = onAction,
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                shape = RoundedCornerShape(10.dp)
            ) {
                Text(item.actionLabel, fontSize = 12.sp)
            }
        }
    }
}

@Composable
private fun EventLogRow(
    entry: EventLogEntry,
    timeFormatter: SimpleDateFormat
) {
    val badgeColor = when (entry.category) {
        LogCategory.ALARM -> Color(0xFFDC2626)
        LogCategory.CASE_GUARD -> Color(0xFF7C3AED)
        LogCategory.CONNECTION -> Color(0xFF2563EB)
        LogCategory.SUPPRESSED -> Color(0xFFD97706)
        LogCategory.KEEPALIVE -> Color(0xFF059669)
        LogCategory.SYSTEM -> Color(0xFF64748B)
    }

    Card(
        shape = RoundedCornerShape(14.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
    ) {
        Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Surface(
                    color = badgeColor.copy(alpha = 0.15f),
                    shape = RoundedCornerShape(6.dp)
                ) {
                    Text(
                        text = entry.category.label,
                        color = badgeColor,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                    )
                }
                Text(
                    text = timeFormatter.format(Date(entry.timestampMs)),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Spacer(Modifier.height(4.dp))
            Text(
                text = entry.title,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.SemiBold
            )
            if (entry.detail.isNotBlank()) {
                Text(
                    text = entry.detail,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}
