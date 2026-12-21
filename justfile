# Android ABI can be overridden with MATHSLICE_ABI=x86_64.
abi := env_var_or_default('MATHSLICE_ABI', 'arm64-v8a')
adb := env_var_or_default('ADB', 'adb')
export PROJECT_AVD := "MathSlice_API37"
export PROJECT_PACKAGE := "app.mathslice.mobile"
export PROJECT_APK := "android/app/build/outputs/apk/download/debug/app-download-debug.apk"

import 'scripts/emulator.just'
# Single source of truth for the app version; also embedded in every published APK name.
version := shell("grep '^versionName=' android/app/version.properties | cut -d= -f2")

# List available commands.
default:
    @just --list

# Build an installable debug APK with models downloaded on demand.
build:
    cd android && ./gradlew assembleDownloadDebug -PmathsliceAbi={{abi}} --no-daemon --console=plain
    mkdir -p releases
    rm -f releases/MathSlice-{{version}}-download-debug-*.apk
    cp android/app/build/outputs/apk/download/debug/app-download-debug.apk releases/MathSlice-{{version}}-download-debug-{{abi}}.apk

# Build an optimized release APK signed with the local debug key.
release:
    cd android && ./gradlew assembleDownloadRelease -PmathsliceAbi={{abi}} --no-daemon --console=plain
    mkdir -p releases
    rm -f releases/MathSlice-{{version}}-download-release-*.apk
    cp android/app/build/outputs/apk/download/release/app-download-release.apk releases/MathSlice-{{version}}-download-release-{{abi}}.apk

# Download and verify the default models, then stage them for the bundled flavor.
models:
    python3 -B tests/fetch_models.py
    mkdir -p android/app/src/bundled/assets/models
    cp tests/models/ppocrv6-small-det-28fe5895.onnx tests/models/ppocrv6-small-rec-b8f84f0b.onnx android/app/src/bundled/assets/models/

# Build an installable debug APK containing the default models.
bundled: models
    cd android && ./gradlew assembleBundledDebug -PmathsliceAbi={{abi}} --no-daemon --console=plain
    mkdir -p releases
    rm -f releases/MathSlice-{{version}}-bundled-debug-*.apk
    cp android/app/build/outputs/apk/bundled/debug/app-bundled-debug.apk releases/MathSlice-{{version}}-bundled-debug-{{abi}}.apk

# Build an optimized release APK containing the default models.
bundled-release: models
    cd android && ./gradlew assembleBundledRelease -PmathsliceAbi={{abi}} --no-daemon --console=plain
    mkdir -p releases
    rm -f releases/MathSlice-{{version}}-bundled-release-*.apk
    cp android/app/build/outputs/apk/bundled/release/app-bundled-release.apk releases/MathSlice-{{version}}-bundled-release-{{abi}}.apk

# Run local JVM tests.
test:
    cd android && ./gradlew testDownloadDebugUnitTest -PmathsliceAbi={{abi}} --no-daemon --console=plain

# Run Android lint.
lint:
    cd android && ./gradlew lintDownloadDebug -PmathsliceAbi={{abi}} --no-daemon --console=plain

# Run a device test class, or all instrumentation tests if omitted.
android-test class='':
    cd android && ./gradlew connectedDownloadDebugAndroidTest -PmathsliceAbi={{abi}} {{if class == '' { '' } else { '-Pandroid.testInstrumentationRunnerArguments.class=' + class }}} --no-daemon --console=plain

# Build and install the download debug APK on the selected adb device.
install: build
    {{adb}} install -r android/app/build/outputs/apk/download/debug/app-download-debug.apk

# Build and install the bundled debug APK on the selected adb device.
install-bundled: bundled
    {{adb}} install -r android/app/build/outputs/apk/bundled/debug/app-bundled-debug.apk

# Launch the installed application.
run:
    {{adb}} shell am start -n app.mathslice.mobile/.MainActivity

# Install and launch the download debug APK.
dev: install run

emu-build:
    cd android && ./gradlew :app:assembleDownloadDebug -PmathsliceAbi=x86_64 --no-daemon --console=plain

device-logs:
    {{adb}} logcat --pid="$({{adb}} shell pidof app.mathslice.mobile | tr -d '\r')"

# Remove Gradle build products and APKs that are not part of this version.
clean:
    cd android && ./gradlew clean --no-daemon --console=plain
    rm -rf android/.gradle android/build android/app/build android/captures
    just prune


# Remove APKs in releases/ that do not belong to the current version.
prune:
    rm -f $(ls releases/*.apk 2>/dev/null | grep -v -- "-{{version}}-" || true)
