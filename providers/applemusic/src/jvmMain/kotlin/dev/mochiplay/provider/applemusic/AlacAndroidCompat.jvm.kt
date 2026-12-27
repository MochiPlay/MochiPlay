package dev.mochiplay.provider.applemusic

internal actual fun amPlatformSupportsAlacDecoder(): Boolean {
    val buildClass = try {
        Class.forName("android.os.Build\$VERSION")
    } catch (_: Throwable) {
        // Desktop JVM (mpv decodes ALAC natively in software).
        return true
    }
    return try {
        val listClass = Class.forName("android.media.MediaCodecList")
        val allCodecs = listClass.getField("ALL_CODECS").getInt(null)
        val codecList = listClass.getConstructor(Int::class.javaPrimitiveType).newInstance(allCodecs)
        val codecInfos = listClass.getMethod("getCodecInfos").invoke(codecList) as? Array<*> ?: return false
        val infoClass = Class.forName("android.media.MediaCodecInfo")
        val isEncoder = infoClass.getMethod("isEncoder")
        val getSupportedTypes = infoClass.getMethod("getSupportedTypes")
        codecInfos.any { info ->
            if (info == null) return@any false
            if (isEncoder.invoke(info) == true) return@any false
            val types = getSupportedTypes.invoke(info) as? Array<*> ?: return@any false
            types.any { it is String && it.equals("audio/alac", ignoreCase = true) }
        }
    } catch (_: Throwable) {
        @Suppress("UNUSED_VARIABLE") val unused = buildClass
        false
    }
}
