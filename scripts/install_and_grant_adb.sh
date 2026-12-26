#!/usr/bin/env bash
set -euo pipefail

PKG="com.wristguard.app"
SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
PROJECT_DIR="$(cd "${SCRIPT_DIR}/.." && pwd)"
APK_PATH="${1:-${PROJECT_DIR}/app/build/outputs/apk/debug/app-debug.apk}"

echo "============================================================"
echo "  机守卫 (WristGuard) · Android 一键安装与满血 ADB 放权"
echo "============================================================"

if ! command -v adb >/dev/null 2>&1; then
  echo "❌ 未检测到 adb，请确认 Android Platform-Tools 已加入 PATH。"
  exit 1
fi

echo "1. 检查已连接的 ADB 设备..."
DEVICES=$(adb devices | awk 'NR>1 && $2=="device"{print $1}')
if [ -z "${DEVICES}" ]; then
  echo "❌ 未检测到已授权的安卓设备。请："
  echo "   - 用数据线连接 Android 手机"
  echo "   - 在开发者选项中开启「USB 调试」和「仅充电模式下允许 ADB 调试」"
  echo "   - 在手机弹窗点击允许 USB 调试"
  exit 1
fi
echo "✅ 检测到设备: ${DEVICES}"

if [ -f "${APK_PATH}" ]; then
  echo "2. 安装 APK: ${APK_PATH}"
  adb install -r -g "${APK_PATH}" || adb install -r "${APK_PATH}"
else
  echo "⚠️ 未找到 ${APK_PATH}，跳过安装，直接对已安装的 ${PKG} 执行 ADB 放权..."
fi

echo "3. 授予全部运行期权限与 ADB 特权..."
for PERM in \
  android.permission.BLUETOOTH_CONNECT \
  android.permission.BLUETOOTH_SCAN \
  android.permission.POST_NOTIFICATIONS \
  android.permission.ACCESS_FINE_LOCATION \
  android.permission.ACCESS_COARSE_LOCATION \
  android.permission.READ_PHONE_STATE \
  android.permission.CAMERA \
  android.permission.WRITE_SECURE_SETTINGS
do
  adb shell pm grant "${PKG}" "${PERM}" 2>/dev/null && echo "   ✔ pm grant ${PERM}" || echo "   - 跳过/已授予 ${PERM}"
done

echo "4. 放行电池优化 Doze 白名单与 App Standby Bucket..."
adb shell dumpsys deviceidle whitelist "+${PKG}" || true
adb shell am set-standby-bucket "${PKG}" active 2>/dev/null || true
adb shell am set-standby-bucket "${PKG}" exempted 2>/dev/null || true

echo "5. 放行全部后台、锁屏全屏弹窗与悬浮窗 AppOps..."
for OP in \
  RUN_IN_BACKGROUND \
  RUN_ANY_IN_BACKGROUND \
  START_FOREGROUND \
  SYSTEM_ALERT_WINDOW \
  USE_FULL_SCREEN_INTENT \
  SCHEDULE_EXACT_ALARM \
  WAKE_LOCK \
  VIBRATE \
  PLAY_AUDIO \
  TAKE_AUDIO_FOCUS
do
  adb shell cmd appops set "${PKG}" "${OP}" allow 2>/dev/null && echo "   ✔ appops ${OP} allow" || true
done

echo "6. 授予勿扰穿透权限 & 绑定系统通知监听守护..."
adb shell cmd notification allow_dnd "${PKG}" 2>/dev/null && echo "   ✔ 勿扰模式穿透已开启" || true
adb shell cmd notification allow_listener "${PKG}/com.wristguard.app.service.GuardNotificationListenerService" 2>/dev/null \
  && echo "   ✔ 系统通知监听守护已绑定" || true

echo "7. 绑定无障碍防杀守护（安全追加，不覆盖现有无障碍服务）..."
ACC_SERVICE="${PKG}/com.wristguard.app.service.GuardAccessibilityService"
CURRENT_ACC=$(adb shell settings get secure enabled_accessibility_services 2>/dev/null | tr -d '\r')
if [ -z "${CURRENT_ACC}" ] || [ "${CURRENT_ACC}" = "null" ]; then
  NEW_ACC="${ACC_SERVICE}"
elif [[ ":${CURRENT_ACC}:" == *":${ACC_SERVICE}:"* ]]; then
  NEW_ACC="${CURRENT_ACC}"
else
  NEW_ACC="${CURRENT_ACC}:${ACC_SERVICE}"
fi
adb shell settings put secure enabled_accessibility_services "${NEW_ACC}" 2>/dev/null || true
adb shell settings put secure accessibility_enabled 1 2>/dev/null || true
echo "   ✔ 无障碍防杀守护已写入系统配置"

echo "8. 若已安装 Shizuku，顺手通过 ADB 一键激活 Shizuku 服务..."
SHIZUKU_PKG="moe.shizuku.privileged.api"
if SHIZUKU_APK=$(adb shell pm path "${SHIZUKU_PKG}" 2>/dev/null | head -n 1 | tr -d '\r' | sed 's/^package://') && [ -n "${SHIZUKU_APK}" ]; then
  SHIZUKU_DIR=$(dirname "${SHIZUKU_APK}")
  adb shell dumpsys deviceidle whitelist "+${SHIZUKU_PKG}" >/dev/null 2>&1 || true
  adb shell cmd appops set "${SHIZUKU_PKG}" RUN_ANY_IN_BACKGROUND allow >/dev/null 2>&1 || true
  if adb shell "${SHIZUKU_DIR}/lib/arm64/libshizuku.so" 2>/dev/null; then
    echo "   ✔ Shizuku 服务已通过 libshizuku.so 激活"
  elif adb shell sh /sdcard/Android/data/${SHIZUKU_PKG}/start.sh 2>/dev/null; then
    echo "   ✔ Shizuku 服务已通过 start.sh 激活"
  else
    echo "   - 请打开一次 Shizuku App 后再运行激活"
  fi
else
  echo "   - 未检测到 Shizuku（如需通道 3 的 Approach LSTO 底层预警，安装 Shizuku 后重跑本脚本即可一键激活）"
fi

echo "9. 重启机守卫以确保 Shizuku Binder 立即握手并拉起常驻前台守护服务..."
adb shell am force-stop "${PKG}" >/dev/null 2>&1 || true
sleep 1
adb shell am start -n "${PKG}/.MainActivity" >/dev/null 2>&1 || true

echo ""
echo "============================================================"
echo "🎉 ADB 满血放权全部完成！请在手机上完成最后 2 步手动锁定："
echo "  1) 在机守卫「保活」页点【应用启动管理】→ 关闭自动管理 → 全开："
echo "     ✔ 允许自启动   ✔ 允许关联启动   ✔ 允许后台活动"
echo "  2) 打开手机最近任务界面，下拉「机守卫」卡片加上小锁"
echo "  3) 在机守卫首页勾选手表，或在「耳机盒」页运行差分探针 / 绑定信标验证！"
echo "============================================================"
