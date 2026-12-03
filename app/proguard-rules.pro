# PulseTube ProGuard Rules
-keep class com.yausername.** { *; }
-dontwarn com.yausername.**
-keepclassmembers class * {
    @kotlinx.serialization.Serializable <fields>;
}
