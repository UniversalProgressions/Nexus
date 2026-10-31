// 纯 Kotlin（JVM）模块：nhentai API 客户端。
//
// 行为参考 https://github.com/DiamondMiner88/nhentai （MIT），
// 用 Kotlin 独立重写，不逐行翻译。署名见仓库根 NOTICE。
//
// 当前只实现「按 ID / URL 取单个 gallery 的元数据」——
// 搜索、随机、评论、FlareSolverr 代理都**未实现**（按需再加）。
plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.serialization)
}

kotlin {
    jvmToolchain(17)
}

dependencies {
    api(project(":core:common"))
    api(project(":core:model"))
    implementation(libs.kotlinx.coroutines.core)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.okhttp)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.okhttp.mockwebserver)
}
