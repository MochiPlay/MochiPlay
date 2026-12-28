package dev.mochiplay.app

import dev.mochiplay.app.PageId.*
import kotlin.test.*

class DesktopNavigationTest {
    private class Session : Navigation() {
        fun save() = exportNavigation()
        fun restore(raw: String, tabs: Set<PageId> = setOf(HOME, DISCOVER, RADIO, LIBRARY, SEARCH)) =
            restoreNavigation(raw, tabs, tabs.first())
    }

    @Test
    fun explicitDestinationsIgnoreOldStacksButMobileTabsResumeThem() {
        val previous = Session()
        previous.go(DISCOVER)
        previous.go(SONGS)
        previous.go(HOME)
        val saved = previous.save()
        val phone = Session().apply { restore(saved) }
        phone.go(DISCOVER)
        assertEquals(SONGS, phone.page)
        phone.go(DISCOVER)
        assertEquals(DISCOVER, phone.page)

        val desktop = Session().apply { restore(saved) }
        desktop.openDesktopDestination(Route(DISCOVER))
        assertEquals(PageFrame(DISCOVER, Route(DISCOVER), 0), desktop.pageFrame)
        desktop.openDesktopDestination(Route(SONGS))
        assertEquals(PageFrame(LIBRARY, Route(SONGS), 1), desktop.pageFrame)
        desktop.openDesktopDestination(Route(RADIO))
        desktop.openDesktopDestination(Route(DISCOVER))
        assertEquals(Route(DISCOVER), desktop.currentRoute)
        assertEquals(Route(DISCOVER), desktop.sidebarSelection { it.page == SONGS })
    }

    @Test
    fun rootsAlwaysOpenAtDepthZeroAndReselectScrolls() {
        val nav = Session()
        for (root in listOf(DISCOVER, HOME, SEARCH, LIBRARY, RADIO)) {
            nav.go(root)
            nav.go(ALBUM, "nested")
            nav.go(if (root == HOME) RADIO else HOME)
            nav.go(SETTINGS)
            nav.showPlayer = true
            nav.quality()
            nav.openDesktopDestination(Route(root))
            assertFalse(nav.showPlayer)
            assertNull(nav.dialog)
            assertEquals(PageFrame(root, Route(root), 0), nav.pageFrame)
            val before = nav.scrollToTopSerial
            nav.openDesktopDestination(Route(root))
            assertEquals(before + 1, nav.scrollToTopSerial)
        }
    }

    @Test
    fun restoredNestedDetailsKeepTheRightLinkAndBackPath() {
        val nav = Session()
        val recent = Route(SECTION, "recent")
        val playlist = Route(PLAYLIST, "road")
        val links = setOf(recent, playlist, Route(PLAYLISTS), Route(ARTISTS), Route(SETTINGS), Route(ACCOUNT))
        nav.openDesktopDestination(recent)
        nav.go(ALBUM, "a")
        assertEquals(recent, nav.sidebarSelection(links::contains))
        nav.openDesktopDestination(Route(ARTISTS))
        assertEquals(PageFrame(LIBRARY, Route(ARTISTS), 1), nav.pageFrame)
        nav.openDesktopDestination(playlist)
        nav.go(ARTIST, "b")
        nav.go(SETTINGS)
        nav.go(TERMS)
        assertEquals(Route(SETTINGS), nav.sidebarSelection(links::contains))
        nav.openDesktopDestination(Route(ACCOUNT))
        assertEquals(Route(ACCOUNT), nav.sidebarSelection(links::contains))
        val restored = Session().apply { restore(nav.save()) }
        assertEquals(Route(ARTIST, "b"), restored.currentRoute)
        assertEquals(playlist, restored.sidebarSelection(links::contains))
        assertEquals(Route(PLAYLISTS), restored.sidebarSelection((links - playlist)::contains))
        for (destination in listOf(playlist, Route(PLAYLISTS), Route(LIBRARY), Route(HOME))) {
            assertTrue(restored.back())
            assertEquals(destination, restored.currentRoute)
        }
        assertFalse(restored.back())
    }

    @Test
    fun libraryOnlyProvidersHaveNoPhantomHomeOrUnsupportedRestoredTabs() {
        val nav = Session()
        nav.go(SEARCH)
        nav.go(ALBUM, "nested")
        nav.restore(nav.save(), setOf(LIBRARY))
        assertEquals(Route(LIBRARY), nav.currentRoute)
        nav.openDesktopDestination(Route(ALBUMS))
        nav.openDesktopDestination(Route(DOWNLOADS))
        assertTrue(nav.back())
        assertEquals(ALBUMS, nav.page)
        assertTrue(nav.back())
        assertEquals(LIBRARY, nav.page)
        assertFalse(nav.back())
    }
}
