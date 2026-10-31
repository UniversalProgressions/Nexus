// 纯 Kotlin（JVM）模块：导入与扫描的编排层。
//
// 两个职责：
// - GalleryImporter：文件夹 + 旁车 → asset / work / tagging（用户主动触发）
// - LibraryScanner：遍历库根 → 发现新增 / 变更 / 缺失（自动或手动触发）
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
