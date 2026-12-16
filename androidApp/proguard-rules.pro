# JNI: native code calls these by name.
-keep class com.dhivalabs.aquascan.core.NativeBridge { *; }
-keep class com.dhivalabs.aquascan.core.ScanImage { <init>(int, int, int, byte[]); }
-keep class com.dhivalabs.aquascan.core.AquaScanException { <init>(java.lang.String); }
