# OkHttp / Okio
-dontwarn okhttp3.**
-dontwarn okio.**
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**

# Room generated implementations
-keep class * extends androidx.room.RoomDatabase { <init>(); }
-keep @androidx.room.Entity class * { *; }

# WorkManager workers are instantiated reflectively
-keep class * extends androidx.work.ListenableWorker { <init>(...); }

# Keep enum values used in persisted state
-keepclassmembers enum * {
    public static **[] values();
    public static ** valueOf(java.lang.String);
}

# Room type converters are resolved by name from generated code
-keep class com.wbackup.webdav.data.local.Converters { *; }

# DataStore preferences relies on protobuf-lite generated classes
-dontwarn com.google.protobuf.**
-keep class androidx.datastore.*.** { *; }

# Coroutines internals referenced reflectively by the debug agent
-dontwarn kotlinx.coroutines.**
-keepclassmembers class kotlinx.coroutines.** { volatile <fields>; }

# Keep readable stack traces for crash reports
-keepattributes SourceFile,LineNumberTable,Signature,*Annotation*
-renamesourcefileattribute SourceFile

# Bugly：其 AAR 未自带 proguard.txt（实测为空），必须自己保留 SDK 全部类，
# 否则 R8 精简后会拿不到类名/回调，上报静默失效（表现为「后台一直没有崩溃数据」）。
-dontwarn com.tencent.bugly.**
-keep public class com.tencent.bugly.** { *; }
-keep class com.tencent.bugly.crashreport.CrashReport$UserStrategy { *; }
