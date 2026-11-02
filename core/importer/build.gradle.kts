// 纯 Kotlin（JVM）模块：导入与扫描的编排层。
//
// 四个职责：
// - GalleryImporter：文件夹 + 旁车 → asset / work / tagging（用户主动触发，就地索引）
// - DanbooruTreeImporter：把一棵 parent/child 树写进 DB（一张图一个 work）
// - LibraryWriter：把 work **托管**写入 Nexus 布局（copy-first + sidecar），见 storage-layout.md
// - LibraryScanner：遍历库根 → 发现新增 / 变更 / 缺失（自动或手动触发）
//
// 依赖方向：importer → storage / hashing / database / model / nhentai / gallerydl
// 它是一层**编排**，本身不做 IO 细节，也不碰 UI。
plugins {
    alias(libs.plugins.kotlin.jvm)
    // 托管 sidecar（.nexus.json）是 JSON，与 nhentai 旁车同理
    alias(libs.plugins.kotlin.serialization)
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
    implementation(project(":core:gallerydl"))

    implementation(libs.kotlinx.coroutines.core)
    implementation(libs.kotlinx.serialization.json)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.sqldelight.sqlite.driver)
    // 端到端测试要构造 DanbooruClient 的真实 OkHttp 实例。
    // gallerydl 把 okhttp 声明为 implementation（不传递），所以这里显式声明。
    testImplementation(libs.okhttp)
}
