package com.wristguard.app.ui.alarm

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.NotificationsActive
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.wristguard.app.WristGuardApp
import com.wristguard.app.data.DismissMode
import com.wristguard.app.data.GuardSettings
import com.wristguard.app.data.GuardStateHolder
import com.wristguard.app.engine.AlarmEngine
import kotlinx.coroutines.delay
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class LockScreenAlarmActivity : ComponentActivity() {

    private val dismissReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            finishAndRemoveTask()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        setShowWhenLocked(true)
        setTurnScreenOn(true)
        window.addFlags(
            WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON or
                WindowManager.LayoutParams.FLAG_ALLOW_LOCK_WHILE_SCREEN_ON
        )

        ContextCompat.registerReceiver(
            this,
            dismissReceiver,
            IntentFilter(AlarmEngine.ACTION_DISMISS_LOCKSCREEN_UI),
            ContextCompat.RECEIVER_NOT_EXPORTED
        )

        val fallbackName = intent.getStringExtra(EXTRA_DEVICE_NAME) ?: "已监控蓝牙设备"
        val fallbackReason = intent.getStringExtra(EXTRA_REASON) ?: "蓝牙连接已断开"
        val isTest = intent.getBooleanExtra(EXTRA_IS_TEST, false)

        setContent {
            val app = WristGuardApp.instance
            val settings by app.settingsRepository.settingsFlow.collectAsState(initial = GuardSettings())
            val runtime by GuardStateHolder.state.collectAsState()

            val deviceName = runtime.activeAlarmDeviceName ?: fallbackName
            val reason = runtime.activeAlarmReason ?: fallbackReason
            val sinceMs = runtime.activeAlarmSinceMs.takeIf { it > 0L } ?: System.currentTimeMillis()

            LockScreenAlarmScreen(
                deviceName = deviceName,
                reason = reason,
                sinceMs = sinceMs,
                isTest = runtime.isTestAlarm || isTest,
                dismissMode = settings.dismissMode,
                autoStopOnReconnect = settings.autoStopOnReconnect,
                onDismiss = {
                    app.alarmEngine.stopAlarm(manualDismiss = true, reason = "锁屏页手动关闭")
                    finishAndRemoveTask()
                }
            )
        }
    }

    override fun onDestroy() {
        runCatching { unregisterReceiver(dismissReceiver) }
        super.onDestroy()
    }

    companion object {
        const val EXTRA_DEVICE_NAME = "extra_device_name"
        const val EXTRA_REASON = "extra_reason"
        const val EXTRA_IS_TEST = "extra_is_test"
    }
}

@Composable
private fun LockScreenAlarmScreen(
    deviceName: String,
    reason: String,
    sinceMs: Long,
    isTest: Boolean,
    dismissMode: DismissMode,
    autoStopOnReconnect: Boolean,
    onDismiss: () -> Unit
) {
    val infinite = rememberInfiniteTransition(label = "alarm_pulse")
    val pulseScale by infinite.animateFloat(
        initialValue = 0.94f,
        targetValue = 1.12f,
        animationSpec = infiniteRepeatable(
            animation = tween(650, easing = LinearEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "pulse_scale"
    )
    val bgAlpha by infinite.animateFloat(
        initialValue = 0.25f,
        targetValue = 0.55f,
        animationSpec = infiniteRepeatable(
            animation = tween(750, easing = LinearEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "bg_alpha"
    )

    val timeStr = remember(sinceMs) {
        SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date(sinceMs))
    }

    MaterialTheme {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(
                    Brush.verticalGradient(
                        listOf(
                            Color(0xFF1F0404),
                            Color(0xFF7F1D1D).copy(alpha = bgAlpha + 0.35f),
                            Color(0xFF120202)
                        )
                    )
                )
                .padding(horizontal = 24.dp, vertical = 48.dp)
        ) {
            Column(
                modifier = Modifier.fillMaxSize(),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.SpaceBetween
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Surface(
                        color = Color(0xFFDC2626),
                        shape = RoundedCornerShape(999.dp)
                    ) {
                        Text(
                            text = if (isTest) "模拟测试警报" else "防丢警报已拉响",
                            color = Color.White,
                            fontWeight = FontWeight.Bold,
                            fontSize = 14.sp,
                            modifier = Modifier.padding(horizontal = 18.dp, vertical = 6.dp)
                        )
                    }
                    Spacer(Modifier.height(14.dp))
                    Text(
                        text = "触发时间 $timeStr",
                        color = Color(0xFFFCA5A5),
                        fontSize = 15.sp
                    )
                }

                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Box(
                        modifier = Modifier
                            .size(136.dp)
                            .scale(pulseScale)
                            .clip(CircleShape)
                            .background(Color(0xFFEF4444).copy(alpha = 0.28f)),
                        contentAlignment = Alignment.Center
                    ) {
                        Box(
                            modifier = Modifier
                                .size(96.dp)
                                .clip(CircleShape)
                                .background(Color(0xFFDC2626)),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = if (isTest) Icons.Rounded.NotificationsActive else Icons.Rounded.Warning,
                                contentDescription = null,
                                tint = Color.White,
                                modifier = Modifier.size(52.dp)
                            )
                        }
                    }

                    Spacer(Modifier.height(28.dp))
                    Text(
                        text = "手机可能忘带了！",
                        color = Color.White,
                        fontSize = 30.sp,
                        fontWeight = FontWeight.ExtraBold,
                        textAlign = TextAlign.Center
                    )
                    Spacer(Modifier.height(10.dp))
                    Text(
                        text = deviceName,
                        color = Color(0xFFFDE047),
                        fontSize = 22.sp,
                        fontWeight = FontWeight.Bold,
                        textAlign = TextAlign.Center
                    )
                    Spacer(Modifier.height(8.dp))
                    Text(
                        text = reason,
                        color = Color(0xFFFECACA),
                        fontSize = 15.sp,
                        textAlign = TextAlign.Center
                    )
                    if (autoStopOnReconnect && !isTest) {
                        Spacer(Modifier.height(12.dp))
                        Text(
                            text = "手表重新靠近连回手机后，警报将自动解除",
                            color = Color(0xFF93C5FD),
                            fontSize = 13.sp,
                            textAlign = TextAlign.Center
                        )
                    }
                }

                DismissControlBlock(
                    dismissMode = dismissMode,
                    onDismiss = onDismiss
                )
            }
        }
    }
}

@Composable
private fun DismissControlBlock(
    dismissMode: DismissMode,
    onDismiss: () -> Unit
) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        when (dismissMode) {
            DismissMode.SINGLE_TAP -> {
                Button(
                    onClick = onDismiss,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = Color.White,
                        contentColor = Color(0xFF991B1B)
                    ),
                    shape = RoundedCornerShape(20.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(64.dp)
                ) {
                    Text(
                        text = "立即停止警报",
                        fontSize = 20.sp,
                        fontWeight = FontWeight.ExtraBold
                    )
                }
            }

            DismissMode.LONG_PRESS -> {
                var holding by remember { mutableStateOf(false) }
                var progress by remember { mutableFloatStateOf(0f) }

                LaunchedEffect(holding) {
                    if (holding) {
                        val totalSteps = 30
                        for (i in 1..totalSteps) {
                            if (!holding) break
                            progress = i / totalSteps.toFloat()
                            delay(50L)
                        }
                        if (holding && progress >= 0.99f) {
                            onDismiss()
                        }
                    } else {
                        progress = 0f
                    }
                }

                Surface(
                    color = Color.White.copy(alpha = if (holding) 0.95f else 0.90f),
                    shape = RoundedCornerShape(22.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(72.dp)
                        .pointerInput(Unit) {
                            detectTapGestures(
                                onPress = {
                                    holding = true
                                    tryAwaitRelease()
                                    holding = false
                                }
                            )
                        }
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(horizontal = 20.dp),
                        verticalArrangement = Arrangement.Center,
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Text(
                            text = if (holding) "请继续按住以停止警报..." else "长按 1.5 秒关闭警报（防误触）",
                            color = Color(0xFF991B1B),
                            fontSize = 18.sp,
                            fontWeight = FontWeight.ExtraBold
                        )
                        if (progress > 0f) {
                            Spacer(Modifier.height(8.dp))
                            LinearProgressIndicator(
                                progress = { progress },
                                color = Color(0xFFDC2626),
                                trackColor = Color(0xFFFECACA),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(6.dp)
                                    .clip(RoundedCornerShape(3.dp))
                            )
                        }
                    }
                }
            }

            DismissMode.SLIDE -> {
                var sliderPos by remember { mutableFloatStateOf(0f) }
                Surface(
                    color = Color.White.copy(alpha = 0.16f),
                    shape = RoundedCornerShape(22.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(horizontal = 20.dp, vertical = 14.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Text(
                            text = "向右滑到底关闭警报 →",
                            color = Color.White,
                            fontSize = 16.sp,
                            fontWeight = FontWeight.Bold
                        )
                        Spacer(Modifier.height(6.dp))
                        Slider(
                            value = sliderPos,
                            onValueChange = {
                                sliderPos = it
                                if (it >= 0.96f) {
                                    onDismiss()
                                }
                            },
                            onValueChangeFinished = {
                                if (sliderPos < 0.96f) sliderPos = 0f
                            },
                            colors = SliderDefaults.colors(
                                thumbColor = Color.White,
                                activeTrackColor = Color(0xFFEF4444),
                                inactiveTrackColor = Color.White.copy(alpha = 0.35f)
                            )
                        )
                    }
                }
            }
        }
    }
}
