package code.name.monkey.retromusic.model

import com.google.gson.Gson
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LibraryCategoriesTest {
    private val defaults = listOf(
        CategoryInfo(CategoryInfo.Category.Home, true),
        CategoryInfo(CategoryInfo.Category.Songs, true),
        CategoryInfo(CategoryInfo.Category.Albums, true),
        CategoryInfo(CategoryInfo.Category.Playlists, true),
        CategoryInfo(CategoryInfo.Category.RetroYT, true),
        CategoryInfo(CategoryInfo.Category.Artists, false),
        CategoryInfo(CategoryInfo.Category.Genres, false),
        CategoryInfo(CategoryInfo.Category.Folder, false),
        CategoryInfo(CategoryInfo.Category.Search, false)
    )

    @Test
    fun legacyTabsGainRetroYTWithoutLosingCategoriesOrMutatingSavedValues() {
        val legacy = listOf(CategoryInfo.Category.Home, CategoryInfo.Category.Songs,
            CategoryInfo.Category.Albums, CategoryInfo.Category.Artists, CategoryInfo.Category.Playlists)
            .map { CategoryInfo(it, true) }
        val migrated = normalizeLibraryCategories(legacy, defaults)
        assertEquals(5, migrated.count { it.visible })
        assertTrue(migrated.first { it.category == CategoryInfo.Category.RetroYT }.visible)
        assertFalse(migrated.first { it.category == CategoryInfo.Category.Artists }.visible)
        assertEquals(legacy.map { it.category }, migrated.take(5).map { it.category })
        assertTrue(legacy.all { it.visible })
    }

    @Test
    fun customTabsKeepArtistsWhenThereIsRoom() {
        val saved = listOf(CategoryInfo(CategoryInfo.Category.Folder, true),
            CategoryInfo(CategoryInfo.Category.Artists, true))
        val migrated = normalizeLibraryCategories(saved, defaults)
        assertEquals(listOf(CategoryInfo.Category.Folder, CategoryInfo.Category.Artists,
            CategoryInfo.Category.RetroYT), migrated.filter { it.visible }.map { it.category })
    }

    @Test
    fun userCanHideRetroYTAfterMigration() {
        val saved = defaults.map { it.copy(visible = it.category == CategoryInfo.Category.Songs) }
        val migrated = normalizeLibraryCategories(saved, defaults)
        assertFalse(migrated.first { it.category == CategoryInfo.Category.RetroYT }.visible)
        assertEquals(listOf(CategoryInfo.Category.Songs), migrated.filter { it.visible }.map { it.category })
    }

    @Test
    fun oversizedConfigurationKeepsFiveVisibleTabsAndRetroYT() {
        val migrated = normalizeLibraryCategories(defaults.map { it.copy(visible = true) }, defaults)
        assertEquals(5, migrated.count { it.visible })
        assertEquals(defaults.size, migrated.size)
        assertTrue(migrated.first { it.category == CategoryInfo.Category.RetroYT }.visible)
    }

    @Test
    fun duplicateAndNullCategoriesCannotCreateInvalidNavigationItems() {
        val unknown = Gson().fromJson("{\"category\":\"FutureCategory\",\"visible\":true}", CategoryInfo::class.java)
        val migrated = normalizeLibraryCategories(listOf(null, unknown,
            CategoryInfo(CategoryInfo.Category.Songs, true),
            CategoryInfo(CategoryInfo.Category.Songs, false)), defaults)
        assertEquals(1, migrated.count { it.category == CategoryInfo.Category.Songs })
        assertTrue(migrated.first { it.category == CategoryInfo.Category.Songs }.visible)
        assertEquals(defaults.size, migrated.size)
    }

    @Test
    fun emptyConfigurationsRemainNavigable() {
        assertEquals(defaults, normalizeLibraryCategories(null, defaults))
        val migrated = normalizeLibraryCategories(defaults.map { it.copy(visible = false) }, defaults)
        assertEquals(listOf(CategoryInfo.Category.RetroYT), migrated.filter { it.visible }.map { it.category })
    }
}
