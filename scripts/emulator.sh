#!/usr/bin/env bash
set -euo pipefail
umask 077

fail() { printf '%s\n' "$*" >&2; exit 1; }

sdk=${ANDROID_HOME:?请设置 ANDROID_HOME}
avd=${PROJECT_AVD:?}
package=${PROJECT_PACKAGE:?}
adb=${ADB:-"$sdk/platform-tools/adb"}
emulator="$sdk/emulator/emulator"
state="${XDG_CACHE_HOME:-$HOME/.cache}/android-qa/$avd"
unset ANDROID_SERIAL

if [[ $1 == doctor ]]; then
    [[ ${ANDROID_SDK_ROOT:-$sdk} == "$sdk" ]] || fail 'ANDROID_HOME 与 ANDROID_SDK_ROOT 不一致'
    [[ -f $sdk/platforms/android-37.0/android.jar ]] || fail '缺少 Android SDK Platform 37.0'
    [[ -x $sdk/build-tools/37.0.0/apksigner ]] || fail '缺少 Build Tools 37.0.0'
    [[ -x $sdk/cmdline-tools/latest/bin/sdkmanager ]] || fail '缺少 Command-line Tools'
    [[ -f $sdk/system-images/android-37.0/google_apis/x86_64/system.img ]] || fail '缺少 API 37 Google APIs x86_64 镜像'
    [[ -x ${JAVA_HOME:?请设置 JAVA_HOME}/bin/javac ]] || fail '需要 JDK 21'
    version=$("$JAVA_HOME/bin/javac" -version)
    [[ $version == 'javac 21.'* ]] || fail "需要 JDK 21，当前 $version"
    printf '%s (%s)\nSDK: %s\nAVD: %s\n' "$version" "$JAVA_HOME" "$sdk" "$avd"
    "$adb" version
    "$emulator" -accel-check
    "$emulator" -list-avds | grep -Fx "$avd" || fail "未找到 $avd"
    exit 0
fi

find_device() {
    local candidate status rest name devices
    serial=''
    devices=$(timeout 8 "$adb" devices) || fail '无法枚举设备，请检查本机 ADB 服务'
    while read -r candidate status rest; do
        [[ $candidate =~ ^emulator-[0-9]+$ && $status == device ]] || continue
        name=$(timeout 5 "$adb" -s "$candidate" emu avd name 2>/dev/null | tr -d '\r') || continue
        [[ ${name%%$'\n'*} == "$avd" ]] || continue
        [[ -z $serial ]] || fail "多个实例使用 $avd，请先关闭多余实例"
        serial=$candidate
    done <<<"$devices"
}

device() { "$adb" -s "${serial:?}" "$@"; }

mkdir -p "$state"
if ! timeout 5 "$adb" start-server; then
    [[ -z ${ADB_SERVER_SOCKET:-}${ANDROID_ADB_SERVER_PORT:-}${ANDROID_ADB_SERVER_ADDRESS:-} ]] || fail '自定义 ADB 服务不可用'
    nohup "$adb" server nodaemon </dev/null >"$state/adb.log" 2>&1 &
    sleep 1
    timeout 5 "$adb" start-server || fail "ADB 启动失败，请检查 $state/adb.log"
fi
find_device
if [[ $1 == start ]]; then
    if [[ -z $serial ]]; then
        options=(-avd "$avd" -no-snapshot -no-audio -memory 4096 -gpu software)
        [[ ${EMU_WINDOW:-0} == 1 ]] || options+=(-no-window)
        nohup "$emulator" "${options[@]}" </dev/null >"$state/emulator.log" 2>&1 &
        launcher=$!
    fi
    until [[ -n $serial && $(timeout 5 "$adb" -s "$serial" shell getprop sys.boot_completed 2>/dev/null | tr -d '\r') == 1 ]]; do
        if [[ -n ${launcher:-} ]] && ! kill -0 "$launcher" 2>/dev/null; then
            fail "模拟器已退出，检查 $state/emulator.log"
        fi
        (( SECONDS < 180 )) || fail "启动超时，检查 $state/emulator.log"
        sleep 2
        find_device
    done
    printf '%s: %s\n' "$avd" "$serial"
    exit 0
fi

[[ -n $serial ]] || fail "$avd 未连接，请先执行 just emulator"
case $1 in
    stop) device emu kill ;;
    install) device install -r "${PROJECT_APK:?}" ;;
    run) device shell am start -W -n "$package/.MainActivity" ;;
    screenshot)
        image=$(mktemp "$state/screen-XXXXXXXX.png")
        device exec-out screencap -p >"$image"
        [[ -s $image ]] || fail '截图为空'
        printf '%s\n' "$image"
        ;;
    logs)
        pid=$(device shell pidof -s "$package" | tr -d '\r') || fail "请先启动 $package"
        [[ $pid =~ ^[0-9]+$ ]] || fail "找不到 $package 的主进程"
        device logcat --pid="$pid"
        ;;
    *) fail "未知操作: $1" ;;
esac
