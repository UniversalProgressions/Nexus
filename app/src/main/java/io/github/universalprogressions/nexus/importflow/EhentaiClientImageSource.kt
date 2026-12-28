package io.github.universalprogressions.nexus.importflow

import io.github.universalprogressions.nexus.ehentai.EhentaiClient
import io.github.universalprogressions.nexus.ehentai.EhentaiPage
import io.github.universalprogressions.nexus.ehentai.EhentaiPageImage
import io.github.universalprogressions.nexus.importer.EhentaiImageSource
import java.io.File
import java.io.IOException

/** EhentaiClient 的页面解析 + 图片流下载实现。 */
class EhentaiClientImageSource(private val client: EhentaiClient) : EhentaiImageSource {
    override suspend fun resolvePageImage(page: EhentaiPage): EhentaiPageImage =
        client.fetchPageImage(page)

    override suspend fun downloadImage(url: String, destination: File) {
        client.openImage(url).use { response ->
            if (!response.isSuccessful) throw IOException("HTTP ${response.code}")
            val body = response.body ?: throw IOException("empty response body")
            destination.outputStream().use { output ->
                body.byteStream().use { input -> input.copyTo(output) }
            }
        }
    }
}
