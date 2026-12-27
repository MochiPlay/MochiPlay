package dev.mochiplay.provider.registry

import dev.mochiplay.provider.MusicProvider
import dev.mochiplay.provider.applemusic.AppleMusicProvider
import dev.mochiplay.provider.local.LocalProvider

internal actual fun localSource(filesDir: String): MusicProvider = LocalProvider(filesDir)
internal actual fun appleMusicSource(filesDir: String): MusicProvider = AppleMusicProvider(filesDir)
