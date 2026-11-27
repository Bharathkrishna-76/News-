# CityVoice Release Hardening & R8 Obfuscation Rules

# Hide original source file names in stack traces
-renamesourcefileattribute SourceFile
-keepattributes Signature,InnerClasses,EnclosingMethod,*Annotation*

# Preserve Firestore / Serializable data models annotated with @Keep
-keep @androidx.annotation.Keep class * { *; }
-keepclassmembers class com.example.model.** { *; }

# Keep Firebase, Play Integrity App Check, Credential Manager & Play Services Auth entrypoints
-keep class com.google.firebase.** { *; }
-keep class com.google.android.gms.auth.api.identity.** { *; }
-keep class androidx.credentials.** { *; }
-keep class com.google.android.libraries.identity.googleid.** { *; }

# OkHttp / Okio safety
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
