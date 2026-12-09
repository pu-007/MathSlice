# Android ABI can be overridden with MATHSLICE_ABI=x86_64.
abi := env_var_or_default('MATHSLICE_ABI', 'arm64-v8a')
adb := env_var_or_default('ADB', 'adb')

# List available commands.
default:
    @just --list

# Build an installable debug APK with models downloaded on demand.
build:
    cd android && ./gradlew assembleDownloadDebug -PmathsliceAbi={{abi}} --no-daemon --console=plain
    mkdir -p releases
    cp android/app/build/outputs/apk/download/debug/app-download-debug.apk releases/MathSlice-download-debug-{{abi}}.apk

# Build an unsigned, optimized release APK.
release:
    cd android && ./gradlew assembleDownloadRelease -PmathsliceAbi={{abi}} --no-daemon --console=plain
    mkdir -p releases
    cp android/app/build/outputs/apk/download/release/app-download-release-unsigned.apk releases/MathSlice-download-release-unsigned-{{abi}}.apk

# Download and verify the default models, then stage them for the bundled flavor.
models:
    python3 -B tests/fetch_models.py
    mkdir -p android/app/src/bundled/assets/models
    cp tests/models/ppocrv6-small-det-28fe5895.onnx tests/models/ppocrv6-small-rec-b8f84f0b.onnx android/app/src/bundled/assets/models/

# Build an installable debug APK containing the default models.
bundled: models
    cd android && ./gradlew assembleBundledDebug -PmathsliceAbi={{abi}} --no-daemon --console=plain
    mkdir -p releases
    cp android/app/build/outputs/apk/bundled/debug/app-bundled-debug.apk releases/MathSlice-bundled-debug-{{abi}}.apk

# Build an unsigned optimized APK containing the default models.
bundled-release: models
    cd android && ./gradlew assembleBundledRelease -PmathsliceAbi={{abi}} --no-daemon --console=plain
    mkdir -p releases
    cp android/app/build/outputs/apk/bundled/release/app-bundled-release-unsigned.apk releases/MathSlice-bundled-release-unsigned-{{abi}}.apk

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

# Follow application log output.
logs:
    {{adb}} logcat --pid="$({{adb}} shell pidof app.mathslice.mobile | tr -d '\r')"

# Remove Gradle build outputs.
clean:
    cd android && ./gradlew clean --no-daemon --console=plain
