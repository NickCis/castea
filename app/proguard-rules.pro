# Keep Google Cast / Media3 reflection-safe.
-keep class com.google.android.gms.cast.framework.** { *; }
-keep class com.google.android.gms.cast.** { *; }
-keep class androidx.media3.** { *; }
-dontwarn org.conscrypt.**
