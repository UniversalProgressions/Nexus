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
    implementation(project(":core:ehentai"))
    implementation(project(":core:gallerydl"))
    implementation(project(":core:pixiv"))

    implementation(libs.kotlinx.coroutines.core)
    implementation(libs.kotlinx.serialization.json)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.sqldelight.sqlite.driver)
    // 端到端测试要构造 DanbooruClient 的真实 OkHttp 实例。
    // gallerydl 把 okhttp 声明为 implementation（不传递），所以这里显式声明。
    testImplementation(libs.okhttp)
}

// ─────────────────────────────────────────────────────────────────────────────
// 联网测试与单元测试分开
//
// `DanbooruEndToEndTest` 真的访问 danbooru.donmai.us：拉整棵树（多次 API 调用）
// + 逐张下载图片，客户端还有 1 秒节流 —— 实测一次约 50 秒。
//
// 把它留在默认 `test` 里有两个问题：
//   1. 每次改代码都要多等一分钟，严重拖慢反馈；
//   2. 依赖外网和某个特定帖子存在，网络一抖整条构建就红。
//
// 单元测试必须**快且确定**，所以默认排掉它。需要时单独跑：
//
//     ./gradlew :core:importer:networkTest
//
// 它有独立的脏检查：模块及其依赖没变时 Gradle 直接判 UP-TO-DATE，零耗时；
// 只有改过 gallerydl / importer 这类**相关代码**才会真的重跑 —— 正是想要的时机。
// 想强制重跑加 `--rerun-tasks`。
// ─────────────────────────────────────────────────────────────────────────────

tasks.named<Test>("test") {
    filter { excludeTestsMatching("*DanbooruEndToEndTest*") }
}

tasks.register<Test>("networkTest") {
    group = "verification"
    description = "联网端到端测试（真实访问 danbooru，约 1 分钟；无改动时自动跳过）"

    // 与 `test` 共用同一批编译产物，只是筛出不同的用例
    testClassesDirs = sourceSets["test"].output.classesDirs
    classpath = sourceSets["test"].runtimeClasspath
    filter { includeTestsMatching("*DanbooruEndToEndTest*") }

    shouldRunAfter(tasks.named("test"))
}
