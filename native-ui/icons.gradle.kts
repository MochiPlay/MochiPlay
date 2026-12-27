import java.nio.charset.StandardCharsets
import java.util.zip.ZipFile

// Mochi Icons does not publish a MinGW klib. Keep the public API and the original
// Lucide vector data, but adapt the pinned desktop sources during the build.
val mochiIconSources = configurations.create("mochiIconSources") { isTransitive = false }
val mochiIconRuntime = configurations.create("mochiIconRuntime") { isTransitive = false }

dependencies {
    add(mochiIconSources.name, "io.github.feice11:mochi-icons-desktop:0.7.0:sources@jar")
    add(mochiIconRuntime.name, "io.github.feice11:mochi-icons-desktop:0.7.0")
}

val generatedIcons = layout.buildDirectory.dir("generated/icons")

fun String.requireReplacement(old: String, replacement: String, source: String): String {
    check(old in this) { "Mochi Icons 0.7.0 source changed: cannot adapt $source" }
    return replace(old, replacement)
}

fun adaptCommonIconPlatform(source: String): String = source
    .replace("import java.io.InputStream\n", "")
    .requireReplacement(
        "internal fun interface IconAssets {\n    fun open(path: String): InputStream\n}",
        "internal fun interface IconAssets {\n    fun read(path: String): String\n}",
        "IconPlatform.kt",
    )

fun adaptIconStore(source: String): String {
    val oldCache = """private fun <K, V> iconCache(): MutableMap<K, V> = Collections.synchronizedMap(
    object : LinkedHashMap<K, V>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<K, V>?): Boolean = size > 1024
    },
)"""
    val nativeCache = """private class IconCache<K, V : Any> {
    private val lock = SynchronizedObject()
    private val values = LinkedHashMap<K, V>()

    operator fun get(key: K): V? = synchronized(lock) {
        values.remove(key)?.also { values[key] = it }
    }

    operator fun set(key: K, value: V) = synchronized(lock) {
        values.remove(key)
        values[key] = value
        if (values.size > 1024) values.remove(values.keys.first())
    }
}

private fun <K, V : Any> iconCache(): IconCache<K, V> = IconCache()"""
    val oldRead = """private fun read(assets: IconAssets, path: String, ascii: Boolean): String = assets.open(path).use { stream ->
        val bytes = readExactBytes(stream)
        String(bytes, if (ascii) Charsets.ISO_8859_1 else Charsets.UTF_8)
    }

    private fun readExactBytes(stream: InputStream): ByteArray {
        val hint = stream.available()
        if (hint <= 0) return stream.readBytes()
        val buf = ByteArray(hint)
        var offset = 0
        while (offset < hint) {
            val n = stream.read(buf, offset, hint - offset)
            if (n <= 0) break
            offset += n
        }
        val extra = stream.read()
        if (extra == -1) {
            return if (offset == hint) buf else buf.copyOf(offset)
        }
        val tail = stream.readBytes()
        val merged = ByteArray(offset + 1 + tail.size)
        System.arraycopy(buf, 0, merged, 0, offset)
        merged[offset] = extra.toByte()
        System.arraycopy(tail, 0, merged, offset + 1, tail.size)
        return merged
    }"""
    return source
        .replace("import java.io.InputStream\n", "")
        .replace("import java.util.Collections\n", "")
        .replace(
            "package ui.feice.mochi.icons\n",
            """package ui.feice.mochi.icons

import dev.mochiplay.nativeui.ThreadLocal
import dev.mochiplay.nativeui.withCacheLock
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
""",
        )
        .requireReplacement(oldCache, nativeCache, "IconStore.kt cache")
        .requireReplacement(
            oldRead,
            "private fun read(assets: IconAssets, path: String, @Suppress(\"UNUSED_PARAMETER\") ascii: Boolean): String = assets.read(path)",
            "IconStore.kt resources",
        )
        .replace("@Volatile", "@kotlin.concurrent.Volatile")
        .replace("synchronized(this)", "withCacheLock(this)")
}

fun adaptCommonSource(path: String, source: String): String = when (path.substringAfterLast('/')) {
    "IconPlatform.kt" -> adaptCommonIconPlatform(source)
    "IconStore.kt" -> adaptIconStore(source)
    "MochiIonicons.kt" -> source
        .replace("java.util.Arrays.sort(hits, 0, hitCount)", "hits.sort(0, hitCount)")
        .replace("withContext(Dispatchers.IO)", "withContext(Dispatchers.Default)")
    else -> source
}

fun desktopIconPlatform(): String = """// Generated from Mochi Icons 0.7.0 by icons.gradle.kts.
package ui.feice.mochi.icons

import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.ImageBitmapConfig
import androidx.compose.ui.graphics.Paint

internal object DesktopIconAssets : IconAssets {
    override fun read(path: String): String = embeddedIconAsset(path)
}

@Composable
internal actual fun currentIconAssets(): IconAssets = DesktopIconAssets

@Composable
internal actual fun isIconDebuggable(): Boolean = false

internal actual class CentroidMask actual constructor(private val size: Int) {
    private val image = ImageBitmap(size, size, ImageBitmapConfig.Argb8888)
    private val pixels = IntArray(size * size)
    private val clearPaint = Paint().apply { blendMode = BlendMode.Clear }
    actual val canvas: Canvas = Canvas(image)
    actual val rowBytes: Int = size

    actual fun clear() {
        Canvas(image).drawRect(0f, 0f, size.toFloat(), size.toFloat(), clearPaint)
    }

    actual fun readAlpha(): ByteArray {
        image.readPixels(pixels)
        return ByteArray(pixels.size) { (pixels[it] ushr 24).toByte() }
    }
}
"""

fun kotlinStringExpression(text: String): String {
    val chunks = ArrayList<String>()
    var current = StringBuilder(12_000)
    fun flush() {
        if (current.isNotEmpty()) {
            chunks += current.toString()
            current = StringBuilder(12_000)
        }
    }
    for (ch in text) {
        val escaped = when (ch) {
            '\\' -> "\\\\"
            '"' -> "\\\""
            '$' -> "\\$"
            '\n' -> "\\n"
            '\r' -> "\\r"
            '\t' -> "\\t"
            else -> if (ch.code < 0x20) "\\u%04x".format(ch.code) else ch.toString()
        }
        if (current.length + escaped.length > 12_000) flush()
        current.append(escaped)
    }
    flush()
    return chunks.joinToString(" +\n            ") { "\"$it\"" }
}

fun embeddedAssets(entries: Map<String, String>): String = buildString {
    appendLine("// Generated from the mochi-icons-desktop 0.7.0 runtime JAR; do not edit.")
    appendLine("package ui.feice.mochi.icons")
    appendLine()
    appendLine("internal fun embeddedIconAsset(path: String): String = when (path) {")
    for ((path, text) in entries) {
        append("    \"").append(path).append("\" -> ")
        append(kotlinStringExpression(text)).appendLine()
    }
    appendLine("    else -> error(\"找不到 mochi-icons 资源 ${'$'}path\")")
    appendLine("}")
}

val prepareIcons = tasks.register("prepareIcons") {
    inputs.files(mochiIconSources, mochiIconRuntime)
    outputs.dir(generatedIcons)

    doLast {
        val output = generatedIcons.get().asFile
        delete(output)
        val commonOutput = output.resolve("commonMain/ui/feice/mochi/icons").apply { mkdirs() }
        val desktopOutput = output.resolve("desktopMain/ui/feice/mochi/icons").apply { mkdirs() }

        val requiredCommon = setOf("IconPlatform.kt", "IconStore.kt", "MochiIonicons.kt", "MochiLucide.kt")
        val requiredDesktop = setOf("MochiIonicons.desktop.kt", "MochiLucide.desktop.kt")
        val copiedCommon = mutableSetOf<String>()
        val copiedDesktop = mutableSetOf<String>()

        ZipFile(mochiIconSources.singleFile).use { zip ->
            zip.entries().asSequence().filter { !it.isDirectory && it.name.endsWith(".kt") }.forEach { entry ->
                val name = entry.name.substringAfterLast('/')
                val source = zip.getInputStream(entry).reader(StandardCharsets.UTF_8).use { it.readText() }
                when {
                    entry.name.startsWith("commonMain/") && name in requiredCommon -> {
                        commonOutput.resolve(name).writeText(adaptCommonSource(entry.name, source))
                        copiedCommon += name
                    }
                    entry.name.startsWith("desktopMain/") && name in requiredDesktop -> {
                        desktopOutput.resolve(name).writeText(source)
                        copiedDesktop += name
                    }
                }
            }
        }
        check(copiedCommon == requiredCommon) { "Mochi Icons common sources missing: ${requiredCommon - copiedCommon}" }
        check(copiedDesktop == requiredDesktop) { "Mochi Icons desktop sources missing: ${requiredDesktop - copiedDesktop}" }
        desktopOutput.resolve("IconPlatform.desktop.kt").writeText(desktopIconPlatform())

        val resourceNames = listOf(
            "mochi-icons/lucide.txt",
            "mochi-icons/lucide-aliases.txt",
            "mochi-icons/lucide-index.txt",
            "mochi-icons/lucide-zh.txt",
        )
        val resources = linkedMapOf<String, String>()
        ZipFile(mochiIconRuntime.singleFile).use { zip ->
            for (name in resourceNames) {
                val entry = checkNotNull(zip.getEntry(name)) { "Mochi Icons runtime resource missing: $name" }
                resources[name] = zip.getInputStream(entry).reader(StandardCharsets.UTF_8).use { it.readText() }
            }
        }
        desktopOutput.resolve("EmbeddedIconAssets.kt").writeText(embeddedAssets(resources))
    }
}
