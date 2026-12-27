package dev.mochiplay.provider.local

import android.system.Os
import java.io.File

internal fun File.replace(target: File) {
    Os.rename(absolutePath, target.absolutePath)
}
