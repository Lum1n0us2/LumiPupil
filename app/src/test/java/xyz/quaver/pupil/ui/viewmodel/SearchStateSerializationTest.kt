package xyz.quaver.pupil.ui.viewmodel

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Test
import xyz.quaver.pupil.hitomi.SearchQuery
import xyz.quaver.pupil.hitomi.SortMode

class SearchStateSerializationTest {

    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun `round trips a whole screen worth of state`() {
        val state = SearchState(
            query = SearchQuery.Tag("artist", "someone"),
            sortMode = SortMode.POPULAR_WEEK,
            page = 4,
            searchBarOffset = -137,
        )

        assertEquals(state, json.decodeFromString<SearchState>(json.encodeToString(state)))
    }

    @Test
    fun `a state written before a field existed keeps the rest`() {
        assertEquals(
            SearchState(sortMode = SortMode.RANDOM, page = 2),
            json.decodeFromString<SearchState>("""{"sortMode":"RANDOM","page":2}"""),
        )
    }

    @Test
    fun `a state written after a field was dropped keeps the rest`() {
        assertEquals(
            SearchState(page = 3),
            json.decodeFromString<SearchState>("""{"page":3,"itemsPerPage":25}"""),
        )
    }
}
