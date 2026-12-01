# QR Scanner ProGuard rules.

# Keep JNI entry points so native method lookup still works in release builds.
-keep class com.camera.qrcode.QrCoreNative { *; }
-keepclasseswithmembernames class * {
    native <methods>;
}

# Keep app classes and React Native bridge methods in release builds.
-keep class com.camera.qrcode.** { *; }
-keepclassmembers class * {
    @com.facebook.react.bridge.ReactMethod <methods>;
}

# Keep camera and barcode scanning classes used through reflection/JNI.
-keep class com.mrousavy.camera.** { *; }
-keep class com.google.mlkit.** { *; }
