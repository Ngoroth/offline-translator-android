# JNI looks up this method on the request-local callback by its JVM name and descriptor.
-keepclassmembers class io.github.ngoroth.offlinetranslator.tencent.TencentNativeRuntime$PrefixCallback {
    void onPrefix(byte[]);
}

# Constructed by JNI when a native operation fails, including cancellation during a prefix.
-keep class io.github.ngoroth.offlinetranslator.tencent.TencentNativeException {
    <init>(java.lang.String);
}
