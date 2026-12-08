# MathSlice release rules.
#
# ONNX Runtime reaches into Java classes from native code by *name* (JNI GetMethodID /
# FindClass). Any renaming makes `OrtSession.run(...)` abort the process with
# "java_class == null", which only shows up in release builds. Keep the whole package and the
# enum/array signatures the JNI bridge looks up.
-keep class ai.onnxruntime.** { *; }
-keepclassmembers class ai.onnxruntime.** { *; }
-dontwarn ai.onnxruntime.**

# Source/locals are useful for readable crash reports; the APK cost is negligible.
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile
