package dev.mochiplay.desktop

import dev.mochiplay.provider.registry.appleMusicProvider

fun builtInProvider(filesDir: String) = appleMusicProvider(filesDir)
