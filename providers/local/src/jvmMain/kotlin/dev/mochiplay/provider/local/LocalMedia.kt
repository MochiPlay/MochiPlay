package dev.mochiplay.provider.local

import dev.mochiplay.i18n.*
import dev.mochiplay.provider.AudioVariant
import dev.mochiplay.provider.Catalog
import dev.mochiplay.provider.Collection
import dev.mochiplay.provider.ImportedFile
import dev.mochiplay.provider.Kind
import dev.mochiplay.provider.MediaRef
import dev.mochiplay.provider.Page
import dev.mochiplay.provider.Track
import java.io.File
import java.net.URI
import java.util.UUID

internal const val SOURCE = "local"
internal const val REGION = "CN"
internal const val ORIGINAL = "original"
private const val PAGE_SIZE = 60

private fun stableId(key: String) = UUID.nameUUIDFromBytes(key.toByteArray()).toString()

/** SAF may return /document/id for a single pick and /tree/parent/document/id for the same file.
 *  Keep the actual grant-bearing URI for playback, normalizing only its identity. */
private fun URI.identity(): String = when (scheme) {
    "file" -> File(this).canonicalPath.let { if (File.separatorChar == '\\') it.lowercase() else it }
    "content" -> {
        require(!rawAuthority.isNullOrBlank()) { text(Res.string.local_invalid_grant) }
        if (rawPath.startsWith("/tree/") && "/document/" in rawPath) {
            "content://$rawAuthority/document/${rawPath.substringAfter("/document/")}"
        } else toString()
    }
    else -> error(text(Res.string.local_unsupported_location))
}

internal fun Snapshot.withImports(filesToAdd: List<ImportedFile>): Snapshot {
    val updated = files.toMutableMap()
    val saved = library.saved.toMutableSet()
    for (file in filesToAdd) {
        val uri = URI(file.uri)
        val key = stableId(uri.identity())
        // A later single-file pick need not include the sidecar granted with a folder.
        val lyrics = file.lyrics?.takeIf { it.isNotBlank() } ?: updated[key]?.lyrics
        updated[key] = file.copy(
            title = file.title.trim().ifBlank { uri.path.substringAfterLast('/').substringBeforeLast('.') },
            artist = file.artist.trim(),
            album = file.album.trim(),
            durationMs = file.durationMs.coerceAtLeast(0),
            lyrics = lyrics
        )
        saved += key
    }
    return Snapshot(updated, library.copy(saved = saved))
}

private fun localRef(id: String, kind: Kind) = MediaRef(SOURCE, id, kind, region = REGION)
private fun ImportedFile.ref(id: String) = localRef(id, if (video) Kind.VIDEO else Kind.SONG)

internal fun Snapshot.lookup(track: Track): ImportedFile = files[track.id]
    ?.takeIf { it.ref(track.id) == track.ref } ?: error(text(Res.string.local_missing_track))

private val ImportedFile.displayArtist get() = artist.ifBlank { text(Res.string.local_unknown_artist) }
private val ImportedFile.displayAlbum get() = album.ifBlank { text(Res.string.local_name) }

private fun ImportedFile.track(id: String) = Track(
    ref = ref(id), title = title, artist = displayArtist, album = displayAlbum, cover = cover, durationMs = durationMs,
    variants = listOf(AudioVariant(ORIGINAL, format)), hasLyrics = !lyrics.isNullOrBlank()
)

internal fun Snapshot.catalog(): Catalog {
    val tracks = files.map { (id, file) -> file.track(id) }
    // Group by raw tags: translated fallback labels must never enter the stable IDs.
    val albums = files.entries.groupBy { it.value.artist to it.value.album }.map { (key, songs) ->
        val (artist, album) = key
        val first = songs.first().value
        Collection(
            localRef(stableId("album\u0000$artist\u0000$album"), Kind.ALBUM),
            first.displayAlbum, songs.map { it.key }, first.displayArtist, songs.firstNotNullOfOrNull { it.value.cover }
        )
    }
    val artists = files.entries.groupBy { it.value.artist }.map { (artist, songs) ->
        Collection(
            localRef(stableId("artist\u0000$artist"), Kind.ARTIST),
            songs.first().value.displayArtist, songs.map { it.key },
            if (songs.size == 1) text(Res.string.local_item_one) else text(Res.string.local_item_count, songs.size.toString()),
            songs.firstNotNullOfOrNull { it.value.cover }
        )
    }
    return Catalog(tracks, albums + artists)
}

private val timing = Regex("""\[\d+:\d+(?:[.:]\d+)?]|\bbegin\s*=\s*["']""")
internal fun ImportedFile.hasTiming() = lyrics?.contains(timing) == true

private val timingOrTag = Regex("""\[\d+:\d+(?:[.:]\d+)?]|<[^<>]+>""")

internal fun Snapshot.search(query: String, cursor: String?): Page<Track> {
    val offset = cursor?.toInt() ?: 0
    val text = query.trim()
    val results = files.asSequence().filter { (_, file) ->
        file.title.contains(text, true) || file.displayArtist.contains(text, true) || file.displayAlbum.contains(text, true) ||
            file.lyrics?.replace(timingOrTag, "")?.contains(text, true) == true
    }.drop(offset).take(PAGE_SIZE + 1).map { (id, file) -> file.track(id) }.toList()
    val next = if (results.size > PAGE_SIZE) (offset + PAGE_SIZE).toString() else null
    return Page(results.take(PAGE_SIZE), next)
}
