package xyz.quaver.pupil.ui.viewmodel

import org.junit.Assert.assertEquals
import org.junit.Test
import xyz.quaver.pupil.hitomi.SearchQuery
import xyz.quaver.pupil.hitomi.SortMode
import xyz.quaver.pupil.util.GalleryListState
import xyz.quaver.pupil.util.ReadingFilter

class GalleryPagingTest {
    @Test fun shrinkingKeepsTheFirstVisibleWorkAndAllFilters() {
        val position = GalleryListState(
            query = SearchQuery.Tag("artist", "someone"),
            sortMode = SortMode.POPULAR_WEEK,
            page = 2,
            pageSize = 25,
            firstVisibleItemIndex = 7,
            firstVisibleItemScrollOffset = 18,
            searchBarOffset = -36,
            readingFilter = ReadingFilter.FINISHED.name,
            favoriteFolder = "Archive",
        )
        val smaller = position.atPageSize(10)
        assertEquals(position.copy(page = 4, pageSize = 10, firstVisibleItemIndex = 2), smaller)
        assertEquals(position, smaller.atPageSize(25))
    }

    @Test fun growingDoesNotSkipThePreviousPageBoundary() {
        val position = GalleryListState(page = 2, pageSize = 25)
        assertEquals(GalleryListState(pageSize = 50, firstVisibleItemIndex = 25), position.atPageSize(50))
    }

    @Test fun aLegacyPositionAdoptsTheOldSettingBeforeTheTabIsOpened() {
        val position = GalleryListState(page = 5, firstVisibleItemIndex = 2)
        val labeled = position.atPageSize(25)
        assertEquals(position.copy(pageSize = 25), labeled)
        assertEquals(position.copy(page = 11, pageSize = 10), labeled.atPageSize(10))
    }

    @Test fun thePartialLastPageRemainsReachableAcrossSizes() {
        val total = 103
        val position = GalleryListState(page = 3, pageSize = 50, firstVisibleItemIndex = 2)
        for (size in listOf(5, 10, 25, 50)) {
            val page = position.atPageSize(size)
            assertEquals(galleryPageCount(total, size), page.page)
            assertEquals(total - 1, (page.page - 1) * size + page.firstVisibleItemIndex)
        }
        assertEquals(0, galleryPageCount(0, 10))
        assertEquals(10, galleryPageCount(100, 10))
    }
}
