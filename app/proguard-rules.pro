# Keep all sherpa-onnx JNI classes and native methods intact
-keep class com.k2fsa.sherpa.onnx.** { *; }
-dontwarn com.k2fsa.sherpa.onnx.**

# Keep Room entities and DAOs
-keep class com.scribelocal.app.data.db.** { *; }
