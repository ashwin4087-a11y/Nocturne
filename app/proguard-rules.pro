# ProGuard / R8 Rules for NOCTURNE

# Strip debugging and test logging calls in release builds to prevent telemetry leaks
-assumenosideeffects class android.util.Log {
    public static boolean isLoggable(java.lang.String, int);
    public static int v(...);
    public static int d(...);
    public static int i(...);
    public static int w(...);
}

# Preserve Room Database Entities, DAOs, and TypeConverters
-keep class androidx.room.** { *; }
-keep class * extends androidx.room.RoomDatabase { void <init>(); }
-keep @androidx.room.Entity class * { *; }
-keep @androidx.room.Dao interface * { *; }

# Preserve NOCTURNE enum names persisted in Room and SharedPreferences
-keepclassmembers enum com.example.** {
    public static **[] values();
    public static ** valueOf(java.lang.String);
}

# Preserve Moshi JSON serialization classes and codegen JsonAdapters
-keepattributes *Annotation*, Signature, InnerClasses, EnclosingMethod
-keep @com.squareup.moshi.JsonClass class * { *; }
-keep class com.example.data.remote.**.*JsonAdapter {
    public <init>(com.squareup.moshi.Moshi);
}
-keepclassmembers class * {
    @com.squareup.moshi.Json <fields>;
}

# Preserve Retrofit API service interfaces used via dynamic Proxy
-keep interface com.example.data.remote.**.*Api { *; }

# Preserve Coroutines and Flow infrastructure
-keepnames class kotlinx.coroutines.internal.MainDispatcherFactory {}
-keepnames class kotlinx.coroutines.CoroutineExceptionHandler {}

# Preserve ML Kit / Firebase ComponentRegistrar & DataTransport BackendFactory reflective constructors under R8 full mode
-keep class * implements com.google.firebase.components.ComponentRegistrar {
    public <init>();
    <methods>;
}
-keep class com.google.mlkit.common.** { *; }
-keep class com.google.mlkit.vision.common.** { *; }
-keep class com.google.mlkit.vision.text.** { *; }
-keep class * implements com.google.android.datatransport.runtime.backends.BackendFactory {
    public <init>();
}

# Line numbers and source files for release diagnostics
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile
