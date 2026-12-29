#!/usr/bin/env bash
set -euo pipefail
export PATH="$ANDROID_HOME/cmdline-tools/latest/bin:$ANDROID_HOME/platform-tools:$ANDROID_HOME/emulator:$PATH"
image='system-images;android-35;google_apis;x86_64'
sdkmanager 'emulator' "$image" > /dev/null
export ANDROID_USER_HOME="$RUNNER_TEMP/bubble-home"
export ANDROID_AVD_HOME="$ANDROID_USER_HOME/avd"
mkdir -p "$ANDROID_AVD_HOME"
echo no | avdmanager create avd -n bubble -k "$image" --device pixel_6 -p "$ANDROID_AVD_HOME/bubble.avd"
test -s "$ANDROID_AVD_HOME/bubble.avd/config.ini"
echo 'hw.keyboard=no' >> "$ANDROID_AVD_HOME/bubble.avd/config.ini"
printf 'avd.ini.encoding=UTF-8\npath=%s\ntarget=android-35\n' "$ANDROID_AVD_HOME/bubble.avd" > "$ANDROID_AVD_HOME/bubble.ini"
emulator -list-avds | grep -Fx bubble
sudo chown "$USER" /dev/kvm
adb start-server
emulator -avd bubble -no-window -no-snapshot -no-audio -gpu swiftshader -no-boot-anim > "$RUNNER_TEMP/emulator.log" 2>&1 &
pid=$!
trap 'adb emu kill || true; tail -20 "$RUNNER_TEMP/emulator.log"' EXIT
bash gradlew --no-daemon -PoverlayEmulator assembleDebug assembleDebugAndroidTest
kill -0 "$pid"
timeout 60 adb wait-for-device
timeout 180 bash -c 'until adb shell getprop sys.boot_completed | grep -q 1; do sleep 2; done'
adb shell input keyevent 82
adb shell settings put secure show_ime_with_hard_keyboard 1
adb install app/build/outputs/apk/debug/app-debug.apk
adb install app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
# Instrumentation restarts the target process. Bind the test service after that restart.
(
  sleep 4
  adb shell settings put secure enabled_accessibility_services inc.fun.joyride.debug/inc.fun.joyride.skydive.SkydiveWindows
  adb shell settings put secure accessibility_enabled 1
) &
adb shell am instrument -w -e overlayEmulator true -e class inc.fun.joyride.skydive.BubbleWindowTest inc.fun.joyride.debug.test/androidx.test.runner.AndroidJUnitRunner | tee "$RUNNER_TEMP/bubble-test.log"
grep -q 'OK (1 test)' "$RUNNER_TEMP/bubble-test.log" || {
  adb logcat -d -s AndroidRuntime:E TestRunner:E | tail -60
  exit 1
}
adb shell am instrument -w -e class 'inc.fun.joyride.skydive.LoopbackTest#repeatTurnThroughEmbeddedEngine' inc.fun.joyride.debug.test/androidx.test.runner.AndroidJUnitRunner | tee "$RUNNER_TEMP/repeat-test.log"
grep -q 'OK (1 test)' "$RUNNER_TEMP/repeat-test.log"
adb shell am instrument -w -e class 'inc.fun.joyride.skydive.LoopbackTest#memoryUsesOnlyReceiptedOriginalText,inc.fun.joyride.skydive.NativeControlTest,inc.fun.joyride.SetupTest#compactDraftAllowsReviewAndRestore' inc.fun.joyride.debug.test/androidx.test.runner.AndroidJUnitRunner | tee "$RUNNER_TEMP/context-test.log"
grep -q 'OK (3 tests)' "$RUNNER_TEMP/context-test.log"
adb shell am instrument -w -e class 'inc.fun.joyride.skydive.CheckpointStoreTest,inc.fun.joyride.skydive.LoopbackTest#resumeProgressThroughEmbeddedEngine,inc.fun.joyride.SetupTest#reviewSavedProgressBeforeSharing' inc.fun.joyride.debug.test/androidx.test.runner.AndroidJUnitRunner | tee "$RUNNER_TEMP/checkpoint-test.log"
grep -q 'OK (3 tests)' "$RUNNER_TEMP/checkpoint-test.log"
