# ProGuard / R8 rules for ProxyPulse (sing-box v1.11.4 Android VPN)

# Preserve gomobile / libbox JNI classes and callback interfaces
-keep class go.** { *; }
-dontwarn go.**
-keep class io.nekohasekai.libbox.** { *; }
-keep interface io.nekohasekai.libbox.** { *; }
-dontwarn io.nekohasekai.libbox.**

# Preserve Room Database entities, DAOs, migrations, and generated implementations
-keep class androidx.room.** { *; }
-keep class * extends androidx.room.RoomDatabase { *; }
-keep class * extends androidx.room.migration.Migration { *; }
-keepclassmembers class * {
    @androidx.room.* <methods>;
}
-keep class com.example.data.local.** { *; }

# Preserve kotlinx.serialization serializable classes and generated serializers
-keepattributes *Annotation*,Signature,EnclosingMethod,InnerClasses
-keepclassmembers @kotlinx.serialization.Serializable class * {
    *** Companion;
    <init>(***);
}
-keepclassmembers class * extends kotlinx.serialization.KSerializer { *; }
-keep class com.example.domain.model.** { *; }
-keep class com.example.ui.navigation.** { *; }

# Preserve Hilt DI entry points, ViewModels, Workers, and Modules
-keep @dagger.hilt.android.AndroidEntryPoint class * { *; }
-keep @dagger.hilt.InstallIn class * { *; }
-keep @dagger.hilt.EntryPoint class * { *; }
-keep class * extends androidx.lifecycle.ViewModel { *; }
-keep class * extends androidx.work.CoroutineWorker { *; }
-keep class * extends androidx.work.ListenableWorker { *; }
-keep class com.example.worker.** { *; }
-keep class com.example.domain.testing.BestServerScorer { *; }
-keep class com.example.domain.testing.BestServerScorer$* { *; }

# OkHttp / Okio / Conscrypt / Jsoup / ZXing rules
-dontwarn okhttp3.**
-dontwarn okio.**
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**
-keep class org.jsoup.** { *; }
-dontwarn org.jsoup.**
-keep class com.google.zxing.** { *; }
-dontwarn com.google.zxing.**

# Preserve CameraX and AndroidManifest components (Services, Receivers, Widgets)
-keep class androidx.camera.** { *; }
-keep class com.example.ProxyPulseApp { *; }
-keep class com.example.MainActivity { *; }
-keep class com.example.vpn.ProxyVpnService { *; }
-keep class com.example.vpn.ProxyQuickSettingsTileService { *; }
-keep class com.example.vpn.ProxyPulseWidgetProvider { *; }
