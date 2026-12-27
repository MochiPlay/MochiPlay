import org.gradle.api.GradleException

private val MochiVersion = "0.7.0"
private val DesktopRoot = "desktopMain/"

private fun String.replaceRequired(oldValue: String, newValue: String, sourcePath: String): String {
    if (!contains(oldValue)) {
        throw GradleException("Mochi $MochiVersion source changed; cannot adapt $sourcePath")
    }
    return replace(oldValue, newValue)
}

private fun adaptWheelInput(): String = """
    // Copyright 2026, mochi-compose contributors
    // SPDX-License-Identifier: Apache-2.0

    package ui.feice.mochi.effect.overscroll

    import androidx.compose.ui.ExperimentalComposeUiApi
    import androidx.compose.ui.input.pointer.PointerEvent
    import androidx.compose.ui.input.pointer.PointerEventType
    import kotlin.math.abs
    import kotlin.math.roundToInt

    /**
     * Compose Native does not expose an AWT MouseWheelEvent. SDL precise wheel and touchpad input
     * reaches Compose as fractional scroll deltas, while a traditional wheel normally arrives in
     * integral steps. Pan events remain distinct and are handled by isPanGestureEvent.
     */
    @OptIn(ExperimentalComposeUiApi::class)
    internal actual fun isDiscreteWheelScroll(event: PointerEvent): Boolean {
        if (event.type != PointerEventType.Scroll) return false
        if (event.changes.isEmpty()) return true
        return event.changes.all { change ->
            val delta = change.scrollDelta
            abs(delta.x - delta.x.roundToInt()) <= 0.001f &&
                abs(delta.y - delta.y.roundToInt()) <= 0.001f
        }
    }

    @OptIn(ExperimentalComposeUiApi::class)
    internal actual fun isPanGestureEvent(event: PointerEvent): Boolean =
        event.type == PointerEventType.PanStart ||
            event.type == PointerEventType.PanMove ||
            event.type == PointerEventType.PanEnd
""".trimIndent() + "\n"

private fun adaptSkiaPixels(): String = """
    // Copyright 2026, mochi-compose contributors
    // SPDX-License-Identifier: Apache-2.0

    package ui.feice.mochi.utils

    import androidx.compose.ui.graphics.Canvas
    import androidx.compose.ui.graphics.skiaCanvas
    import org.jetbrains.skia.Bitmap
    import org.jetbrains.skia.ColorAlphaType
    import org.jetbrains.skia.ColorSpace
    import org.jetbrains.skia.ColorType
    import org.jetbrains.skia.ImageInfo

    internal fun Canvas.writeArgb(pixels: IntArray, width: Int, height: Int) {
        val count = width * height
        require(count >= 0 && count <= pixels.size)
        val bytes = ByteArray(count * 4)
        for (i in 0 until count) {
            val argb = pixels[i]
            val offset = i * 4
            bytes[offset] = argb.toByte()
            bytes[offset + 1] = (argb ushr 8).toByte()
            bytes[offset + 2] = (argb ushr 16).toByte()
            bytes[offset + 3] = (argb ushr 24).toByte()
        }
        val info = ImageInfo(width, height, ColorType.BGRA_8888, ColorAlphaType.UNPREMUL, ColorSpace.sRGB)
        Bitmap().use { buffer ->
            check(buffer.installPixels(info, bytes, width * 4))
            check(skiaCanvas.writePixels(buffer, 0, 0))
        }
    }
""".trimIndent() + "\n"

private fun adaptPrivacy(source: String, path: String): String {
    var result = source
        .replace("import java.nio.ByteBuffer\n", "")
        .replace("import java.nio.ByteOrder\n", "")
        .replaceRequired(
            "import androidx.compose.ui.platform.LocalWindowInfo\n",
            "import androidx.compose.ui.platform.LocalWindowInfo\nimport androidx.compose.ui.platform.WindowInfo\n",
            path,
        )
        .replaceRequired(
            "import ui.feice.mochi.utils.MochiRuntimeShader\n\ninternal actual class PlatformPaletteSampler",
            """import ui.feice.mochi.utils.MochiRuntimeShader

private fun bgraBytesToArgb(bytes: ByteArray, outPixels: IntArray, count: Int) {
    for (i in 0 until count) {
        val offset = i * 4
        val blue = bytes[offset].toInt() and 0xff
        val green = bytes[offset + 1].toInt() and 0xff
        val red = bytes[offset + 2].toInt() and 0xff
        val alpha = bytes[offset + 3].toInt() and 0xff
        outPixels[i] = (alpha shl 24) or (red shl 16) or (green shl 8) or blue
    }
}

private fun argbToBgraBytes(pixels: IntArray, count: Int): ByteArray {
    val bytes = ByteArray(count * 4)
    for (i in 0 until count) {
        val argb = pixels[i]
        val offset = i * 4
        bytes[offset] = argb.toByte()
        bytes[offset + 1] = (argb ushr 8).toByte()
        bytes[offset + 2] = (argb ushr 16).toByte()
        bytes[offset + 3] = (argb ushr 24).toByte()
    }
    return bytes
}

internal actual class PlatformPaletteSampler""",
            path,
        )
        .replaceRequired(
            """    private val byteBuffer: ByteBuffer =
        ByteBuffer.allocate(PrivacyPalette.SampleMaxDim * PrivacyPalette.SampleMaxDim * 4).order(ByteOrder.LITTLE_ENDIAN)
""",
            "",
            path,
        )
        .replaceRequired(
            """                val bytes = readBmp.readPixels(info, sampleW * 4, 0, 0) ?: return@use false
                byteBuffer.clear()
                byteBuffer.put(bytes, 0, sampleW * sampleH * 4)
                byteBuffer.flip()
                byteBuffer.asIntBuffer().get(outPixels, 0, sampleW * sampleH)
                true
""",
            """                val bytes = readBmp.readPixels(info, sampleW * 4, 0, 0) ?: return@use false
                bgraBytesToArgb(bytes, outPixels, sampleW * sampleH)
                true
""",
            path,
        )
        .replaceRequired(
            """        val bytes = ByteBuffer.allocate(width * height * 4).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until width * height) {
            bytes.putInt(pixels[i])
        }
""",
            "        val bytes = argbToBgraBytes(pixels, width * height)\n",
            path,
        )
        .replace("bytes.array()", "bytes")
        .replaceRequired(
            """private val batchCirclePaint = object : ThreadLocal<SkiaPaint>() {
    override fun initialValue(): SkiaPaint = SkiaPaint().apply {
        isAntiAlias = true
        mode = PaintMode.FILL
    }
}
""",
            """private val batchCirclePaint = SkiaPaint().apply {
    isAntiAlias = true
    mode = PaintMode.FILL
}
""",
            path,
        )
        .replace("val paint = checkNotNull(batchCirclePaint.get())", "val paint = batchCirclePaint")
        .replaceRequired(
            """private val seenFocusedWindowInfos = java.util.Collections.synchronizedSet(
    java.util.Collections.newSetFromMap(java.util.WeakHashMap<androidx.compose.ui.platform.WindowInfo, Boolean>()),
)
""",
            """private val seenFocusedWindowInfos = mutableListOf<WindowInfo>()

private fun rememberFocusedWindow(info: WindowInfo) {
    if (seenFocusedWindowInfos.none { it === info }) seenFocusedWindowInfos += info
}

private fun hasSeenFocusedWindow(info: WindowInfo): Boolean = seenFocusedWindowInfos.any { it === info }
""",
            path,
        )
        .replace("seenFocusedWindowInfos.add(info)", "rememberFocusedWindow(info)")
        .replace("seenFocusedWindowInfos.contains(info)", "hasSeenFocusedWindow(info)")
    return result
}

private fun adaptLiquidLuma(source: String, path: String): String {
    return source
        .replace("import java.util.IdentityHashMap\n", "")
        .replaceRequired(
            """private class SamplingWindows {
    val windows = IdentityHashMap<WindowInfo, WindowSamples>()
""",
            """private class IdentityWindowMap<V> {
    private val entries = mutableListOf<Pair<WindowInfo, V>>()

    operator fun get(key: WindowInfo): V? = entries.firstOrNull { it.first === key }?.second

    fun getOrPut(key: WindowInfo, create: () -> V): V {
        get(key)?.let { return it }
        return create().also { entries += key to it }
    }

    fun remove(key: WindowInfo) {
        val index = entries.indexOfFirst { it.first === key }
        if (index >= 0) entries.removeAt(index)
    }

    val values: List<V>
        get() = entries.map { it.second }
}

private class SamplingWindows {
    val windows = IdentityWindowMap<WindowSamples>()
""",
            path,
        )
        .replaceRequired(
            """private val localWindows = object : ThreadLocal<SamplingWindows>() {
    override fun initialValue(): SamplingWindows = SamplingWindows()
}
""",
            "private val localWindows = SamplingWindows()\n",
            path,
        )
        .replace("localWindows.get()!!", "localWindows")
}

private fun adaptNativeShadow(source: String, path: String): String = source
    .replaceRequired(
        "private val shadowPaints = ThreadLocal.withInitial { arrayOf(ShadowPaint(), ShadowPaint()) }",
        "private val shadowPaints = arrayOf(ShadowPaint(), ShadowPaint())",
        path,
    )
    .replace("shadowPaints.get()", "shadowPaints")

private fun adaptThemeReveal(source: String, path: String): String = source.replaceRequired(
    """internal actual fun applyRevealFeather(hole: Paint, glow: Paint, radius: Float): Boolean {
    val filter = if (radius > 0f) MaskFilter.makeBlur(FilterBlurMode.NORMAL, blurSigma(radius)) else null
    filter.use {
        hole.skiaPaint.maskFilter = it
        glow.skiaPaint.maskFilter = it
    }
    return filter != null
}
""",
    """internal actual fun applyRevealFeather(hole: Paint, glow: Paint, radius: Float): Boolean {
    if (radius <= 0f) return false
    MaskFilter.makeBlur(FilterBlurMode.NORMAL, blurSigma(radius)).use {
        hole.skiaPaint.maskFilter = it
        glow.skiaPaint.maskFilter = it
    }
    return true
}
""",
    path,
)

private fun adaptRuntimeShader(source: String, path: String): String = source
    .replaceRequired(
        """private val saturatedBlurCache = object : LinkedHashMap<Long, RenderEffect>(SaturatedBlurCacheLimit, 0.75f, true) {
    override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Long, RenderEffect>?): Boolean = size > SaturatedBlurCacheLimit
}
""",
        """private class SaturatedBlurCache {
    private val values = LinkedHashMap<Long, RenderEffect>()

    operator fun get(key: Long): RenderEffect? = values.remove(key)?.also { values[key] = it }

    operator fun set(key: Long, value: RenderEffect) {
        values.remove(key)
        values[key] = value
        if (values.size > SaturatedBlurCacheLimit) values.remove(values.keys.first())
    }
}

private val saturatedBlurCache = SaturatedBlurCache()
""",
        path,
    )
    .replaceRequired(
        """    synchronized(saturatedBlurCache) {
        saturatedBlurCache[key]?.let { return it }
    }
""",
        "    saturatedBlurCache[key]?.let { return it }\n",
        path,
    )
    .replaceRequired(
        """    synchronized(saturatedBlurCache) {
        saturatedBlurCache[key] = effect
    }
""",
        "    saturatedBlurCache[key] = effect\n",
        path,
    )

private fun addNativeSkiaUse(source: String): String {
    if (".use {" !in source || "import org.jetbrains.skia.impl.use" in source) return source
    val packageEnd = source.indexOf('\n', source.indexOf("package "))
    check(packageEnd >= 0) { "Kotlin source has no package line" }
    return source.substring(0, packageEnd + 1) + "\nimport org.jetbrains.skia.impl.use\n" + source.substring(packageEnd + 1)
}

private fun adaptSource(path: String, source: String): String {
    val adapted = when {
        path.endsWith("effect/overscroll/WheelScrollInput.desktop.kt") -> adaptWheelInput()
        path.endsWith("effect/privacy/PrivacyPlatform.desktop.kt") -> adaptPrivacy(source, path)
        path.endsWith("effect/glass/engine/LiquidLumaSampler.desktop.kt") -> adaptLiquidLuma(source, path)
        path.endsWith("effect/shadow/NativeShadow.desktop.kt") -> adaptNativeShadow(source, path)
        path.endsWith("effect/content/ThemeRevealPlatform.desktop.kt") -> adaptThemeReveal(source, path)
        path.endsWith("utils/SkiaPixels.kt") -> adaptSkiaPixels()
        path.endsWith("utils/MochiRuntimeShader.desktop.kt") -> adaptRuntimeShader(source, path)
        else -> source
    }
    return addNativeSkiaUse(adapted)
}

val mochiSkiaSources = configurations.create("mochiSkiaSources") {
    isCanBeConsumed = false
    isCanBeResolved = true
    isTransitive = false
}

dependencies.add(mochiSkiaSources.name, "io.github.feice11:mochi-compose-desktop:$MochiVersion:sources@jar")

val mochiSkiaOutput = layout.buildDirectory.dir("generated/mochiSkia/mingwX64Main/kotlin")

val prepareSkia = tasks.register("prepareSkia") {
    group = "build setup"
    description = "Extracts and adapts Mochi's desktop Skia effects for mingwX64"
    inputs.files(mochiSkiaSources)
    outputs.dir(mochiSkiaOutput)

    doLast {
        val output = mochiSkiaOutput.get().asFile
        project.delete(output)
        output.mkdirs()

        val selected = zipTree(mochiSkiaSources.singleFile).matching {
            include("desktopMain/ui/feice/mochi/effect/**/*.kt")
            include("desktopMain/ui/feice/mochi/utils/SkiaPixels.kt")
            include("desktopMain/ui/feice/mochi/utils/MochiRuntimeShader.desktop.kt")
            include("desktopMain/ui/feice/mochi/utils/OffscreenSurface.desktop.kt")
        }
        var count = 0
        selected.visit {
            if (isDirectory) return@visit
            val sourcePath = relativePath.pathString
            if (!sourcePath.startsWith(DesktopRoot)) {
                throw GradleException("Unexpected Mochi source path: $sourcePath")
            }
            val targetPath = sourcePath.removePrefix(DesktopRoot)
            val target = output.resolve(targetPath)
            target.parentFile.mkdirs()
            target.writeText(adaptSource(sourcePath, file.readText()))
            count++
        }
        if (count != 15) {
            throw GradleException("Expected 15 Mochi Skia sources, extracted $count from ${mochiSkiaSources.singleFile}")
        }
    }
}

// The module build file adds this directory to mingwX64Main and makes Kotlin compilation depend on prepareSkia.
extra["mochiSkiaGeneratedSourceDir"] = mochiSkiaOutput
