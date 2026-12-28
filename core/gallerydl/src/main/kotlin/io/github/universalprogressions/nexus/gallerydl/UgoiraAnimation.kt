package io.github.universalprogressions.nexus.gallerydl

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * Danbooru ugoira zip 里的 `animation.json`。
 *
 * 文件形如：
 *
 * ```json
 * {
 *   "frames": [
 *     { "file": "000000.jpg", "delay": 400, "md5": "…" },
 *     { "file": "000001.jpg", "delay": 250 },
 *     { "file": "000002.jpg", "delay": 110 }
 *   ]
 * }
 * ```
 *
 * `delay` 的单位是**毫秒**，并且每帧可以不同 —— 这正是 sample webm
 * 那个回退方案丢掉的信息（webm 把它编码进时间轴，看起来对，但拿不到）。
 *
 * 解析失败返回 `null` 而不是空列表：调用方需要能区分「解析不出来」
 * 与「一帧都没有」，两者都会退回「按文件名顺序、固定延时」的兜底，
 * 但兜底时至少要有一个明确的判断点。
 *
 * 行为依据：`repos/gallery-dl/gallery_dl/extractor/danbooru.py` 里
 * `_ugoira_frames()` 取 API 的 `Ugoira:FrameDelays`。我们不额外发一次
 * `media_metadata` 请求，直接读 zip 自带的 manifest —— 内容等价，且离线可用。
 */
object UgoiraAnimation {

    /** manifest 缺失 / 某帧没给延时时用的兜底值，约 10fps。 */
    const val DEFAULT_DELAY_MILLIS = 100

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    /**
     * 解析 `animation.json` 的内容。
     *
     * @return 帧列表；文本为空、格式不对、或没有任何有效帧时返回 `null`。
     */
    fun parse(text: String): List<UgoiraFrame>? {
        val manifest = runCatching {
            json.decodeFromString<Manifest>(text)
        }.getOrNull() ?: return null

        val frames = manifest.frames.mapNotNull { entry ->
            val file = entry.file.trim()
            if (file.isEmpty()) null else UgoiraFrame(file, entry.delay.coerceAtLeast(0))
        }

        return frames.ifEmpty { null }
    }

    @Serializable
    private data class Manifest(
        val frames: List<Entry> = emptyList(),
    )

    /** `delay` 缺失时给 0，由调用方兜底成 [DEFAULT_DELAY_MILLIS]。 */
    @Serializable
    private data class Entry(
        val file: String = "",
        val delay: Int = 0,
    )
}

/**
 * ugoira 的一帧。
 *
 * @param file zip 内的文件名（相对 `animation.json` 所在目录），如 `000000.jpg`。
 * @param delayMillis 该帧显示多久（毫秒）；0 表示 manifest 没给，
 *   调用方用 [UgoiraAnimation.DEFAULT_DELAY_MILLIS] 兜底。
 */
data class UgoiraFrame(
    val file: String,
    val delayMillis: Int,
)
