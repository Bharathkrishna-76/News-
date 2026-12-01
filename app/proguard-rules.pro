# CityVoice Release Hardening & R8 Obfuscation Rules

# Hide original source file names in stack traces (reduces reverse-engineering signal)
-renamesourcefileattribute SourceFile
-keepattributes Signature,InnerClasses,EnclosingMethod,*Annotation*

# Preserve Firestore / Serializable data models annotated with @Keep
-keep @androidx.annotation.Keep class * { *; }
-keepclassmembers class com.example.model.** { *; }
-keep class com.example.util.SignedUpdateManifest { *; }

# Keep Firebase, Credential Manager, GoogleID & Play Services Auth reflection entrypoints
-keep class com.google.firebase.** { *; }
-keep class com.google.android.gms.auth.api.identity.** { *; }
-keep class androidx.credentials.** { *; }
-keep class com.google.android.libraries.identity.googleid.** { *; }

# Keep Kotlin coroutines & Compose runtime invariants
-keepnames class kotlinx.coroutines.internal.MainDispatcherFactory {}
-keepnames class kotlinx.coroutines.CoroutineExceptionHandler {}

# OkHttp / Okio / TLS provider safety
-dontwarn okhttp3.**
-dontwarn okio.**
-dontwarn javax.annotation.**
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**

# Strip verbose, debug, and info logging in production release builds
-assumenosideeffects class android.util.Log {
    public static boolean isLoggable(java.lang.String, int);
    public static int v(...);
    public static int d(...);
    public static int i(...);
}
