package io.github.universalprogressions.nexus.spike

import io.github.universalprogressions.nexus.common.tag.DanbooruTagCsv
import io.github.universalprogressions.nexus.common.tag.TagCategory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 用**真实的 Danbooru tag 导出**跑一遍解析器。
 *
 * 合成 fixture 测不到真实数据的怪癖，这个测试的作用是：
 *  1. 确认 12.7 万行全部解析成功、没有静默丢行；
 *  2. 量一下解析耗时，判断能不能在首次启动时同步跑；
 *  3. 抽查几条已知记录。
 */
class RealCsvSmokeTest {

    /**
     * 测试的工作目录取决于 Gradle 怎么跑（模块目录或仓库根），
     * 所以向上找几层而不是写死相对路径。
     */
    private val csv: File = run {
        // CSV 不再打包进 APK，只作为构建期输入放在仓库根。
        // 测试工作目录可能是模块目录或仓库根，所以向上找几层。
        val candidates = listOf(
            "danbooru-2026-10-22.csv",
            "../danbooru-2026-10-22.csv",
            "../../danbooru-2026-10-22.csv",
            "../../../danbooru-2026-10-22.csv",
        )
        candidates.map { File(it) }.firstOrNull { it.exists() }
            ?: File(candidates.first())
    }

    @Test
    fun `parses the shipped csv without losing rows`() {
        assertTrue("CSV asset not found at ${csv.absolutePath}", csv.exists())

        val skipped = mutableListOf<String>()
        val parser = DanbooruTagCsv { n, line, _ -> skipped += "$n:$line" }

        val started = System.currentTimeMillis()
        var count = 0
        var withAliases = 0
        var aliasTotal = 0

        csv.bufferedReader().use { reader ->
            parser.parse(reader).forEach { tag ->
                count++
                if (tag.aliases.isNotEmpty()) {
                    withAliases++
                    aliasTotal += tag.aliases.size
                }
            }
        }

        val elapsed = System.currentTimeMillis() - started
        val summary = "parsed $count tags ($withAliases with aliases, $aliasTotal aliases) " +
            "in ${elapsed}ms, skipped=${skipped.size}"

        // 写进一个必然失败的消息里也看不到，所以直接断言到临时文件，
        // 需要时用 read_file 读。
        File("build/real-csv-timing.txt").apply { parentFile.mkdirs() }
            .writeText(summary)

        // 源文件共 126,884 行，每行都应解析成功（含 15 行带引号转义的 tag 名）
        assertEquals("every row in the source file must be parsed", 126_884, count)
        assertTrue(
            "${skipped.size} rows were skipped; first few: " +
                skipped.take(10).joinToString(" | "),
            skipped.isEmpty(),
        )
        // 实测：126,884 个 tag 里约 21.7% 有别名（27,575 个）。
        // 区间只用于捕捉数量级写错，不是精确回归。
        assertTrue(
            "expected ~27k tags with aliases, got $withAliases of $count",
            withAliases in 20_000..35_000,
        )
        assertTrue(
            "$summary — parsing should be fast enough for first-launch import",
            elapsed < 10_000,
        )
    }

    @Test
    fun `spot checks known tags`() {
        assertTrue("CSV asset not found at ${csv.absolutePath}", csv.exists())

        val wanted = setOf("1girl", "highres", "solo")
        val found = mutableMapOf<String, io.github.universalprogressions.nexus.common.tag.DanbooruTag>()

        csv.bufferedReader().use { reader ->
            DanbooruTagCsv().parse(reader).forEach { tag ->
                if (tag.name in wanted) found[tag.name] = tag
            }
        }

        assertEquals(3, found.size)
        assertEquals(TagCategory.General, found["1girl"]?.category)
        assertEquals(8_570_570L, found["1girl"]?.postCount)
        assertTrue(found["1girl"]?.aliases?.contains("sole_female") == true)
        assertEquals(TagCategory.Meta, found["highres"]?.category)

        // 引号转义的 tag 名：'"don't_say_""lazy"""' → don't_say_"lazy"
        val weird = mutableListOf<String>()
        csv.bufferedReader().use { reader ->
            DanbooruTagCsv().parse(reader).forEach { t ->
                if (t.name.contains('"')) weird += t.name
            }
        }
        assertTrue("expected some tag names containing quotes", weird.isNotEmpty())
        assertTrue(
            "escaped quotes must be unescaped, got: ${weird.take(3)}",
            weird.any { it == "don't_say_\"lazy\"" },
        )
    }
}
