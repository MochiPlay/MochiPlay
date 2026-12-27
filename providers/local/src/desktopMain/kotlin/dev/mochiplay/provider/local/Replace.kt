package dev.mochiplay.provider.local

import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption

internal fun File.replace(target: File) {
    Files.move(toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
}
