# PulseTube ProGuard Rules
-keep class com.yausername.** { *; }
-dontwarn com.yausername.**
-keep class org.mozilla.javascript.** { *; }
-keep class org.mozilla.classfile.ClassFileWriter
-dontwarn org.mozilla.javascript.tools.**
-keepclassmembers class * {
    @kotlinx.serialization.Serializable <fields>;
}

# Rhino's optional JVM scripting and optimizer integrations are unavailable on Android.
-dontwarn java.beans.**
-dontwarn javax.script.**
-dontwarn jdk.dynalink.**
