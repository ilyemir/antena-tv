# Media3 / ExoPlayer reflection constructors
-keep class androidx.media3.exoplayer.hls.HlsMediaSource$Factory { *; }
-keep class androidx.media3.exoplayer.source.** { *; }
-keep class androidx.media3.exoplayer.DefaultRenderersFactory { *; }
-keep class androidx.media3.exoplayer.video.** { *; }
-keep class androidx.media3.exoplayer.audio.** { *; }
-keep class androidx.media3.exoplayer.trackselection.** { *; }
-keep class androidx.media3.decoder.** { *; }
-keep class androidx.media3.ui.PlayerView { *; }
-keep class androidx.media3.ui.AspectRatioFrameLayout { *; }
-keep class androidx.media3.datasource.okhttp.** { *; }

# Keep Media3 internal dynamically loaded classes
-dontwarn androidx.media3.**

# OkHttp optional TLS providers & annotations
-dontwarn javax.annotation.**
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**
-dontwarn okhttp3.internal.platform.**
-keepattributes Signature, InnerClasses, EnclosingMethod
-keepattributes RuntimeVisibleAnnotations, RuntimeVisibleParameterAnnotations

# Coroutines
-dontwarn kotlinx.coroutines.**

# Accessibility wake service (bound by Android framework)
-keep class com.ilyemir.antena.WakeService { *; }
