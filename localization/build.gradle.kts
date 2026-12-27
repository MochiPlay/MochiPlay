import org.w3c.dom.Element
import javax.xml.parsers.DocumentBuilderFactory

plugins {
    kotlin("multiplatform")
    id("com.android.kotlin.multiplatform.library")
    id("org.jetbrains.compose")
    id("org.jetbrains.kotlin.plugin.compose")
    id("com.bitsycore.compose-desktop-native.bridge")
}

compose.resources {
    publicResClass = true
    packageOfResClass = "dev.mochiplay.i18n"
}

// Compose generates the type-safe resource accessors. Only the language menu
// needs a separate index, since Compose doesn't expose the available locales.
abstract class GenerateLanguageIndex : DefaultTask() {
    @get:InputDirectory
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val resources: DirectoryProperty

    @get:OutputDirectory
    abstract val output: DirectoryProperty

    private fun language(directory: File): String {
        if (directory.name == "values") return "en"
        val tag = directory.name.removePrefix("values-").removePrefix("b+")
            .replace('+', '-').replace("-r", "-")
        require(tag.matches(Regex("[a-z]{2,3}(-[A-Z][a-z]{3})?(-[A-Z]{2}|-[0-9]{3})?"))) {
            "Invalid locale directory: ${directory.name}"
        }
        return tag
    }

    private fun arguments(value: String, location: String): Map<Int, String> {
        val token = Regex("""%([1-9][0-9]*)\$([sd])""")
        val args = mutableMapOf<Int, String>()
        token.findAll(value).forEach { match ->
            val (index, kind) = match.destructured
            val previous = args.put(index.toInt(), kind)
            require(previous == null || previous == kind) { "$location: conflicting types for argument $index" }
        }
        require(!Regex("""%[A-Za-z0-9$%]""").containsMatchIn(token.replace(value, ""))) {
            "$location: invalid format; use indexed parameters such as %1\$s"
        }
        require(args.keys.sorted() == (1..args.size).toList()) { "$location: nonconsecutive arguments" }
        return args
    }

    @TaskAction
    fun generate() {
        val parser = DocumentBuilderFactory.newInstance().apply {
            setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
        }.newDocumentBuilder()
        val locales = sortedMapOf<String, String>()
        val defaults = mutableMapOf<String, Map<Int, String>>()
        val folders = resources.asFile.get().listFiles().orEmpty()
            .filter { it.isDirectory && (it.name == "values" || it.name.startsWith("values-")) }
            .sortedBy { it.name }
        require(folders.firstOrNull()?.name == "values") { "Missing default English resources (values/)" }
        for (folder in folders) {
            val tag = language(folder)
            require(tag !in locales) { "Duplicate locale $tag" }
            val seen = mutableSetOf<String>()
            for (file in folder.listFiles().orEmpty().filter { it.extension == "xml" }.sortedBy { it.name }) {
                val root = parser.parse(file).documentElement
                require(root.tagName == "resources") { "$file: expected <resources>" }
                val strings = root.getElementsByTagName("string")
                for (i in 0 until strings.length) {
                    val element = strings.item(i) as Element
                    val key = element.getAttribute("name")
                    val value = element.textContent
                    val location = "${folder.name}/${file.name}: $key"
                    require(key.matches(Regex("[a-z][a-z0-9_]*"))) { "$location: invalid resource name" }
                    require(seen.add(key)) { "$location: duplicate resource" }
                    require(value.isNotBlank()) { "$location: missing translation" }
                    val args = arguments(value, location)
                    if (tag == "en") defaults[key] = args else {
                        require(key in defaults) { "$location: not in default resources" }
                        require(defaults[key] == args) { "$location: expected ${defaults[key]} arguments, got $args" }
                    }
                    if (key == "language_name") {
                        require(args.isEmpty() && value.none { it == '\n' || it == '\r' }) { "$location: invalid language label" }
                        locales[tag] = value.trim()
                    }
                }
            }
            require(tag in locales) { "${folder.name}: missing language_name" }
            require(seen == defaults.keys) { "${folder.name}: missing ${defaults.keys - seen}" }
        }
        val generated = output.file("LanguageIndex.kt").get().asFile
        generated.parentFile.mkdirs()
        generated.writeText(buildString {
            appendLine("package dev.mochiplay.i18n")
            appendLine("internal val languageNames = mapOf(")
            for ((tag, name) in locales) {
                val label = name.replace("\\", "\\\\").replace("\"", "\\\"").replace("$", "\\$")
                appendLine("    \"$tag\" to \"$label\",")
            }
            appendLine(")")
        })
    }
}

val generateLanguageIndex = tasks.register<GenerateLanguageIndex>("generateLanguageIndex") {
    resources.set(layout.projectDirectory.dir("src/commonMain/composeResources"))
    output.set(layout.buildDirectory.dir("generated/languageIndex"))
}

kotlin {
    android {
        namespace = "dev.mochiplay.i18n"
        compileSdk = 37
        minSdk = 23
        androidResources { enable = true }
    }
    jvm("desktop")
    mingwX64()
    sourceSets {
        commonMain {
            kotlin.srcDir(generateLanguageIndex)
            dependencies {
                api("org.jetbrains.compose.components:components-resources:1.12.2")
                implementation("org.jetbrains.compose.runtime:runtime:1.12.2")
                implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.10.2")
            }
        }
        androidMain.dependencies { implementation("org.jetbrains.compose.ui:ui:1.12.2") }
    }
}
