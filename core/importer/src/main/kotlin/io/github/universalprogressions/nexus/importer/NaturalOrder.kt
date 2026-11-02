package io.github.universalprogressions.nexus.importer

import io.github.universalprogressions.nexus.common.NaturalOrder
import java.io.File

/**
 * 文件名自然排序 —— 顺序推导的唯一规则。
 *
 * **实现已下沉到 `core:common` 的 [NaturalOrder]**：`core:database`
 * 读 work 成员时也要用同一套规则，而 database 不能依赖 importer。
 *
 * 这里保留一个别名，是为了让包内既有代码（`GalleryImporter` /
 * `LibraryOrganizer`）与测试不用改导入语句，同时明确「只有一份实现」。
 *
 * 规则见 `docs/spec/storage-layout.md` §4.4：
 * 取文件名第一段数字做数值比较，所以 `2.jpg` < `10.jpg` < `100.jpg`。
 */
val NATURAL_ORDER: Comparator<File> get() = NaturalOrder.ByFile

/** 取文件名里第一段数字。没有则返回 null。 */
internal fun leadingNumber(name: String): Long? = NaturalOrder.leadingNumber(name)
