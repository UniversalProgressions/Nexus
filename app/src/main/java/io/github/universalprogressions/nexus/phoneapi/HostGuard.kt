package io.github.universalprogressions.nexus.phoneapi

/**
 * Host header 只允许本机名称。
 *
 * 浏览器跨源可来自任意 origin（CORS 由 Ktor CORS 插件开放），但请求目标的
 * Host 只能是 localhost 或 127.0.0.1（允许带任意端口），防止 DNS rebinding /
 * 非本机地址访问。
 */
internal fun isAllowedHostHeader(hostHeader: String?): Boolean {
    if (hostHeader.isNullOrBlank()) return false
    val raw = hostHeader.trim().lowercase()
    val host = if (raw.startsWith("[")) {
        raw.substringAfter("[", "").substringBefore("]")
    } else {
        raw.substringBefore(":")
    }
    return host == "localhost" || host == "127.0.0.1"
}
