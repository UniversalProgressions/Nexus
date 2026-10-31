// 纯 Kotlin（JVM）模块：把「一个文件夹 + 一份旁车」变成库里的 asset / work / tagging。
//
// 依赖方向：importer → storage / hashing / database / model / nhentai
// 它是一层**编排**，本身不做 IO 细节，也不碰 UI。
plugins {
    alias(libs.plugins.kotlin.jvm)
}

kotlin {
    jvmToolchain(17)
}

dependencies {
    api(project(":core:model"))
    api(project(":core:common"))
    implementation(project(":core:storage"))
    implementation(project(":core:hashing"))
    implementation(project(":core:database"))
    implementation(project(":core:nhentai"))

    implementation(libs.kotlinx.coroutines.core)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.sqldelight.sqlite.driver)
}
