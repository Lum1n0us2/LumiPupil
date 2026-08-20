/*
 *     Pupil, Hitomi.la viewer for Android
 *     Copyright (C) 2019  tom5079
 *
 *     This program is free software: you can redistribute it and/or modify
 *     it under the terms of the GNU General Public License as published by
 *     the Free Software Foundation, either version 3 of the License, or
 *     (at your option) any later version.
 *
 *     This program is distributed in the hope that it will be useful,
 *     but WITHOUT ANY WARRANTY; without even the implied warranty of
 *     MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 *     GNU General Public License for more details.
 *
 *     You should have received a copy of the GNU General Public License
 *     along with this program.  If not, see <http://www.gnu.org/licenses/>.
 */

package xyz.quaver.pupil.hitomi

import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope

val validNamespace = listOf(
    "female",
    "male",
    "artist",
    "group",
    "character",
    "series",
    "type",
    "language",
    "tag",
)

/**
 * Structured search query.
 *
 * [doSearch] only understands a flat "positive terms, minus `-` terms" string,
 * so it cannot express OR at all. This tree can, and [evaluate] resolves it
 * against the same [getGalleryIDsForQuery] primitive.
 */
sealed interface SearchQuery {
    data class Tag(
        val namespace: String? = null,
        val tag: String,
    ) : SearchQuery {
        override fun toString() = if (namespace == null) tag else "$namespace:$tag"
    }

    data class And(val queries: List<SearchQuery>) : SearchQuery {
        init {
            require(queries.isNotEmpty()) { "queries cannot be empty" }
        }
    }

    data class Or(val queries: List<SearchQuery>) : SearchQuery {
        init {
            require(queries.isNotEmpty()) { "queries cannot be empty" }
        }
    }

    data class Not(val query: SearchQuery) : SearchQuery
}

private suspend fun allGalleryIDs(sortMode: SortMode): IntArray =
    getGalleryIDsFromNozomi(SearchArgs("all", "index", "all"), sortMode)

private fun SearchQuery.containsOr(): Boolean = when (this) {
    is SearchQuery.Tag -> false
    is SearchQuery.Or -> true
    is SearchQuery.And -> queries.any { it.containsOr() }
    is SearchQuery.Not -> query.containsOr()
}

suspend fun SearchQuery.evaluate(sortMode: SortMode): IntArray {
    val ids = evaluateNode(sortMode)

    return when {
        sortMode == SortMode.RANDOM -> ids.also { it.shuffle() }

        !containsOr() -> ids

        else -> ids.rankedBy(allGalleryIDs(sortMode))
    }
}

private suspend fun SearchQuery.evaluateNode(sortMode: SortMode): IntArray {
    // Bound explicitly: inside coroutineScope the implicit receiver is the
    // CoroutineScope, so a bare toString() would stringify that instead of the tag.
    val self = this

    return coroutineScope {
        when (self) {
            is SearchQuery.Tag ->
                getGalleryIDsForQuery(self.toString().lowercase(), sortMode)

            is SearchQuery.And -> {
                val (negative, positive) = self.queries.partition { it is SearchQuery.Not }

                val excluded = negative.map {
                    async { (it as SearchQuery.Not).query.evaluateNode(sortMode) }
                }

                val included = if (positive.isEmpty())
                    listOf(async { allGalleryIDs(sortMode) })
                else
                    positive.map { async { it.evaluateNode(sortMode) } }

                excluded.awaitAll().fold(
                    included.awaitAll().reduce { acc, ids -> acc.intersectIds(ids) },
                ) { acc, ids -> acc.subtractIds(ids) }
            }

            is SearchQuery.Or ->
                self.queries.map { async { it.evaluateNode(sortMode) } }
                    .awaitAll()
                    .unionIds()

            // Complement, not intersection.
            is SearchQuery.Not -> {
                val all = async { allGalleryIDs(sortMode) }
                val excluded = self.query.evaluateNode(sortMode)
                all.await().subtractIds(excluded)
            }
        }
    }
}
