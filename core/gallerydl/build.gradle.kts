// 纯 Kotlin（JVM）模块：不依赖 Android SDK，便于快速单测。
// 需要联网时由上层注入 OkHttp 实例，本模块只依赖标准接口，方便替换和测试。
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

// `LiveTreeSmokeTest` 真的访问 danbooru.donmai.us（树遍历 + 1 秒节流）。
// 它不在默认 `test` 里，否则网络一抖整个构建就红；需要时单独跑：
//
//     ./gradlew :core:gallerydl:networkTest
tasks.named<Test>("test") {
    filter { excludeTestsMatching("*LiveTreeSmokeTest*") }
}

tasks.register<Test>("networkTest") {
    group = "verification"
    description = "联网树遍历冒烟测试（真实访问 danbooru；无改动时自动跳过）"

    testClassesDirs = sourceSets["test"].output.classesDirs
    classpath = sourceSets["test"].runtimeClasspath
    filter { includeTestsMatching("*LiveTreeSmokeTest*") }

    shouldRunAfter(tasks.named("test"))
}
