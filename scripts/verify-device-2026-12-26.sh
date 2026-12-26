#!/bin/bash
# 2026-12-26 真机待验证项：内置 trace / Dobby arm32 faccessat / 四应用重打包
# 用法：ANDROID_SERIAL=6T7D7PDITKNNBUPF ./scripts/verify-device-2026-12-26.sh [--repack]
# 默认只跑非破坏项（faccessat 测试 + e2e trace + 快手）；加 --repack 会卸载原版
# 微信/抖音/小红书（用户已确认数据可丢）并装 ratel 重打包包。
set -u
export ANDROID_HOME=${ANDROID_HOME:-/Users/wangjie/Library/Android/sdk}
A="$ANDROID_HOME/platform-tools/adb"
S=${ANDROID_SERIAL:-6T7D7PDITKNNBUPF}
REPACK=0; [ "${1:-}" = "--repack" ] && REPACK=1
RATEL=/Users/wangjie/IdeaProjects/trjn/ratel2
KSS=/tmp/ratel_tests
run() { perl -e 'alarm 120; exec @ARGV' "$@"; }
# 小米/HyperOS 对旧 targetSdk 应用（如快手 14.x targetSdk30、小红书 9.16）每次重启会弹
# 「此应用与最新版 Android 不兼容」系统弹窗，不点确定会挡住启动；自动化里先点掉，别当卡死。
dismiss_compat() {
  run $A -s "$S" shell "uiautomator dump /data/local/tmp/ui.xml >/dev/null 2>&1"
  if run $A -s "$S" shell "cat /data/local/tmp/ui.xml" 2>/dev/null | grep -q '此应用与最新版 Android 不兼容'; then
    run $A -s "$S" shell "input tap 894 1350"
    sleep 1
    echo "[compat] 点了「此应用与最新版 Android 不兼容」的确定"
  fi
}
for i in $(seq 1 24); do $A devices | grep -q "$S" && break; sleep 5; done
if ! $A devices | grep -q "$S"; then echo "设备 $S 不在线"; exit 1; fi

echo "=== 1. Dobby arm32 faccessat 独立测试 ==="
run $A -s "$S" push /tmp/dobby_armv7_test3 /data/local/tmp/dobby_armv7_test3 >/dev/null 2>&1
run $A -s "$S" shell "chmod 755 /data/local/tmp/dobby_armv7_test3; /data/local/tmp/dobby_armv7_test3; echo RC=\$?" 2>&1 | tail -12

echo "=== 2. e2e trace（配置见 examples/e2e-host/build/e2e-venv-ws/project.yaml） ==="
run $A -s "$S" install -r "$RATEL/examples/e2e-host/build/e2e-venv-ws/out/com.ratel.e2ehost-v1.0-ratel.apk" 2>&1 | tail -2
run $A -s "$S" logcat -c 2>/dev/null
run $A -s "$S" shell "am force-stop com.ratel.e2ehost; monkey -p com.ratel.e2ehost -c android.intent.category.LAUNCHER 1" >/dev/null 2>&1
sleep 2; dismiss_compat; sleep 3
run $A -s "$S" logcat -d 2>/dev/null | grep -E "RatelTrace|trace:" | tail -15 | cut -c1-230

echo "=== 3. 快手 32 位 MULTI（恢复 faccessat hook） ==="
run $A -s "$S" install -r "$KSS/ks/out/com.smile.gifmaker-v14.11.30.51813-ratel.apk" 2>&1 | tail -2
run $A -s "$S" logcat -c 2>/dev/null
run $A -s "$S" shell "am force-stop com.smile.gifmaker; monkey -p com.smile.gifmaker -c android.intent.category.LAUNCHER 1" >/dev/null 2>&1
sleep 2; dismiss_compat; sleep 8
run $A -s "$S" logcat -d 2>/dev/null | grep -E "RatelLoader: (virtualEnv: model|envMock: installed)|Fatal signal|FATAL EXCEPTION|Process: com.smile.gifmaker" | tail -8 | cut -c1-200
run $A -s "$S" shell "dumpsys activity activities | grep -E 'topResumedActivity' | head -1"

if [ "$REPACK" = "1" ]; then
  echo "=== 4. 卸载原版微信/抖音/小红书并装 ratel 重打包包（数据会丢） ==="
  while read -r pkg apk; do
    [ -z "$pkg" ] && continue
    echo "--- $pkg"
    run $A -s "$S" uninstall "$pkg" >/dev/null 2>&1
    run $A -s "$S" install -r "$apk" 2>&1 | tail -1
    run $A -s "$S" logcat -c 2>/dev/null
    run $A -s "$S" shell "monkey -p $pkg -c android.intent.category.LAUNCHER 1" >/dev/null 2>&1
    sleep 2; dismiss_compat; sleep 10
    run $A -s "$S" logcat -d 2>/dev/null | grep -E "RatelLoader: (virtualEnv: model|envMock: installed|signature proxy|module entry)|Fatal signal|FATAL EXCEPTION|Process: $pkg" | tail -10 | cut -c1-220
    run $A -s "$S" shell "dumpsys activity activities | grep -E 'topResumedActivity' | head -1"
  done <<LIST
com.tencent.mm $KSS/wechat/out/com.tencent.mm-v8.0.81-ratel.apk
com.ss.android.ugc.aweme $KSS/douyin/out/com.ss.android.ugc.aweme-v41.7.0-ratel.apk
com.xingin.xhs $KSS/xhs/out/com.xingin.xhs-v9.60.0-ratel.apk
LIST
fi
