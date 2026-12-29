# Instantiated by the Listening JNI bridge; not a Java-to-native descriptor alone.
-keep class io.github.ngoroth.offlinetranslator.sherpa.WhisperWindowNativeResult {
    <init>(byte[], byte[], float[], float[], byte[][], boolean);
}

# JNI exports are resolved by their fully qualified names.
-keepclasseswithmembernames,includedescriptorclasses class io.github.ngoroth.offlinetranslator.sherpa.TinyAsrNative {
    native <methods>;
}
