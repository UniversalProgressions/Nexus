package io.github.universalprogressions.nexus.importflow

import io.github.universalprogressions.nexus.importer.NhentaiPageFetcher
import io.github.universalprogressions.nexus.nhentai.NhentaiClient
import java.io.File
import java.io.IOException

/** NhentaiClient 的流式页面下载实现。 */
class NhentaiClientPageFetcher(private val client: NhentaiClient) : NhentaiPageFetcher {
    override suspend fun fetch(url: String, destination: File) {
        client.openImage(url).use { response ->
            if (!response.isSuccessful) throw IOException("HTTP ${response.code}")
            val body = response.body ?: throw IOException("empty response body")
            destination.outputStream().use { output ->
                body.byteStream().use { input -> input.copyTo(output) }
            }
        }
    }
}
