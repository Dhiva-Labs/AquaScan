# The code is public, so hiding names gains nothing. With them a tester's crash
# report can be read, and scripts/check-apk.py sees which libraries are inside.
-dontobfuscate
# JNI: native code calls these by name.
-keep class com.dhivalabs.aquascan.core.NativeBridge { *; }
-keep class com.dhivalabs.aquascan.core.NativeScan { *; }
-keep class com.dhivalabs.aquascan.data.NativeBitmaps { *; }
-keep class com.dhivalabs.aquascan.core.ScanImage { <init>(int, int, int, byte[]); }
-keep class com.dhivalabs.aquascan.core.AquaScanException { <init>(java.lang.String); }
# ONNX Runtime looks up its Java classes from native code.
-keep class ai.onnxruntime.** { *; }
