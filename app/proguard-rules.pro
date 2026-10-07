# Add project specific ProGuard rules here.
# You can control the set of applied configuration files using the
# proguardFiles setting in build.gradle.
#
# For more details, see
#   http://developer.android.com/guide/developing/tools/proguard.html

# If your project uses WebView with JS, uncomment the following
# and specify the fully qualified class name to the JavaScript interface
# class:
#-keepclassmembers class fqcn.of.javascript.interface.for.webview {
#   public *;
#}

# Uncomment this to preserve the line number information for
# debugging stack traces.
#-keepattributes SourceFile,LineNumberTable

# If you keep the line number information, uncomment this to
# hide the original source file name.
#-renamesourcefileattribute SourceFile
# --- Laberampel: what R8 must leave alone (DEVELOPMENT_PLAN.md §30.12) ---
# The vendored sherpa-onnx bindings are reached from native code by name: libsherpa-onnx-jni.so
# looks up these classes, their fields and their constructors through JNI (GetFieldID etc.), which
# R8 cannot see. Renaming or dropping any of them fails at model-load time, not at build time.
-keep class com.k2fsa.sherpa.onnx.** { *; }
# Same for ONNX Runtime's own Java layer (used by android-vad's Silero wrapper): its JNI side
# resolves ai.onnxruntime classes reflectively.
-keep class ai.onnxruntime.** { *; }
-keep class com.konovalov.vad.** { *; }
# Keep native method names on anything else, in case a library declares them outside the packages
# above (the default optimize config already does this; stated here so it survives a config swap).
-keepclasseswithmembernames class * { native <methods>; }
# No -dontwarn for Tink or its annotations any more: Jetpack Security left with §50, and with it
# the only library that referenced javax.annotation and Error Prone at compile time. If R8
# reports a missing class again, that is a new dependency talking, not this one.
