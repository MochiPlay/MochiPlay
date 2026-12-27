package dev.mochiplay.provider.registry

import dev.mochiplay.provider.MusicProvider

internal expect fun localSource(filesDir: String): MusicProvider
internal expect fun appleMusicSource(filesDir: String): MusicProvider

fun appleMusicProvider(filesDir: String): MusicProvider = appleMusicSource(filesDir)

fun providers(
    filesDir: String,
    extra: List<MusicProvider> = emptyList(),
    includeAppleMusic: Boolean = false,
): List<MusicProvider> {
    val builtIn = if (includeAppleMusic) listOf(localSource(filesDir), appleMusicSource(filesDir)) else listOf(localSource(filesDir))
    val available = extra + builtIn
    require(available.distinctBy { it.id }.size == available.size) { "Provider IDs must be unique" }
    return available
}
