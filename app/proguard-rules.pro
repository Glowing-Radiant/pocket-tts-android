# ONNX Runtime uses JNI to reach these classes.
-keep class ai.onnxruntime.** { *; }
-keep class kotlinx.serialization.json.** { *; }
-dontwarn ai.onnxruntime.**
