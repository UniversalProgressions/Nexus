// Pixiv 单 artwork 的网页 Ajax 客户端与规范化模型。
//
// 不依赖 Android / WebView：Cookie 由上层提供，模块只负责 URL 解析、HTTP 请求、
// 字段规范化、页序和 original 地址；这样可以使用 MockWebServer 做 JVM 测试。
plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.serialization)
}

kotlin {
    jvmToolchain(17)
}

dependencies {
    implementation(libs.kotlinx.coroutines.core)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.okhttp)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.okhttp.mockwebserver)
}
