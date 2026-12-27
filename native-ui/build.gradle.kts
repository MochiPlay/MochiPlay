plugins {
    kotlin("multiplatform")
    id("org.jetbrains.compose")
    id("org.jetbrains.kotlin.plugin.compose")
    id("com.bitsycore.compose-desktop-native.bridge")
}

// These versions publish their common source but not a mingw klib. Compile the same
// widgets for Windows; the other targets use the unmodified published binaries.
val uiSources = configurations.create("uiSources") { isTransitive = false }
dependencies {
    listOf(
        "io.github.feice11:mochi-compose-desktop:0.7.0",
        "io.github.feice11:mochi-ios:0.7.0",
        "io.github.kyant0:backdrop:2.0.1",
        "io.github.kyant0:shapes:1.2.1",
        "io.github.kyant0:capsule:2.1.3",
        "com.materialkolor:material-color-utilities:4.1.1",
        "io.github.alexzhirkevich:qrose:1.1.2",
        "io.github.alexzhirkevich:qrose-core:1.1.2",
    ).forEach { add(uiSources.name, "$it:sources@jar") }
}

val prepareWidgets = tasks.register<Sync>("prepareWidgets") {
    inputs.file(buildFile)
    from(uiSources.elements.map { files -> files.map { zipTree(it) } })
    into(layout.buildDirectory.dir("generated/widgets"))
    include("**/*.kt")
    exclude("**/mochi/window/**", "**/mochi/chart/**", "**/MochiStreamingText.kt", "**/FocusModality.desktop.kt")
    exclude("desktopMain/**/effect/**", "**/MochiRuntimeShader.desktop.kt", "**/OffscreenSurface.desktop.kt", "**/SkiaPixels.kt")
    exclude { !it.isDirectory && "/mochi/picker/" in it.path && it.name != "ColorSpaces.kt" }
    eachFile {
        if (path.startsWith("com/")) path = "commonMain/$path"
        if (path.startsWith("skikoMain/")) path = path.replaceFirst("skikoMain/", "desktopMain/")
    }
    // Capsule ships Android's Path adapter. Use Compose Path so geometry stays
    // in the same Skia canvas as the rest of the controls.
    filesMatching("**/capsule/path/PathSegment.kt") {
        filter { line: String ->
            when (line.trim()) {
                "import android.graphics.RectF" -> "import androidx.compose.ui.geometry.Rect as RectF"
                "import androidx.compose.ui.graphics.asAndroidPath" -> "import androidx.compose.ui.geometry.Offset"
                "path.asAndroidPath().arcTo(" -> "            path.arcTo("
                "(sweepAngle * (180.0 / PI)).toFloat()" -> "$line, false"
                "path.asAndroidPath().addCircle(" -> "            path.addOval(RectF(Offset("
                "center.y.toFloat()," -> "                center.y.toFloat()),"
                "radius.toFloat()," -> "                radius.toFloat()),"
                "android.graphics.Path.Direction.CW" -> "                Path.Direction.Clockwise"
                else -> line
            }
        }
    }
    filesMatching("**/mochi/**/*.kt") {
        filter { line: String ->
            when {
                "Class.forName(\"androidx.compose.foundation.gestures.ScrollableContainerNode" in line -> "        null as Any?"
                "consumePointerInputOutside =" in line -> "                animateTransition = false,"
                "import androidx.compose.ui.text.platform.FontLoadResult" in line -> "import org.jetbrains.skia.impl.use"
                else -> line.replace("(typeface as? FontLoadResult)?.typeface", "(typeface as? org.jetbrains.skia.Typeface)")
                    .replace("LinkedHashMap<", "AccessCache<").replace(", 0.75f, true) {", ") {")
                    .replace("Math.toRadians(", "radians(").replace("Math.toDegrees(", "degrees(")
                    .replace("Math.ulp(", "floatUlp(")
                    .replace("Character.charCount(", "utf16Length(").replace("codePointAt(", "scalarAt(")
                    .replace("val index = binarySearch(scroll)", "val index = asList().binarySearch(scroll)")
            }
        }
    }
    filteringCharset = "UTF-8"
    filter { line: String ->
        when {
            line == "import java.util.WeakHashMap" -> "import dev.mochiplay.nativeui.WeakHashMap"
            line == "import java.util.IdentityHashMap" -> "import kotlin.collections.HashMap as IdentityHashMap"
            line == "import java.util.Locale" -> "import androidx.compose.ui.text.intl.Locale"
            line == "import java.lang.Math.PI" -> "import kotlin.math.PI"
            line == "import java.util.Arrays" || line.startsWith("import org.intellij.lang.annotations.") ||
                line == "import dev.drewhamilton.poko.Poko" || line == "@Poko" -> ""
            line == "import ui.feice.mochi.window.LocalDesktopModalWindowControls" ||
                line == "import ui.feice.mochi.window.LocalDesktopWindowGlassSource" -> ""
            line.startsWith("package ui.feice.mochi") -> "$line\nimport dev.mochiplay.nativeui.*"
            else -> line.replace("@Language(\"AGSL\")", "").replace("@JvmOverloads", "").replace("@JvmInline", "")
                .replace("@Volatile", "@kotlin.concurrent.Volatile")
                .replace("System.identityHashCode(", "nativeIdentity(").replace("System.nanoTime()", "monotonicNanos()")
                .replace("Arrays.sort(hits, 0, hitCount)", "hits.sort(0, hitCount)")
                .replace("Locale.getDefault()", "Locale.current")
                .replace("pattern.format(locale, *args)", "formatArguments(pattern, args)")
                .replace("synchronized(", "withCacheLock(").replace("return@synchronized", "return@withCacheLock")
        }
    }
}

apply(from = "icons.gradle.kts")
apply(from = "skia.gradle.kts")

kotlin {
    mingwX64()
    sourceSets {
        commonMain {
            kotlin.srcDir(prepareWidgets.map { it.destinationDir.resolve("commonMain") })
            kotlin.srcDir(tasks.named("prepareIcons").map { it.outputs.files.singleFile.resolve("commonMain") })
            dependencies {
                api("org.jetbrains.kotlinx:kotlinx-collections-immutable:0.5.2")
                implementation("org.jetbrains.compose.foundation:foundation:1.12.2")
                implementation("org.jetbrains.compose.ui:ui-backhandler:1.12.2")
                implementation("org.jetbrains.compose.components:components-resources:1.12.2")
                implementation("androidx.graphics:graphics-shapes:1.1.0")
                implementation("org.jetbrains.kotlinx:atomicfu:0.32.1")
                implementation("com.squareup.okio:okio:3.16.4")
            }
        }
        mingwX64Main {
            kotlin.srcDir(prepareWidgets.map { it.destinationDir.resolve("desktopMain") })
            kotlin.srcDir(tasks.named("prepareIcons").map { it.outputs.files.singleFile.resolve("desktopMain") })
            kotlin.srcDir(tasks.named("prepareSkia"))
        }
    }
}
