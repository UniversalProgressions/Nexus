package io.github.universalprogressions.nexus.collect

import io.github.universalprogressions.nexus.common.LinkAnalysis
import io.github.universalprogressions.nexus.importer.LinkAnalyzer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * 钉住两件事：
 *
 * 1. 站点表里的 `id` 和 `LinkAnalyzer` 认出来的站点名是同一个东西；
 * 2. 卡片上的「可采集 / 仅浏览」跟识别器的能力判断一致。
 *
 * 这两条一旦漂移，界面上就会出现「标着可采集、点进去却导不了」这种最难查的错。
 */
class CollectSitesTest {

    /** 每个站点一个「一定属于它」的探测链接。新加站点时在这里补。 */
    private val probes = mapOf(
        "danbooru" to "https://danbooru.donmai.us/posts/1",
        "nhentai" to "https://nhentai.net/g/1",
        "pixiv" to "https://www.pixiv.net/artworks/1",
    )

    @Test
    fun `站点 id 与识别器一致，可采集标记与能力一致`() {
        CollectSites.all.forEach { site ->
            // JUnit 的 fail() 返回 Unit 而不是 Nothing，不能写成 `?: fail(...)`
            val probe = probes[site.id]
            if (probe == null) {
                fail("站点 ${site.id} 缺少探测链接，请在测试里补上")
                return@forEach
            }

            when (val analysis = LinkAnalyzer.analyze(probe)) {
                is LinkAnalysis.Supported -> {
                    assertEquals(site.id, analysis.site)
                    assertTrue("${site.id} 标了不可采集，但识别器说能导入", site.importable)
                }

                is LinkAnalysis.RecognizedButUnavailable -> {
                    assertEquals(site.id, analysis.site)
                    assertFalse("${site.id} 标了可采集，但识别器说导不了", site.importable)
                }

                is LinkAnalysis.Unrecognized -> fail("站点 ${site.id} 的探测链接没被识别出来")
            }
        }
    }

    @Test
    fun `主页地址是 https 且和 host 对齐`() {
        CollectSites.all.forEach { site ->
            assertTrue("${site.id} 的 homeUrl 必须是 https", site.homeUrl.startsWith("https://"))
            assertTrue(
                "${site.id} 的 homeUrl 应该落在 host=${site.host} 上",
                site.homeUrl.removePrefix("https://").substringBefore('/') == site.host,
            )
        }
    }
}
