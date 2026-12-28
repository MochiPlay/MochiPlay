package dev.mochiplay.applemusic.ampapi

import kotlinx.serialization.json.*

internal val emptyObject = JsonObject(emptyMap())
private val emptyArray = JsonArray(emptyList())
fun JsonObject.str(key: String): String = (get(key) as? JsonPrimitive)?.contentOrNull.orEmpty()
fun JsonObject.obj(key: String): JsonObject = get(key) as? JsonObject ?: emptyObject
fun JsonObject.arr(key: String): JsonArray = get(key) as? JsonArray ?: emptyArray
internal fun JsonObject.strings(key: String) = arr(key).mapNotNull { (it as? JsonPrimitive)?.contentOrNull }

data class ArtworkColors(
    val bgColor: String, val textColor1: String, val textColor2: String, val textColor3: String, val textColor4: String,
)

private fun JsonObject.colors() = ArtworkColors(
    str("bgColor"), str("textColor1"), str("textColor2"), str("textColor3"), str("textColor4"),
)

data class MotionArtwork(val square: String, val tall: String, val squareColors: ArtworkColors, val tallColors: ArtworkColors)
data class ArtistCredit(val id: String, val name: String, val url: String)

data class ResourcePage(val data: List<Resource>, val next: String, val total: Int?, val nextOffset: Int? = null)
class ErrRepeatedPage(path: String) : IllegalStateException("Repeated Apple Music page: ${path.substringBefore('?')}")

class Document(val raw: JsonObject) {
    val next: String get() = raw.str("next")
    val total: Int? get() = raw.obj("meta").str("total").toIntOrNull()
    val data: List<Resource> by lazy { page(raw).data }
    val resources: JsonObject get() = raw.obj("resources")

    fun resolve(ref: JsonObject): Resource {
        val mapped = resources.obj(ref.str("type"))[ref.str("id")] as? JsonObject
        return Resource(if (mapped == null) ref else JsonObject(ref + mapped), this)
    }

    operator fun get(type: String, id: String): Resource? {
        val mapped = resources.obj(type)[id] as? JsonObject
        if (mapped != null) return resolve(buildJsonObject { put("type", type); put("id", id) })
        return data.firstOrNull { it.id == id && (type.isEmpty() || it.type == type) }
    }

    fun page(raw: JsonObject): ResourcePage {
        val next = raw.str("next")
        return ResourcePage(
            raw.arr("data").filterIsInstance<JsonObject>().map(::resolve), next,
            raw.obj("meta").str("total").toIntOrNull(), queryOf(next)["offset"]?.toIntOrNull(),
        )
    }

    fun operationId(type: String, id: String): String =
        (raw.obj("meta").obj("operation").obj(type).arr(id).firstOrNull() as? JsonObject)?.str("id")
            ?.takeIf(String::isNotBlank) ?: data.singleOrNull()?.id.orEmpty()

    fun join(more: Document): Document {
        val merged = resources.toMutableMap()
        for ((type, values) in more.resources) {
            if (values is JsonObject) merged[type] = JsonObject(resources.obj(type) + values)
        }
        return Document(JsonObject(raw + mapOf(
            "resources" to JsonObject(merged), "data" to JsonArray(raw.arr("data") + more.raw.arr("data")),
            "next" to JsonPrimitive(more.next), "meta" to JsonObject(more.raw.obj("meta") + raw.obj("meta")),
        )))
    }
}

/** Preserves unknown attributes and resolves relationships lazily, including cyclic resource graphs. */
class Resource(val raw: JsonObject, private val document: Document = Document(emptyObject)) {
    val id = raw.str("id")
    val type = raw.str("type")
    val attributes = raw.obj("attributes")
    val name get() = attributes.str("name")
    val artistName get() = attributes.str("artistName")
    private val album get() = relationship("albums").data.firstOrNull()
    val albumName get() = attributes.str("albumName").ifBlank { album?.name.orEmpty() }
    val albumId get() = album?.id.orEmpty()
    val discNumber get() = attributes.str("discNumber").toIntOrNull() ?: 1
    val trackNumber get() = attributes.str("trackNumber").toIntOrNull() ?: 0
    internal val workCredits: Map<String, String> get() = buildMap {
        attributes.str("composerName").trim().takeIf { it.isNotEmpty() }?.let { put("composer", it) }
        attributes.str("workName").trim().takeIf { it.isNotEmpty() }?.let { put("work", it) }
        attributes.str("movementName").trim().takeIf { it.isNotEmpty() }?.let { put("movement", it) }
        attributes.str("movementNumber").toIntOrNull()?.takeIf { it > 0 }?.let { put("movementNumber", it.toString()) }
    }
    val hasLyrics get() = attributes.str("hasLyrics") == "true" || attributes.str("hasTimeSyncedLyrics") == "true"
    val plainLyricsOnly get() = hasLyrics && attributes.str("hasTimeSyncedLyrics") == "false"
    internal fun withAttributes(attrs: JsonObject) = Resource(JsonObject(raw + ("attributes" to attrs)), document)
    val url get() = attributes.str("url")
    val artworkUrl get() = attributes.obj("artwork").str("url")
    val artworkColors get() = attributes.obj("artwork").colors()
    val durationInMillis get() = attributes.str("durationInMillis").toLongOrNull() ?: 0L
    val previewUrl get() = attributes.arr("previews").filterIsInstance<JsonObject>().firstNotNullOfOrNull {
        it.str("url").takeIf { url -> url.startsWith("https://") }
    }.orEmpty()
    val extendedAssetUrls get() = attributes.obj("extendedAssetUrls")
    val isCompilation get() = attributes.str("isCompilation") == "true" || album?.attributes?.str("isCompilation") == "true"
    val inLibraryKnown get() = attributes.str("inLibrary").toBooleanStrictOrNull() != null
    val inLibrary get() = attributes.str("inLibrary") == "true"
    val isMusicVideo get() = type.removePrefix("library-") == "music-videos"
    val isUploadedLibrarySong get() = type == "library-songs" && attributes.obj("playParams").str("kind") == "song" &&
        isLibrarySongId(attributes.obj("playParams").str("id")) && !isCatalogId(catalogId)
    val catalogId: String get() {
        val play = attributes.obj("playParams")
        return play.str("catalogId").ifBlank {
            play.str("globalId").takeIf { type == "library-songs" && isCatalogId(it) }
                ?: play.str("reportingId").takeIf(::isCatalogId)
                ?: relationship("catalog").data.firstOrNull { it.id.isNotBlank() }?.id ?: id
        }
    }
    val artistCredits get() = relationship("artists").data.map { ArtistCredit(it.id, it.name, it.url) }
    val lyricSnippet get() = raw.obj("meta").arr("snippets").filterIsInstance<JsonObject>()
        .filter { it.str("kind").equals("lyric", true) }
        .map { it.str("text").replace(Regex("<[^>]+>"), "").replace(Regex("\\s+"), " ").trim() }
        .firstOrNull(String::isNotEmpty).orEmpty()
    val motionArtwork: MotionArtwork get() {
        val clips = attributes.obj("editorialVideo")
        fun clip(vararg keys: String) = keys.map { clips.obj(it) }.firstOrNull { it.str("video").isNotBlank() } ?: emptyObject
        val square = clip("motionDetailSquare", "motionSquareVideo1x1", "motionArtistSquare1x1")
        val tall = clip("motionDetailTall", "motionTallVideo3x4")
        return MotionArtwork(square.str("video"), tall.str("video"), square.obj("previewFrame").colors(), tall.obj("previewFrame").colors())
    }
    fun relationship(name: String): ResourcePage = document.page(raw.obj("relationships").obj(name))
    fun view(name: String): ResourcePage = document.page(raw.obj("views").obj(name))
}

suspend fun AmpClient.followParts(first: Document, query: Map<String, String> = emptyMap(), maxPages: Int = 1000): Document {
    var result = first
    val seen = mutableSetOf<String>()
    while (result.next.isNotBlank() && seen.size < maxPages) {
        val path = continueNextUrl(result.next, query)
        if (!seen.add(path)) throw ErrRepeatedPage(path)
        result = result.join(Document(doJson(path)))
    }
    return result
}
