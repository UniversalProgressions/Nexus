// 纯 Kotlin（JVM）模块：SQLDelight schema 与生成的 Queries 接口。
//
// 为什么单独一个模块：
// - SQLDelight 的 driver 分 JVM（单测用）和 Android（运行时装用）两种，
//   schema 本身与 driver 无关，放这里可以被两边共用；
// - 生成的代码不依赖 Android SDK，所以 JVM 单测能直接跑真实 schema。
//
// 本模块**不含** repository 实现 —— 那些在 :core:database。
//
// 另外提供 `generateVocabularyDb` 任务：构建期把 schema + 内置词表预编译成
// 一个 .db 文件，让 App 首次启动只需拷贝而不是导入 16 万条语句。
plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.sqldelight)
}

kotlin {
    jvmToolchain(17)
}

sqldelight {
    databases {
        create("NexusDb") {
            packageName.set("io.github.universalprogressions.nexus.sqlite")
            deriveSchemaFromMigrations.set(false)
            verifyMigrations.set(true)
        }
    }
}

dependencies {
    api(libs.sqldelight.coroutines)

    // 生成器需要：JDBC driver 建库、core:common 解析 CSV、core:model 算 ID。
    // 用 api 而不是 implementation：JavaExec 的 runtimeClasspath 要能看见这些类型，
    // 否则生成器的 main 函数编译不过（同模块内的 main 看不到 implementation 依赖的传递类型时
    // 会在 IDE 里报 unresolved，尽管 Gradle 本身能解析）。
    api(project(":core:common"))
    api(project(":core:model"))
    api(libs.sqldelight.sqlite.driver)
}

/**
 * 把 schema + Danbooru 词表预编译成一个 SQLite 文件。
 *
 * 产物：`app/src/main/assets/nexus-preset.db`
 *
 * ## 为什么用预构建而不是启动时导入
 *
 * 真机实测：启动时导入 12.7 万 tag 需要 44 秒（SQL 24s + 解析 14s + fsync 6s）。
 * 预构建后首次启动只需拷贝一个文件，耗时降到百毫秒级。
 *
 * ## 为什么不挂到 classes 上
 *
 * JavaExec 需要 `runtimeClasspath`，而 `runtimeClasspath` 来自 `classes` ——
 * 挂到 `classes` 上会形成循环依赖。所以这个任务**不自动触发**，
 * 而由 `:app` 的 `preBuild` 显式依赖它（见 app/build.gradle.kts）。
 *
 * 手动运行：`./gradlew :core:sqlite:generateVocabularyDb`
 */
val generateVocabularyDb = tasks.register<JavaExec>("generateVocabularyDb") {
    group = "sqldelight"
    description = "Generate the preset SQLite database bundled in the APK"

    val csvFile = rootProject.layout.projectDirectory.file("danbooru-2026-10-22.csv")
    val outputFile = rootProject.layout.projectDirectory.file("app/src/main/assets/nexus-preset.db")

    inputs.file(csvFile)
    inputs.files(fileTree("src/main/sqldelight") { include("**/*.sq", "**/*.sqm") })
    outputs.file(outputFile)

    dependsOn("classes")
    classpath = sourceSets["main"].runtimeClasspath
    mainClass.set("io.github.universalprogressions.nexus.sqlite.tools.VocabularyDbGeneratorKt")

    args(
        csvFile.asFile.absolutePath,
        outputFile.asFile.absolutePath,
        "2026-10-22",
    )
}
