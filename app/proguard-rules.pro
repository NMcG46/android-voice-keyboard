# The speech engine reads these classes and their fields by name from native code.
-keep class com.k2fsa.sherpa.onnx.** { *; }

# okhttp and commons-compress mention optional libraries that aren't included.
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**
-dontwarn org.tukaani.xz.**
-dontwarn com.github.luben.zstd.**
-dontwarn org.brotli.dec.**
-dontwarn org.objectweb.asm.**
