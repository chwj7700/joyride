#!/usr/bin/env bash
set -euo pipefail
export PATH="$ANDROID_HOME/cmdline-tools/latest/bin:$ANDROID_HOME/platform-tools:$ANDROID_HOME/emulator:$PATH"
image='system-images;android-35;google_apis;x86_64'
sdkmanager 'emulator' "$image" > /dev/null
echo no | avdmanager create avd -n bubble -k "$image" --device pixel_6 -p "$RUNNER_TEMP/bubble.avd"
echo 'hw.keyboard=no' >> "$RUNNER_TEMP/bubble.avd/config.ini"
sudo chown "$USER" /dev/kvm
emulator -avd bubble -no-window -no-snapshot -no-audio -gpu swiftshader_indirect -no-boot-anim > "$RUNNER_TEMP/emulator.log" 2>&1 &
trap 'adb emu kill || true; tail -20 "$RUNNER_TEMP/emulator.log"' EXIT
bash gradlew --no-daemon -PoverlayEmulator assembleDebug assembleDebugAndroidTest
timeout 180 adb wait-for-device
timeout 180 bash -c 'until adb shell getprop sys.boot_completed | grep -q 1; do sleep 2; done'
adb shell input keyevent 82
adb shell settings put secure show_ime_with_hard_keyboard 1
adb install app/build/outputs/apk/debug/app-debug.apk
adb install app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
adb shell settings put secure enabled_accessibility_services inc.fun.joyride.debug/inc.fun.joyride.skydive.SkydiveWindows
adb shell settings put secure accessibility_enabled 1
adb shell am instrument -w -e overlayEmulator true -e class inc.fun.joyride.skydive.BubbleWindowTest +  inc.fun.joyride.debug.test/androidx.test.runner.AndroidJUnitRunner | tee "$RUNNER_TEMP/bubble-test.log"
grep -q 'OK (1 test)' "$RUNNER_TEMP/bubble-test.log"
