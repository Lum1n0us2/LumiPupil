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

package xyz.quaver.pupil.util

import android.content.SharedPreferences
import androidx.compose.runtime.mutableStateListOf
import xyz.quaver.pupil.hitomi.SearchQuery
import xyz.quaver.pupil.types.Tags

private const val PREFERENCE_KEY = "default_query"

object DefaultQuery {

    private val _languages = mutableStateListOf<String>()

    val languages: List<String> get() = _languages

    private val _requiredTags = mutableStateListOf<SearchQuery.Tag>()

    val requiredTags: List<SearchQuery.Tag> get() = _requiredTags

    private val _bannedTags = mutableStateListOf<SearchQuery.Tag>()

    val bannedTags: List<SearchQuery.Tag> get() = _bannedTags

    val signature: String
        get() = buildList {
            languages.forEach { add("language:$it") }
            requiredTags.forEach { add(it.toString()) }
            bannedTags.forEach { add("-$it") }
        }.joinToString(" ")

    private val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == PREFERENCE_KEY) reload()
    }

    fun init() {
        reload()
        Preferences.registerOnSharedPreferenceChangeListener(listener)
    }

    fun apply(query: SearchQuery?): SearchQuery? {
        val terms = buildList {
            query?.let { add(it) }

            languages.map { SearchQuery.Tag("language", it) }.let { tags ->
                when (tags.size) {
                    0 -> Unit
                    1 -> add(tags.single())
                    else -> add(SearchQuery.Or(tags))
                }
            }

            requiredTags.forEach { add(it) }

            bannedTags.forEach { add(SearchQuery.Not(it)) }
        }

        return when (terms.size) {
            0 -> null
            1 -> terms.single()
            else -> SearchQuery.And(terms)
        }
    }

    fun isLanguageSelected(code: String) = _languages.contains(code)

    fun toggleLanguage(code: String) {
        if (!_languages.remove(code)) _languages.add(code)

        save()
    }

    fun clearLanguages() {
        if (_languages.isEmpty()) return

        _languages.clear()
        save()
    }

    fun isRequired(tag: SearchQuery.Tag) = _requiredTags.contains(tag)

    fun addRequired(tag: SearchQuery.Tag) {
        if (_requiredTags.contains(tag)) return

        _requiredTags.add(tag)
        save()
    }

    fun removeRequired(tag: SearchQuery.Tag) {
        if (!_requiredTags.remove(tag)) return

        save()
    }

    fun isBanned(tag: SearchQuery.Tag) = _bannedTags.contains(tag)

    fun ban(tag: SearchQuery.Tag) {
        if (_bannedTags.contains(tag)) return

        _bannedTags.add(tag)
        save()
    }

    fun unban(tag: SearchQuery.Tag) {
        if (!_bannedTags.remove(tag)) return

        save()
    }

    private fun save() {
        Preferences[PREFERENCE_KEY] = signature
    }

    private fun reload() {
        val stored: String = Preferences[PREFERENCE_KEY]

        if (stored == signature) return

        val tags = Tags.parse(stored)

        _languages.clear()
        tags.filter { it.area == "language" && !it.isNegative }
            .map { it.tag }
            .distinct()
            .let { _languages.addAll(it) }

        _requiredTags.clear()
        tags.filter { !it.isNegative && it.area != "language" }
            .map { SearchQuery.Tag(it.area, it.tag) }
            .distinct()
            .let { _requiredTags.addAll(it) }

        _bannedTags.clear()
        tags.filter { it.isNegative }
            .map { SearchQuery.Tag(it.area, it.tag) }
            .distinct()
            .let { _bannedTags.addAll(it) }
    }
}
