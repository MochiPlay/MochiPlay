package dev.mochiplay.app

import java.io.File
import java.util.Properties

internal actual class Preferences actual constructor(dir: String) {
    private val file = File(dir, "preferences.properties")
    private val data = Properties().apply { if (file.exists()) file.inputStream().use { load(it) } }
    actual fun get(key: String): String? = data.getProperty(key)
    actual fun set(key: String, value: String?) {
        if (value == get(key)) return
        if (value == null) data.remove(key) else data.setProperty(key, value)
        save()
    }
    actual fun removeScope(prefix: String) {
        data.stringPropertyNames().filter { it.startsWith(prefix) }.forEach { data.remove(it) }
        save()
    }
    private fun save() {
        val temp = File(file.parentFile, "preferences.tmp")
        temp.parentFile?.mkdirs()
        temp.outputStream().buffered().use { data.store(it, null) }
        if (!temp.renameTo(file)) {
            temp.copyTo(file, overwrite = true)
            temp.delete()
        }
    }
}
