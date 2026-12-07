# sherpa-onnx: its native code (JNI) looks up Kotlin classes, fields and methods by name.
-keep class com.k2fsa.sherpa.onnx.** { *; }
-keepclassmembers class com.k2fsa.sherpa.onnx.** { native <methods>; }
