// Danbooru 标签/alias/来源映射和作者资料的同步服务。
//
// 不依赖 Android：数据库用 SQLDelight，网络用 gallerydl 的 DanbooruClient，
// 因而可以在 JVM 上用 MockWebServer + 内存 SQLite 做完整测试。
plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.serialization)
}

kotlin {
    jvmToolchain(17)
}

dependencies {
    implementation(project(":core:common"))
    implementation(project(":core:model"))
    implementation(project(":core:database"))
    implementation(project(":core:gallerydl"))
    implementation(libs.kotlinx.coroutines.core)
    implementation(libs.kotlinx.serialization.json)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.sqldelight.sqlite.driver)
    testImplementation(libs.okhttp)
    testImplementation(libs.okhttp.mockwebserver)
}
