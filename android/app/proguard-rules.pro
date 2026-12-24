# The AI and voice libraries are called from native code, by name: leave them whole.
-keep class com.google.ai.edge.litertlm.** { *; }
-keep class com.k2fsa.sherpa.onnx.** { *; }
-keep class com.talkpoint.** { *; }
-keep class com.google.gson.** { *; }
-keepclasseswithmembernames class * { native <methods>; }
-keepattributes *Annotation*,Signature,InnerClasses,EnclosingMethod
-dontwarn **
