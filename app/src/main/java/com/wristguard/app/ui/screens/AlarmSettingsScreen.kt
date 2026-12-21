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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.wristguard.app.data.AudioSourceType
import com.wristguard.app.data.DismissMode
import com.wristguard.app.data.GuardSettings
import com.wristguard.app.data.SirenTone
import com.wristguard.app.data.VibrationPattern
import com.wristguard.app.ui.components.ChipSelectorRow
import com.wristguard.app.ui.components.SectionCard
import com.wristguard.app.ui.components.SliderSettingRow
import com.wristguard.app.ui.components.SwitchSettingRow
import kotlin.math.roundToInt

@Composable
fun AlarmSettingsScreen(
    settings: GuardSettings,
    onUpdateSettings: ((GuardSettings) -> GuardSettings) -> Unit,
    onPickSystemRingtone: () -> Unit,
    onPickCustomAudio: () -> Unit,
    onTestAlarmNow: () -> Unit
) {
    var ttsDraft by remember(settings.ttsText) { mutableStateOf(settings.ttsText) }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        // 1. 4-in-1 Audio Source
        item {
            SectionCard(
                title = "四合一警报音源",
                subtitle = "支持高穿透内置声波、系统铃声、自定义本地音频和中文语音循环播报"
            ) {
                ChipSelectorRow(
                    title = "选择警报声音类型",
                    subtitle = settings.audioSourceType.subtitle,
                    options = AudioSourceType.entries.map { it to it.label },
                    selected = settings.audioSourceType,
                    onSelect = { type -> onUpdateSettings { it.copy(audioSourceType = type) } },
                    showDivider = true
                )

                when (settings.audioSourceType) {
                    AudioSourceType.BUILTIN_SIREN -> {
                        ChipSelectorRow(
                            title = "内置警报音效",
                            options = SirenTone.entries.map { it to it.label },
                            selected = settings.sirenTone,
                            onSelect = { tone -> onUpdateSettings { it.copy(sirenTone = tone) } },
                            showDivider = false
                        )
                    }

                    AudioSourceType.SYSTEM_RINGTONE -> {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text("当前系统铃声", fontWeight = FontWeight.Medium)
                                Text(
                                    settings.systemRingtoneTitle,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            FilledTonalButton(onClick = onPickSystemRingtone) {
                                Text("选择铃声")
                            }
                        }
                    }

                    AudioSourceType.CUSTOM_AUDIO -> {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text("本地自定义音频", fontWeight = FontWeight.Medium)
                                Text(
                                    settings.customAudioTitle,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            FilledTonalButton(onClick = onPickCustomAudio) {
                                Text("选取 MP3/WAV")
                            }
                        }
                    }

                    AudioSourceType.TTS_VOICE -> {
                        Column(modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
                            OutlinedTextField(
                                value = ttsDraft,
                                onValueChange = {
                                    ttsDraft = it
                                    onUpdateSettings { s -> s.copy(ttsText = it) }
                                },
                                label = { Text("自定义中文播报词") },
                                modifier = Modifier.fillMaxWidth(),
                                shape = RoundedCornerShape(14.dp),
                                maxLines = 3
                            )
                            Spacer(Modifier.height(8.dp))
                            SliderSettingRow(
                                title = "语音播报语速",
                                valueLabel = String.format("%.2fx", settings.ttsRate),
                                value = settings.ttsRate,
                                valueRange = 0.7f..1.8f,
                                onValueChange = { rate ->
                                    onUpdateSettings { it.copy(ttsRate = (rate * 20).roundToInt() / 20f) }
                                }
                            )
                            SwitchSettingRow(
                                title = "警报音 + 语音交替播报",
                                subtitle = "每次朗读语音前先鸣响两声高频防盗警报，穿透力翻倍",
                                checked = settings.ttsAlternateWithSiren,
                                onCheckedChange = { v -> onUpdateSettings { it.copy(ttsAlternateWithSiren = v) } },
                                showDivider = false
                            )
                        }
                    }
                }

                Spacer(Modifier.height(6.dp))
                FilledTonalButton(
                    onClick = onTestAlarmNow,
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Text("立即试听当前警报配置")
                }
            }
        }

        // 2. Volume, Speaker & DND Overrides
        item {
            SectionCard(
                title = "音量穿透与外放策略",
                subtitle = "确保手机处于静音、勿扰或连着耳机时依然能最大声提醒你"
            ) {
                SliderSettingRow(
                    title = "警报目标音量（闹钟通道）",
                    valueLabel = "${settings.targetVolumePercent}%",
                    subtitle = "默认 100% 拉满最大音量",
                    value = settings.targetVolumePercent.toFloat(),
                    valueRange = 20f..100f,
                    steps = 15,
                    onValueChange = { v ->
                        onUpdateSettings { it.copy(targetVolumePercent = (v / 5f).roundToInt() * 5) }
                    }
                )

                SwitchSettingRow(
                    title = "穿透静音与勿扰模式",
                    subtitle = "报警时自动临时解除静音/勿扰，确保闹钟声道全功率输出",
                    checked = settings.overrideDndAndSilent,
                    onCheckedChange = { v -> onUpdateSettings { it.copy(overrideDndAndSilent = v) } }
                )

                SwitchSettingRow(
                    title = "强制手机扬声器外放",
                    subtitle = "即使连着蓝牙耳机/车载音频，也强制从手机底部扬声器大声外放",
                    checked = settings.forceSpeakerphone,
                    onCheckedChange = { v -> onUpdateSettings { it.copy(forceSpeakerphone = v) } }
                )

                SwitchSettingRow(
                    title = "停止警报后恢复原音量与静音状态",
                    subtitle = "关闭警报后自动还原响铃前的闹钟音量与勿扰模式设置",
                    checked = settings.restoreVolumeAfterStop,
                    onCheckedChange = { v -> onUpdateSettings { it.copy(restoreVolumeAfterStop = v) } }
                )

                ChipSelectorRow(
                    title = "音量渐强启动",
                    subtitle = "选择 0 秒则立刻拉满最大音量，适合防盗/防丢紧急场景",
                    options = listOf(0 to "立即最大", 5 to "5秒渐强", 10 to "10秒渐强", 15 to "15秒渐强"),
                    selected = settings.volumeRampSeconds,
                    onSelect = { sec -> onUpdateSettings { it.copy(volumeRampSeconds = sec) } }
                )

                ChipSelectorRow(
                    title = "单次最大响铃时长",
                    subtitle = "避免人已走远时手机无限响铃耗尽电量",
                    options = listOf(
                        30 to "30秒",
                        60 to "1分钟",
                        180 to "3分钟",
                        300 to "5分钟",
                        0 to "一直响到关闭"
                    ),
                    selected = settings.maxAlarmDurationSeconds,
                    onSelect = { sec -> onUpdateSettings { it.copy(maxAlarmDurationSeconds = sec) } },
                    showDivider = false
                )
            }
        }

        // 3. Lock Screen, Vibration, Flashlight & Auto-Stop
        item {
            SectionCard(
                title = "锁屏弹窗、震动与自动解除",
                subtitle = "全方位感官警示，并支持手表走近重连后自动静音"
            ) {
                SwitchSettingRow(
                    title = "锁屏亮屏弹起全屏警报界面",
                    subtitle = "熄屏锁屏时自动点亮屏幕并直接弹出红屏警报控制页",
                    checked = settings.showLockScreenPopup,
                    onCheckedChange = { v -> onUpdateSettings { it.copy(showLockScreenPopup = v) } }
                )

                ChipSelectorRow(
                    title = "锁屏防误触关闭方式",
                    subtitle = settings.dismissMode.hint,
                    options = DismissMode.entries.map { it to it.label },
                    selected = settings.dismissMode,
                    onSelect = { mode -> onUpdateSettings { it.copy(dismissMode = mode) } }
                )

                SwitchSettingRow(
                    title = "强力震动协同提醒",
                    subtitle = "与警报声同步震动，手机扣放桌面时也能明显察觉",
                    checked = settings.enableVibration,
                    onCheckedChange = { v -> onUpdateSettings { it.copy(enableVibration = v) } }
                )

                if (settings.enableVibration) {
                    ChipSelectorRow(
                        title = "震动节奏模式",
                        options = VibrationPattern.entries.map { it to it.label },
                        selected = settings.vibrationPattern,
                        onSelect = { p -> onUpdateSettings { it.copy(vibrationPattern = p) } }
                    )
                }

                SwitchSettingRow(
                    title = "相机闪光灯高频爆闪",
                    subtitle = "暗光环境或桌面上快速一眼定位手机位置",
                    checked = settings.enableFlashlightStrobe,
                    onCheckedChange = { v -> onUpdateSettings { it.copy(enableFlashlightStrobe = v) } }
                )

                SwitchSettingRow(
                    title = "手表重新连接后自动停止警报",
                    subtitle = "你折返拿手机、手表重新连上蓝牙时自动解除警报",
                    checked = settings.autoStopOnReconnect,
                    onCheckedChange = { v -> onUpdateSettings { it.copy(autoStopOnReconnect = v) } }
                )

                SwitchSettingRow(
                    title = "重连解除时播放轻提示音与短震",
                    subtitle = "手表重连取消警报后发出两声轻快确认音",
                    checked = settings.reconnectFeedbackBeep,
                    onCheckedChange = { v -> onUpdateSettings { it.copy(reconnectFeedbackBeep = v) } },
                    showDivider = false
                )
            }
        }

        item { Spacer(Modifier.height(16.dp)) }
    }
}
