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

package xyz.quaver.pupil.ui.compose

import android.graphics.BitmapFactory
import android.util.LruCache
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Request
import xyz.quaver.pupil.R
import xyz.quaver.pupil.okHttpClient

/**
 * Thumbnail loader built on the app's existing OkHttp [client].
 *
 * Deliberately not Coil: Coil 2.x requires OkHttp 4, and this project is still on
 * 3.12.x, which the rest of the networking code is written against. Using the
 * shared client also means proxy, TLS and User-Agent settings apply for free.
 */
private object ThumbnailCache {
    // Roughly 1/8 of the heap, the conventional bitmap cache budget.
    private val maxSize = (Runtime.getRuntime().maxMemory() / 1024 / 8).toInt()

    private val cache = object : LruCache<String, ImageBitmap>(maxSize) {
        override fun sizeOf(key: String, value: ImageBitmap): Int =
            value.height * value.width * 4 / 1024
    }

    operator fun get(url: String): ImageBitmap? = cache.get(url)

    operator fun set(url: String, bitmap: ImageBitmap) {
        cache.put(url, bitmap)
    }
}

private sealed interface ImageState {
    data object Loading : ImageState
    data class Success(val bitmap: ImageBitmap) : ImageState
    data object Error : ImageState
}

private suspend fun loadThumbnail(url: String): ImageState = withContext(Dispatchers.IO) {
    ThumbnailCache[url]?.let { return@withContext ImageState.Success(it) }

    runCatching {
        val request = Request.Builder()
            .url(url)
            // Hitomi's image hosts answer 403 without this.
            .header("Referer", "https://hitomi.la/")
            .build()

        val bytes = okHttpClient.newCall(request).execute().use { response ->
            if (response.code != 200) error("CODE ${response.code}")
            response.body?.bytes() ?: error("Empty body")
        }

        BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
            ?.asImageBitmap()
            ?: error("Failed to decode image")
    }.fold(
        onSuccess = { bitmap ->
            ThumbnailCache[url] = bitmap
            ImageState.Success(bitmap)
        },
        onFailure = { ImageState.Error },
    )
}

@Composable
fun RemoteImage(
    url: String?,
    modifier: Modifier = Modifier,
    contentDescription: String? = null,
    contentScale: ContentScale = ContentScale.Crop,
) {
    if (url.isNullOrEmpty()) {
        ImagePlaceholder(modifier)
        return
    }

    val state by produceState<ImageState>(ImageState.Loading, url) {
        value = ImageState.Loading
        value = loadThumbnail(url)
    }

    when (val current = state) {
        is ImageState.Success -> Image(
            bitmap = current.bitmap,
            contentDescription = contentDescription,
            modifier = modifier,
            contentScale = contentScale,
        )

        ImageState.Loading -> Box(
            modifier = modifier.background(MaterialTheme.colorScheme.surfaceVariant),
            contentAlignment = Alignment.Center,
        ) {
            CircularProgressIndicator(Modifier.size(24.dp))
        }

        ImageState.Error -> ImagePlaceholder(modifier)
    }
}

@Composable
private fun ImagePlaceholder(modifier: Modifier) {
    Box(
        modifier = modifier.background(MaterialTheme.colorScheme.surfaceVariant),
        contentAlignment = Alignment.Center,
    ) {
        Icon(painterResource(R.drawable.image_broken_variant), contentDescription = null)
    }
}
