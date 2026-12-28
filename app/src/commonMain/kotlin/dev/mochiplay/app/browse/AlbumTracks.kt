package dev.mochiplay.app.browse

import dev.mochiplay.provider.Track

/** The display title never replaces the original queue member used for playback and menus. */
internal data class AlbumRow(val track: Track, val title: String, val heading: WorkHeading? = null)
internal data class WorkHeading(val composer: String?, val work: String)

internal class AlbumTracks(tracks: List<Track>) {
    val queue = tracks.sortedWith(compareBy({ it.disc.coerceAtLeast(1) }, { it.number }, { it.title }))
    val discs: Map<Int, List<AlbumRow>>

    init {
        val parts = queue.map { it.albumPart() }
        // A work may span discs. For untagged titles, require a repeated prefix before splitting.
        val works = parts.mapNotNull { it.heading }.filter { it.work.isNotBlank() }.groupBy { it.work }
        val composers = works.mapValues { (_, group) -> group.mapNotNull { it.composer }.distinct().singleOrNull() }
        discs = parts.groupBy { it.track.disc.coerceAtLeast(1) }.mapValues { (_, songs) ->
            var previous: WorkHeading? = null
            songs.map { row ->
                val heading = row.heading
                val song = row.track
                val tagged = song.credit("work") != null || song.credit("movement") != null ||
                    song.credit("movementNumber") != null || (heading?.composer != null && song.isClassical())
                val repeatedWork = heading != null && works[heading.work].orEmpty().size >= 2
                if (!tagged && !repeatedWork) {
                    previous = null
                    AlbumRow(song, song.title)
                } else {
                    val group = heading?.copy(composer = heading.composer ?: composers[heading.work])
                    val display = row.copy(heading = group.takeUnless { it == previous })
                    previous = group
                    display
                }
            }
        }
    }
}

private fun Track.credit(key: String) = credits[key]?.trim()?.takeIf { it.isNotEmpty() }
private fun Track.isClassical() = genre.contains("Classical", ignoreCase = true) || "古典" in genre || "クラシック" in genre
private val movementPrefix = Regex("""^(?:[0-9]+|[IVXLCDM]+)(?:[.、:)：\s]+|$)""", RegexOption.IGNORE_CASE)

private fun Track.albumPart(): AlbumRow {
    val composer = credit("composer")
    val movement = credit("movement")
    val number = credit("movementNumber")?.toIntOrNull()?.takeIf { it > 0 }
    val separator = maxOf(title.lastIndexOf(": "), title.lastIndexOf('：'))
    val suffix = if (separator > 0) title.substring(separator + 1).trim() else ""
    val shortTitle = suffix.ifBlank { title }
    val part = when {
        movement == null -> shortTitle
        shortTitle.replaceFirst(movementPrefix, "").equals(movement, ignoreCase = true) -> shortTitle
        else -> movement
    }
    val work = credit("work") ?: when {
        suffix.isNotEmpty() -> title.substring(0, separator).trim()
        movement != null && !title.equals(part, ignoreCase = true) -> title
        else -> ""
    }
    val workTitle = work.withoutComposer(composer).takeUnless { it.equals(part, ignoreCase = true) }.orEmpty()
    val heading = if (workTitle.isNotEmpty() || composer != null) WorkHeading(composer, workTitle) else null
    val display = if (movement != null || workTitle.isNotEmpty()) numberedMovement(number, part) else part
    return AlbumRow(this, display, heading)
}

internal fun numberedMovement(number: Int?, part: String): String =
    if (number != null && number > 0 && part.isNotBlank() && !movementPrefix.containsMatchIn(part)) "$number. $part" else part

private fun String.withoutComposer(composer: String?): String {
    if (composer == null) return this
    val colon = indexOfAny(charArrayOf(':', '：'))
    if (colon < 1) return this
    val prefix = substring(0, colon).trim()
    val matches = composer.equals(prefix, ignoreCase = true) || composer.endsWith(" $prefix", ignoreCase = true)
    return if (matches) substring(colon + 1).trim() else this
}
