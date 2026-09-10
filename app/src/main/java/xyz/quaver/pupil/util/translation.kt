/*
 *     Pupil, Hitomi.la viewer for Android
 *     Copyright (C) 2020  tom5079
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

import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import xyz.quaver.pupil.network.pupilClient
import java.util.Locale

var translations: Map<String, String> by mutableStateOf(run {
    updateTranslations()
    emptyMap()
})
    private set

fun updateTranslations() = CoroutineScope(Dispatchers.IO).launch {
    translations = emptyMap()
    translations = kotlin.runCatching {
        pupilClient.getTranslations(
            Preferences["tag_translation", ""]
                .let { if (it.isEmpty()) Locale.getDefault().language else it }
        )
    }.getOrElse { emptyMap() }
}

suspend fun getAvailableLanguages(): List<String> =
    kotlin.runCatching {
        pupilClient.getAvailableLanguages()
    }.getOrElse {
        Log.e("PUPILD", "FAILED TO GET LANGUAGES", it)
        emptyList()
    }
