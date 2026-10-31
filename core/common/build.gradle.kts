// 纯 Kotlin（JVM）模块：全项目共享的基础类型与工具。
// 不依赖 Android SDK，也不依赖任何其他 core 模块 —— 它是最底层。
plugins {
    alias(libs.plugins.kotlin.jvm)
}

kotlin {
    jvmToolchain(17)
}

dependencies {
    testImplementation(libs.junit)
}
