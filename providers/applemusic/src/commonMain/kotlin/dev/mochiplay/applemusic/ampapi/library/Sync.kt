package dev.mochiplay.applemusic.ampapi.library

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** Scope is an opaque account/storefront identifier, never a token. Commit only after applying the changes. */
data class Snapshot(val scope: String, val kind: Kind, val items: List<Item> = emptyList())
data class Changes(
    val added: List<Item>, val updated: List<Item>, val removed: List<Item>, val full: Boolean, val next: Snapshot,
)
data class SyncOptions(val scope: String, val kind: Kind, val recentOnly: Boolean = false, val pageSize: Int = 100)
data class SongScan(val scanned: List<Song>, val added: List<Song>, val foundAnchor: Boolean)

/** Recent-only scans can reuse a matching tail for songs and albums. Only full scans report removals. */
suspend fun LibraryClient.sync(opts: SyncOptions, previous: Snapshot? = null): Changes {
    require(opts.scope.isNotBlank() && opts.kind in allKinds) { "Sync requires scope and category" }
    require(previous == null || previous.scope == opts.scope && previous.kind == opts.kind) { "Snapshot scope or category mismatch" }
    val old = previous?.items.orEmpty()
    val oldById = old.associateBy { it.id }
    require(oldById.size == old.size && oldById.keys.none(String::isBlank)) { "Invalid snapshot" }
    val byDate = opts.kind == Kind.SONGS || opts.kind == Kind.ALBUMS
    val size = pageLimit(opts.pageSize)
    suspend fun fetch(offset: Int, limit: Int): Page {
        currentCoroutineContext().ensureActive()
        return items(opts.kind, ItemsOptions(newestFirst = byDate, offset = offset, limit = limit))
    }

    val first = fetch(0, size)
    val seen = mutableSetOf<String>()
    val current = mutableListOf<Item>()
    var page = first
    var full = false
    var pages = 1
    while (true) {
        stable(page.total == first.total && (page.items.isNotEmpty() || !page.hasMore))
        val start = if (pages == 1) 0 else 1
        if (start == 1) stable(page.items.size >= 2 && page.items.first() == current.last())
        for (index in start until page.items.size) {
            val item = page.items[index]
            stable(item.id.isNotBlank() && seen.add(item.id))
            current += item
        }
        if (!page.hasMore) {
            stable(first.total == 0 || first.total == current.size)
            full = true
            break
        }
        stable(first.total == 0 || current.size < first.total)
        if (opts.recentOnly && byDate && first.total > 0) {
            val delta = first.total - old.size
            if (delta in current.indices && (0 until delta).none { current[it].id in oldById } &&
                (delta until current.size).all { current[it].id == old[it - delta].id }) {
                current.addAll(old.subList(current.size - delta, old.size))
                break
            }
        }
        // Overlap the last item to catch a deletion that shifted the next offset backwards.
        page = fetch(current.lastIndex, minOf(100, size + 1))
        pages++
    }
    if (pages > 1) {
        val check = fetch(0, size)
        stable(check.total == first.total && check.hasMore == first.hasMore && check.items == first.items)
    }
    currentCoroutineContext().ensureActive()
    return Changes(
        added = current.filter { it.id !in oldById },
        updated = current.filter { it.id in oldById && oldById[it.id] != it },
        removed = if (full) old.filter { it.id !in seen } else emptyList(),
        full = full,
        next = Snapshot(opts.scope, opts.kind, current),
    )
}

/** A lost anchor never turns the entire scan into additions. */
suspend fun scanNewSongs(anchor: List<String>, margin: Int, limit: Int, fetch: suspend (Int, Int) -> SongPage): SongScan {
    val known = anchor.toSet()
    require(known.isNotEmpty() && known.size == anchor.size && known.none(String::isBlank)) { "Invalid anchor" }
    require(limit > 0 && margin >= 0) { "Invalid song scan bounds" }
    val seen = mutableSetOf<String>()
    val scanned = mutableListOf<Song>()
    val added = mutableListOf<Song>()
    var found = false
    while (scanned.size < limit) {
        currentCoroutineContext().ensureActive()
        val overlap = if (scanned.isEmpty()) 0 else 1
        val offset = scanned.size - overlap
        val size = if (overlap == 0) minOf(100L, anchor.size.toLong() + margin).toInt() else 100
        val count = minOf(size, limit - offset)
        val (songs, more) = fetch(offset, count)
        currentCoroutineContext().ensureActive()
        stable(songs.size <= count && (songs.isNotEmpty() || !more))
        if (overlap == 1) stable(songs.size >= 2 && songs.first().id == scanned.last().id)
        for (index in overlap until songs.size) {
            val song = songs[index]
            stable(song.id.isNotBlank() && seen.add(song.id))
            scanned += song
            if (song.id == anchor.last()) found = true
            if (!found && song.id !in known) added += song
        }
        if (found || !more) break
    }
    return SongScan(scanned, if (found) added else emptyList(), found)
}
