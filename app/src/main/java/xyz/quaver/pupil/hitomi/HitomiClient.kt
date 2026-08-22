/*
 *    Copyright 2019 tom5079
 *
 *    Licensed under the Apache License, Version 2.0 (the "License");
 *    you may not use this file except in compliance with the License.
 *    You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 *    Unless required by applicable law or agreed to in writing, software
 *    distributed under the License is distributed on an "AS IS" BASIS,
 *    WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *    See the License for the specific language governing permissions and
 *    limitations under the License.
 */

package xyz.quaver.pupil.hitomi

import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.plugins.cache.HttpCache
import io.ktor.client.plugins.cache.storage.FileStorage
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.statement.HttpResponse
import io.ktor.client.call.body
import io.ktor.client.statement.bodyAsText
import io.ktor.http.isSuccess
import xyz.quaver.pupil.Pupil
import xyz.quaver.pupil.client
import java.io.File
import java.io.IOException

val hitomiClient: HttpClient by lazy {
    HttpClient(OkHttp) {
        engine { preconfigured = client }

        expectSuccess = false

        install(HttpCache) {
            publicStorage(FileStorage(File(Pupil.instance.cacheDir, "hitomi-http")))
        }
    }
}

private suspend fun request(url: String, range: LongRange? = null): HttpResponse =
    hitomiClient.get(url) {
        range?.let { header("Range", "bytes=${it.first}-${it.last}") }
    }

private fun HttpResponse.orThrow(): HttpResponse =
    also { if (!status.isSuccess()) throw IOException("CODE ${status.value}") }

suspend fun httpGetText(url: String): String = request(url).orThrow().bodyAsText()

suspend fun httpGetBytes(url: String): ByteArray = request(url).orThrow().body<ByteArray>()

suspend fun httpGetRange(url: String, range: LongRange): ByteArray =
    request(url, range).orThrow().body<ByteArray>()
