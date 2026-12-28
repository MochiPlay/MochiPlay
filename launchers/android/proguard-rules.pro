# Keep stack trace line numbers recoverable via mapping.txt while hiding local paths
-renamesourcefileattribute SourceFile
-keepattributes SourceFile,LineNumberTable

# Strip verbose debug/verbose Android log calls in release builds
-assumenosideeffects class android.util.Log {
    public static boolean isLoggable(java.lang.String, int);
    public static int v(...);
    public static int d(...);
}

# Android entry points declared in AndroidManifest.xml (also auto-kept by aapt2)
-keep class dev.mochiplay.android.MochiApplication { *; }
-keep class dev.mochiplay.android.MainActivity { *; }
-keep class dev.mochiplay.app.MochiPlaybackService { *; }
-keep class dev.mochiplay.app.MochiDownloadService { *; }

# Keep META-INF/services providers loaded via ServiceLoader
-keep class dev.whyoleg.cryptography.providers.jdk.JdkCryptographyProviderContainer {
    public <init>();
}
-keep class io.ktor.client.engine.okhttp.OkHttpEngineContainer {
    public <init>();
}
-keep class kotlinx.coroutines.android.AndroidExceptionPreHandler {
    public <init>();
}
-keep class kotlinx.coroutines.android.AndroidDispatcherFactory {
    public <init>();
}

# Keep kotlinx.serialization runtime & generated serializers
-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.AnnotationsKt
-keepclassmembers class kotlinx.serialization.json.** {
    *** Companion;
}
-keepclasseswithmembers class kotlinx.serialization.json.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keep,includedescriptorclasses class dev.mochiplay.**$$serializer { *; }
-keepclassmembers class dev.mochiplay.** {
    *** Companion;
}
-keepclasseswithmembers class dev.mochiplay.** {
    kotlinx.serialization.KSerializer serializer(...);
}

# WireCodec 通过 getDeclaredConstructor() 创建帧和嵌套结构。
-keepclasseswithmembers,allowobfuscation class com.hchen.superlyricapi.** {
    @com.hchen.superlyricapi.wire.Wire <fields>;
    <init>();
}
-dontwarn android.os.ServiceManager

# Optional JVM/desktop references that are not present on Android
-dontwarn org.slf4j.**
-dontwarn java.lang.management.**
-dontwarn javax.naming.**
