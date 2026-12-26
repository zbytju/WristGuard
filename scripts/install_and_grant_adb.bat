@echo off
chcp 65001 >nul
set PKG=com.wristguard.app
set APK=%~dp0..\app\build\outputs\apk\debug\app-debug.apk

echo ============================================================
echo   机守卫 (WristGuard) - Android 一键安装与满血 ADB 放权
echo ============================================================

if exist "%APK%" (
  echo [1/6] 安装 APK...
  adb install -r -g "%APK%"
) else (
  echo 未找到 %APK%，直接执行 ADB 放权...
)

echo [2/6] 授予运行期权限与 WRITE_SECURE_SETTINGS...
for %%P in (
  android.permission.BLUETOOTH_CONNECT
  android.permission.BLUETOOTH_SCAN
  android.permission.POST_NOTIFICATIONS
  android.permission.ACCESS_FINE_LOCATION
  android.permission.ACCESS_COARSE_LOCATION
  android.permission.READ_PHONE_STATE
  android.permission.CAMERA
  android.permission.WRITE_SECURE_SETTINGS
) do (
  adb shell pm grant %PKG% %%P 2>nul
)

echo [3/6] 电池优化白名单与 Standby Bucket...
adb shell dumpsys deviceidle whitelist +%PKG%
adb shell am set-standby-bucket %PKG% active 2>nul

echo [4/6] 放行后台、锁屏全屏强提醒与悬浮窗 AppOps...
for %%O in (
  RUN_IN_BACKGROUND
  RUN_ANY_IN_BACKGROUND
  START_FOREGROUND
  SYSTEM_ALERT_WINDOW
  USE_FULL_SCREEN_INTENT
  SCHEDULE_EXACT_ALARM
  WAKE_LOCK
  VIBRATE
) do (
  adb shell cmd appops set %PKG% %%O allow 2>nul
)

echo [5/6] 勿扰穿透与通知监听守护绑定...
adb shell cmd notification allow_dnd %PKG% 2>nul
adb shell cmd notification allow_listener %PKG%/com.wristguard.app.service.GuardNotificationListenerService 2>nul

echo [6/6] 启动机守卫...
adb shell am start -n %PKG%/.MainActivity

echo.
echo 完成！请在系统「应用启动管理」关闭自动管理并全开三项，再于最近任务加锁。
pause
