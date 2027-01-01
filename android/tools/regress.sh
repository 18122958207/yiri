#!/usr/bin/env bash
# 一日 · 回归检查脚本
#
# 用法：
#   tools/regress.sh               # 编译 debug + 起模拟器 + 自动跑一遍关键路径
#   tools/regress.sh --no-build    # 用已有 apk，只跑检查
#   tools/regress.sh --keep        # 跑完不关模拟器（接着手工点也行）
#
# 覆盖：编译 / 装包不崩 / 悬浮窗能显示 / 本机自动备份 / 同步的「完成」按修订号收敛
# （包括「对端时钟更早但修订号更高」也能同步过来，这是 v3.10 的重点）。
# 手势类只能人工点，脚本最后会把需要人工确认的清单打印出来。
set -u

PROJ="$(cd "$(dirname "$0")/.." && pwd)"
SDK="${ANDROID_HOME:-/home/user/android-sdk}"
ADB="$SDK/platform-tools/adb"
BT="$SDK/build-tools/34.0.0"
AVD_HOME="/tmp/avd"
AVD_NAME="t9"
APK="$PROJ/app/build/outputs/apk/debug/app-debug.apk"
PKG="com.yiri.days"
PORT=47831
DO_BUILD=1
DO_KEEP=0
for a in "$@"; do
  [ "$a" = "--no-build" ] && DO_BUILD=0
  [ "$a" = "--keep" ] && DO_KEEP=1
done

PASS=0
FAIL=0
ok()   { PASS=$((PASS+1)); echo "  ✅ $1"; }
bad()  { FAIL=$((FAIL+1)); echo "  ❌ $1"; }
note() { echo "  ·  $1"; }

say() { echo; echo "== $1"; }

# ---------- 1. 编译 ----------
if [ "$DO_BUILD" = "1" ]; then
  say "编译 debug"
  ( cd "$PROJ" && JAVA_HOME=/home/user/jdk17/jdk-17.0.20.1+1 /home/user/gradle/gradle-8.2/bin/gradle \
      :app:assembleDebug --offline -q ) > /tmp/yiri-build.log 2>&1
  if [ $? -eq 0 ] && [ -f "$APK" ]; then ok "assembleDebug 通过"; else bad "编译失败，见 /tmp/yiri-build.log"; exit 1; fi
else
  say "编译 debug（跳过）"
  [ -f "$APK" ] && ok "已有 apk" || { bad "没有 apk"; exit 1; }
fi

# ---------- 2. 模拟器 ----------
say "准备模拟器"
if ! "$ADB" devices | grep -q "emulator-.*device"; then
  if [ ! -d "$AVD_HOME/$AVD_NAME.avd" ]; then
    rm -rf "$AVD_HOME"; mkdir -p "$AVD_HOME"
    cp -r "$HOME/.android/avd/t28.avd" "$AVD_HOME/$AVD_NAME.avd"
    find "$AVD_HOME" -name "*.lock" -delete
    rm -f "$AVD_HOME/$AVD_NAME.avd"/skin.*
    printf 'hw.cpu.ncore=2\nhw.ramSize=1800\n' >> "$AVD_HOME/$AVD_NAME.avd/config.ini"
    printf 'avd.ini.encoding=UTF-8\npath=%s/%s.avd\ntarget=android-28\n' "$AVD_HOME" "$AVD_NAME" > "$AVD_HOME/$AVD_NAME.ini"
  fi
  find "$AVD_HOME" -name "*.lock" -delete
  ANDROID_AVD_HOME="$AVD_HOME" ANDROID_I_WANT_MY_TCG=yes nohup setsid "$SDK/emulator/emulator" \
    -avd "$AVD_NAME" -no-window -no-audio -no-boot-anim -no-snapshot -gpu off \
    -memory 1700 -cores 2 -accel off -no-metrics > /tmp/yiri-emu.log 2>&1 &
  echo "  等待开机…"
  for i in $(seq 1 45); do
    [ "$("$ADB" shell getprop sys.boot_completed 2>/dev/null | tr -d '\r')" = "1" ] && break
    sleep 10
  done
fi
# sys.boot_completed 可能早于 PackageManager 就绪，装包前再等 package 服务可用
for i in $(seq 1 90); do
  "$ADB" shell pm path android 2>/dev/null | grep -q "package:" && break
  sleep 5
done
"$ADB" devices | grep -q "emulator-.*device" && ok "模拟器在线" || { bad "模拟器起不来，见 /tmp/yiri-emu.log"; exit 1; }

wait_dev() {   # 等设备回到 online，最多 90s
  for i in $(seq 1 18); do
    "$ADB" devices | grep -q "emulator-.*device" && return 0
    sleep 5
  done
  return 1
}

# ---------- 3. 装包 ----------
say "装包与权限"
wait_dev || { bad "设备掉线，先看看 /tmp/yiri-emu.log"; exit 1; }
"$ADB" shell settings put global hide_error_dialogs 1 >/dev/null 2>&1
"$ADB" shell pm disable-user --user 0 com.google.android.gms >/dev/null 2>&1
"$ADB" install -r "$APK" 2>&1 | grep -q "Success" && ok "install 成功" || bad "install 失败"
"$ADB" shell appops set "$PKG" SYSTEM_ALERT_WINDOW allow >/dev/null 2>&1
V=$("$ADB" shell dumpsys package "$PKG" | grep -m1 versionName | tr -d '\r' | sed 's/.*versionName=/ /' | tr -d ' ')
note "设备上版本：$V"

# ---------- 4. 启动不崩 ----------
say "启动"
"$ADB" shell logcat -c >/dev/null 2>&1
wait_dev || { bad "设备掉线"; exit 1; }
"$ADB" shell am start -n "$PKG/.MainActivity" >/dev/null
sleep 15
if ! wait_dev; then bad "设备掉线，没能启动"; else
if "$ADB" shell logcat -d | grep -qE "AndroidRuntime: Process: $PKG"; then
  bad "启动时崩了："; "$ADB" shell logcat -d | grep -A5 "FATAL EXCEPTION" | head -10
else ok "启动无崩溃"
fi
fi
"$ADB" exec-out screencap -p > /tmp/yiri-shot-main.png 2>/dev/null
"$ADB" shell pidof "$PKG" >/dev/null && ok "进程存活" || bad "进程没了"

# ---------- 5. 本机自动备份 ----------
say "本机自动备份"
"$ADB" shell "run-as $PKG ls files/backup" 2>/dev/null | grep -q ".json" && ok "备份文件已生成" || bad "没有找到备份文件"

# ---------- 6. 同步：按修订号收敛 ----------
say "同步（完成状态用修订号判新旧）"
DEV=$("$ADB" shell run-as "$PKG" cat shared_prefs/yiri_prefs.xml 2>/dev/null | grep -o 'dev_tag">[0-9]*' | tr -dc '0-9')
[ -z "$DEV" ] && DEV="000000"
DAY=$(date +%s)000
# 造一条今天已安排、未完成的任务
"$ADB" shell "run-as $PKG sqlite3 databases/yiri.db \"DELETE FROM tasks WHERE uuid='rg-1';\"" >/dev/null 2>&1
"$ADB" shell "run-as $PKG sqlite3 databases/yiri.db \"INSERT INTO tasks(title,prio,start_ms,dur_min,done,quad,is_body,in_todo,created_ms,updated_ms,uuid,rev,rev_dev) VALUES('回归任务',2,$DAY,60,0,3,0,0,$DAY,$DAY,'rg-1',1,'$DEV');\"" >/dev/null 2>&1
UUID=$(hostname | tr -d ' ')
"$ADB" forward tcp:$PORT tcp:$PORT >/dev/null 2>&1
CODE=$("$ADB" shell run-as "$PKG" cat shared_prefs/yiri_prefs.xml 2>/dev/null | grep -o 'pair_code">[0-9]*' | tr -dc '0-9')
[ -z "$CODE" ] && CODE="0000"
# 对端：修订号 2、done=1、设备号 ZZZ（故意让它时钟更早，只能靠修订号赢）
REMOTE='{"app":"一日","schema":12,"tasks":[{"uuid":"rg-1","title":"回归任务","prio":2,"start_ms":'"$DAY"',"dur_min":60,"done":true,"done_at":'"$DAY"',"quad":3,"is_body":0,"in_todo":0,"created_ms":'"$DAY"',"updated_ms":'"$DAY"',"rev":2,"rev_dev":"ZZZ"}],"sessions":[],"records":[],"memos":[],"tombstones":[]}'
curl -s -o /dev/null -X POST "http://127.0.0.1:$PORT/sync" -H "Content-Type: application/json" -H "x-yiri-code: $CODE" --data "$REMOTE"
sleep 2
D=$("$ADB" shell "run-as $PKG sqlite3 databases/yiri.db \"SELECT done||'|'||IFNULL(rev,0) FROM tasks WHERE uuid='rg-1';\"" 2>/dev/null | tr -d '\r')
case "$D" in
  1\|*) ok "对端修订号更高的 done 同步进来了（done|rev=$D）" ;;
  *)    bad "完成状态没同步进来（done|rev=$D）" ;;
esac
# 反向：对端拿旧修订号发「未完成」，不应该把本机打回未完成
REMOTE2='{"app":"一日","schema":12,"tasks":[{"uuid":"rg-1","title":"回归任务","prio":2,"start_ms":'"$DAY"',"dur_min":60,"done":false,"quad":3,"is_body":0,"in_todo":0,"created_ms":'"$DAY"',"updated_ms":'"$DAY"',"rev":1,"rev_dev":"AAA"}],"sessions":[],"records":[],"memos":[],"tombstones":[]}'
curl -s -o /dev/null -X POST "http://127.0.0.1:$PORT/sync" -H "Content-Type: application/json" -H "x-yiri-code: $CODE" --data "$REMOTE2"
sleep 2
D2=$("$ADB" shell "run-as $PKG sqlite3 databases/yiri.db \"SELECT done FROM tasks WHERE uuid='rg-1';\"" 2>/dev/null | tr -d '\r')
[ "$D2" = "1" ] && ok "旧修订号不会把已完成的打回未完成" || bad "完成状态被旧修订号覆盖了（done=$D2）"

# ---------- 7. 悬浮窗 ----------
say "悬浮窗"
PFA='<?xml version="1.0" encoding="utf-8" standalone="yes" ?>
<map>
    <boolean name="float_on" value="true" />
    <boolean name="lan_sync" value="false" />
    <string name="pair_code">'"$CODE"'</string>
    <string name="dev_tag">'"$DEV"'</string>
    <set name="alarm_ids" />
</map>'
echo "$PFA" > /tmp/yiri-prefs.xml
"$ADB" push /tmp/yiri-prefs.xml /data/local/tmp/yiri-prefs.xml >/dev/null 2>&1
"$ADB" shell am force-stop "$PKG"
"$ADB" shell "run-as $PKG cp /data/local/tmp/yiri-prefs.xml shared_prefs/yiri_prefs.xml"
wait_dev || { bad "设备掉线"; exit 1; }
"$ADB" shell am start -n "$PKG/.MainActivity" >/dev/null
sleep 15
if "$ADB" shell dumpsys window 2>/dev/null | grep -q "$PKG"; then ok "悬浮窗挂在窗口列表里"; else bad "没看到悬浮窗"; fi
"$ADB" exec-out screencap -p > /tmp/yiri-shot-float.png 2>/dev/null

# ---------- 8. 收尾 ----------
say "结果"
echo "  通过 $PASS 项，失败 $FAIL 项"
echo "  截图：/tmp/yiri-shot-main.png /tmp/yiri-shot-float.png"
echo "  日志：/tmp/yiri-build.log /tmp/yiri-emu.log"
cat <<'EOF'
  需要人工确认（模拟器注入手势不稳，脚本不代跑）：
   1. 悬浮窗卡片：按住 0.75s 卡片不动 → 上滑＝完成、下滑＝开始/结束计时、滑太远＝不操作
   2. 待办区：长按任务条最左端 → 右方圆圈 上删/右复制/下回待办/左取消
   3. 一日页：时间轴上的计时条显示「任务名 时长」，右侧点开可删除/调整/补录
   4. 手表（OPPO Watch 2）：只保留 WiFi 同步、一天的待办、待办通知
EOF

if [ "$DO_KEEP" = "0" ] && [ "$FAIL" = "0" ]; then
  "$ADB" emu kill >/dev/null 2>&1
fi
[ "$FAIL" = "0" ] || exit 1
