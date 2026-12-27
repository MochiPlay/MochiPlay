package dev.mochiplay.app

import dev.mochiplay.app.player.LyricsFontFiles
import okio.FileSystem

internal fun initWindowsCache(filesDir: String) {
    CoverCache.setCacheDir("$filesDir/covers")
    FileSystem.SYSTEM.createDirectories(LyricsFontFiles.dir(filesDir))
}
