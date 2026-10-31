// 纯 Kotlin（JVM）模块：内容哈希。
//
// ADR-AND-014：SHA-256 + 1 MiB 缓冲 + 协程并行，不引入 BLAKE3 native。
// Android 上 MessageDigest 走 ARMv8 SHA2 硬件指令，瓶颈通常是 FUSE I/O 而不是算法本身。
plugins {
    alias(libs.plugins.kotlin.jvm)
}

kotlin {
    jvmToolchain(17)
}

dependencies {
    api(project(":core:model"))
    implementation(libs.kotlinx.coroutines.core)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
}
