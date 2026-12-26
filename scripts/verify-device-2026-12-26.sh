#!/bin/bash
# 2026-12-26 真机待验证项：内置 trace / Dobby arm32 faccessat / 四应用重打包
# 用法：ANDROID_SERIAL=6T7D7PDITKNNBUPF ./scripts/verify-device-2026-12-26.sh [--repack]
# 默认只跑非破坏项（faccessat 测试 + e2e trace + 快手）；加 --repack 会卸载原版
# 加 --consent-only 只自动点掉兼容/隐私弹窗（不改任何数据）
# 微信/抖音/小红书（用户已确认数据可丢）并装 ratel 重打包包。
set -u
export ANDROID_HOME=${ANDROID_HOME:-/Users/wangjie/Library/Android/sdk}
A="$ANDROID_HOME/platform-tools/adb"
S=${ANDROID_SERIAL:-6T7D7PDITKNNBUPF}
REPACK=0; [ "${1:-}" = "--repack" ] && REPACK=1
RATEL=/Users/wangjie/IdeaProjects/trjn/ratel2
KSS=/tmp/ratel_tests
run() { perl -e 'alarm 120; exec @ARGV' "$@"; }
# 自动处理首次启动/重启弹窗：
# 1) 小米/HyperOS 对旧 targetSdk 应用（如快手 14.x targetSdk30）弹「此应用与最新版 Android
#    不兼容」→ 点系统「确定」；
# 2) 应用自己的隐私协议弹窗（小红书/微信/抖音/快手等）→ 点「同意」/「同意并继续」等。
# 不处理会挡住启动，自动化里不要误判成卡死。可单独跑 --consent-only 只处理弹窗。
auto_consent() {
  for _ in 1 2 3 4; do
    run $A -s "$S" shell "uiautomator dump /data/local/tmp/ui.xml >/dev/null 2>&1"
    local xml tap
    xml=$(run $A -s "$S" shell "cat /data/local/tmp/ui.xml" 2>/dev/null)
    if echo "$xml" | grep -q '此应用与最新版 Android 不兼容'; then
      tap=$(printf '%s' "$xml" | /usr/bin/python3 -c '
import sys,re
s=sys.stdin.read()
for m in re.finditer(r"<node[^>]*>", s):
    t=m.group(0); tm=re.search(r"text=\"([^\"]*)\"", t); b=re.search(r"bounds=\"\[(\d+),(\d+)\]\[(\d+),(\d+)\]\"", t)
    if tm and b and tm.group(1)=="确定":
        print((int(b.group(1))+int(b.group(3)))//2, (int(b.group(2))+int(b.group(4)))//2); break
')
      [ -z "$tap" ] && tap="894 1350"
      run $A -s "$S" shell "input tap $tap"
      echo "[compat] 点了「此应用与最新版 Android 不兼容」的确定 ($tap)"
      sleep 1
      continue
    fi
    tap=$(printf '%s' "$xml" | /usr/bin/python3 -c '
import sys,re
s=sys.stdin.read()
for m in re.finditer(r"<node[^>]*>", s):
    t=m.group(0); tm=re.search(r"text=\"([^\"]*)\"", t); b=re.search(r"bounds=\"\[(\d+),(\d+)\]\[(\d+),(\d+)\]\"", t)
    if not tm or not b: continue
    txt=tm.group(1).strip()
    if txt and "不同意" not in txt and (txt in ("同意","我同意","同意并继续","同意并使用","接受","同意并进入","同意协议") or txt.startswith("同意")):
        print((int(b.group(1))+int(b.group(3)))//2, (int(b.group(2))+int(b.group(4)))//2); break
')
    if [ -n "$tap" ]; then
      run $A -s "$S" shell "input tap $tap"
      echo "[consent] 点了隐私协议「同意」($tap)"
      sleep 2
    else
      break
    fi
  done
}
for i in $(seq 1 24); do $A devices | grep -q "$S" && break; sleep 5; done
if ! $A devices | grep -q "$S"; then echo "设备 $S 不在线"; exit 1; fi
if [ "${1:-}" = "--consent-only" ]; then
  auto_consent
  exit 0
fi

echo "=== 1. Dobby arm32 faccessat 独立测试 ==="
run $A -s "$S" push /tmp/dobby_armv7_test3 /data/local/tmp/dobby_armv7_test3 >/dev/null 2>&1
run $A -s "$S" shell "chmod 755 /data/local/tmp/dobby_armv7_test3; /data/local/tmp/dobby_armv7_test3; echo RC=\$?" 2>&1 | tail -12

echo "=== 2. e2e trace（配置见 examples/e2e-host/build/e2e-venv-ws/project.yaml） ==="
run $A -s "$S" install -r "$RATEL/examples/e2e-host/build/e2e-venv-ws/out/com.ratel.e2ehost-v1.0-ratel.apk" 2>&1 | tail -2
run $A -s "$S" logcat -c 2>/dev/null
run $A -s "$S" shell "am force-stop com.ratel.e2ehost; monkey -p com.ratel.e2ehost -c android.intent.category.LAUNCHER 1" >/dev/null 2>&1
sleep 2; auto_consent; sleep 3
run $A -s "$S" logcat -d 2>/dev/null | grep -E "RatelTrace|trace:" | tail -15 | cut -c1-230

echo "=== 3. 快手 32 位 MULTI（恢复 faccessat hook） ==="
run $A -s "$S" install -r "$KSS/ks/out/com.smile.gifmaker-v14.11.30.51813-ratel.apk" 2>&1 | tail -2
run $A -s "$S" logcat -c 2>/dev/null
run $A -s "$S" shell "am force-stop com.smile.gifmaker; monkey -p com.smile.gifmaker -c android.intent.category.LAUNCHER 1" >/dev/null 2>&1
sleep 2; auto_consent; sleep 8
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
    sleep 2; auto_consent; sleep 10
    run $A -s "$S" logcat -d 2>/dev/null | grep -E "RatelLoader: (virtualEnv: model|envMock: installed|signature proxy|module entry)|Fatal signal|FATAL EXCEPTION|Process: $pkg" | tail -10 | cut -c1-220
    run $A -s "$S" shell "dumpsys activity activities | grep -E 'topResumedActivity' | head -1"
  done <<LIST
com.tencent.mm $KSS/wechat/out/com.tencent.mm-v8.0.81-ratel.apk
com.ss.android.ugc.aweme $KSS/douyin/out/com.ss.android.ugc.aweme-v41.7.0-ratel.apk
com.xingin.xhs $KSS/xhs/out/com.xingin.xhs-v9.60.0-ratel.apk
LIST
fi
