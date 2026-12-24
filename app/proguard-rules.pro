# sherpa-onnx JNI glue classes are accessed by name from native code.
-keep class com.k2fsa.sherpa.onnx.** { *; }
-keepclasseswithmembernames class * {
    native <methods>;
}
