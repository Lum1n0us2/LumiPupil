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

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import xyz.quaver.pupil.histories
import xyz.quaver.pupil.settings
import xyz.quaver.pupil.util.downloader.CacheUsage
import xyz.quaver.pupil.util.downloader.clearIdleCache
import xyz.quaver.pupil.util.downloader.imageCacheUsage

private val eviction = Mutex()

fun cleanCache(context: Context) = CoroutineScope(Dispatchers.IO).launch {
    val limit = settings.value.cacheLimitGigabytes.toLong() * 1024 * 1024 * 1024
    if (limit <= 0L || !eviction.tryLock()) return@launch
    try {
        val entries = runCatching { imageCacheUsage(context.cacheDir) }.getOrNull() ?: return@launch
        trimImageCache(entries, histories.items, limit) { clearIdleCache(context, it) }
    } finally {
        eviction.unlock()
    }
}

// Reclaim unlisted works first, then follow reading history from oldest to newest.
// A protected or unavailable work contributes to usage until its files are gone.
internal fun trimImageCache(
    entries: List<CacheUsage>,
    history: List<Int>,
    limit: Long,
    clear: (Int) -> Boolean,
) {
    var size = entries.sumOf { it.bytes }
    if (limit <= 0L || size <= limit) return
    val byId = entries.associateBy { it.galleryID }
    val listed = history.toSet()
    val unlisted = byId.keys.asSequence().filterNot { it in listed }
    for (id in unlisted + listed.asSequence()) {
        val entry = byId[id] ?: continue
        if (clear(id)) size -= entry.bytes
        if (size <= limit / 2) break
    }
}
