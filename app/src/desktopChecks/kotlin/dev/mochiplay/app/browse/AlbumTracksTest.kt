package dev.mochiplay.app.browse

import dev.mochiplay.provider.MediaRef
import dev.mochiplay.provider.Track
import kotlin.test.*

class AlbumTracksTest {
    private val composer = "Ludwig van Beethoven"
    private val work = "Symphony No. 5 in C Minor, Op. 67"
    private val first = Track(MediaRef("applemusic", "1"), "$work: I. Allegro", "Orchestra", "Album",
        credits = mapOf("composer" to composer))
    private val second = first.copy(ref = MediaRef("applemusic", "2"), number = 2, title = "$work: II. Andante")

    @Test
    fun shortenedTitlesKeepTheOriginalQueueAcrossDiscs() {
        val third = first.copy(ref = MediaRef("applemusic", "3"), disc = 2, title = "$work: III. Scherzo")
        val album = AlbumTracks(listOf(third, second, first))
        val rows = album.discs.values.flatten()
        assertEquals(listOf("I. Allegro", "II. Andante", "III. Scherzo"), rows.map { it.title })
        assertEquals(listOf(WorkHeading(composer, work), null, WorkHeading(composer, work)), rows.map { it.heading })
        assertEquals(listOf(first, second, third), album.queue)
        rows.forEachIndexed { i, row -> assertSame(album.queue[i], row.track) }
        assertSame(third, album.queue[album.queue.indexOf(rows[1].track) + 1])
    }

    @Test
    fun taggedWorksAndMovementNumbersAreNotRepeated() {
        val tags = mapOf("composer" to composer, "work" to "Beethoven: $work")
        val one = first.copy(credits = tags + mapOf("movement" to "Allegro", "movementNumber" to "1"))
        val two = second.copy(title = "Andante", credits = tags + mapOf("movement" to "Andante", "movementNumber" to "2"))
        val rows = AlbumTracks(listOf(one, two)).discs.getValue(1)
        assertEquals(WorkHeading(composer, work), rows[0].heading)
        assertEquals("I. Allegro", rows[0].title)
        assertNull(rows[1].heading)
        assertEquals("2. Andante", rows[1].title)
    }

    @Test
    fun onlyAnUnambiguousComposerIsSharedAcrossMovements() {
        val one = first.copy(title = work, credits = mapOf("movement" to "Allegro"))
        val two = second.copy(title = work, credits = second.credits + ("movement" to "Andante"))
        val rows = AlbumTracks(listOf(one, two)).discs.getValue(1)
        assertEquals(WorkHeading(composer, work), rows[0].heading)
        assertNull(rows[1].heading)
        assertEquals(listOf("Allegro", "Andante"), rows.map { it.title })
        val other = first.copy(number = 3, credits = mapOf("composer" to "Another composer"))
        val ambiguous = AlbumTracks(listOf(one, two, other)).discs.getValue(1)
        assertEquals(listOf(null, composer, "Another composer"), ambiguous.map { it.heading?.composer })
    }

    @Test
    fun ordinarySongsKeepTheirFullTitleEvenWithSongwriterCredits() {
        val tracks = listOf(first.copy(title = "Side A: Intro"), second.copy(title = "A song"),
            second.copy(title = "Finale", number = 3))
        assertEquals(tracks.map { AlbumRow(it, it.title) }, AlbumTracks(tracks).discs.getValue(1))
    }

    @Test
    fun localizedWorksAndMissingCreditsStillHaveUsableTitles() {
        val one = first.copy(title = "第五交响曲：第一乐章", credits = emptyMap())
        val two = second.copy(title = "第五交响曲：第二乐章", credits = mapOf("composer" to "  "))
        val rows = AlbumTracks(listOf(one, two)).discs.getValue(1)
        assertEquals(WorkHeading(null, "第五交响曲"), rows[0].heading)
        assertEquals(listOf("第一乐章", "第二乐章"), rows.map { it.title })
        val single = first.copy(title = work, genre = "古典音乐")
        assertEquals(AlbumRow(single, work, WorkHeading(composer, "")), AlbumTracks(listOf(single)).discs.getValue(1).single())
    }
}
