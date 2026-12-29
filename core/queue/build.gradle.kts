// 统一下载任务的纯 Kotlin 模型与私有 JSON 持久化。
//
// 不依赖 Android 或任何站点客户端：前台服务、来源执行器和 UI 都依赖这里，
// 任务状态机可以在 JVM 上直接测试。
plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.serialization)
}

kotlin {
    jvmToolchain(17)
}

dependencies {
    implementation(libs.kotlinx.serialization.json)

    testImplementation(libs.junit)
}
