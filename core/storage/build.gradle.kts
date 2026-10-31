// 纯 Kotlin（JVM）模块：文件系统层。
// 设计见 docs/spec/core-storage.md —— 本模块只回答「磁盘上有什么」和「把文件挪走」，
// 不含任何业务知识（不知道 asset / location / 什么算媒体）。
plugins {
    alias(libs.plugins.kotlin.jvm)
}

kotlin {
    jvmToolchain(17)
}

dependencies {
    api(project(":core:common"))
    implementation(libs.kotlinx.coroutines.core)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
}
