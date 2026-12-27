package dev.mochiplay.provider.applemusic

// Native targets decode ALAC natively via mpv/FFmpeg.
internal actual fun amPlatformSupportsAlacDecoder(): Boolean = true
