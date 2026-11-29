# TDLib's native code looks up these classes, constructors and fields by name over JNI.
-keep class org.drinkless.tdlib.** { *; }

# LiteRT-LM (smart search) builds Kotlin objects from native code by name and ships no consumer rules.
-keep class com.google.ai.edge.litertlm.** { *; }
-dontwarn com.google.ai.edge.litertlm.**
