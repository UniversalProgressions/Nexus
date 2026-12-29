pluginManagement {
    repositories {
        // 阿里云镜像放前面：国内网络下显著更快。
        // 顺序有意义 —— Gradle 按声明顺序解析，命中即停止。
        maven("https://maven.aliyun.com/repository/gradle-plugin")
        maven("https://maven.aliyun.com/repository/public")
        maven("https://maven.aliyun.com/repository/google")

        // 官方仓库保留作兜底：镜像同步有延迟，新版本可能还没上去。
        google {
            content {
                includeGroupByRegex("com\\.android.*")
                includeGroupByRegex("com\\.google.*")
                includeGroupByRegex("androidx.*")
            }
        }
        mavenCentral()
        gradlePluginPortal()
    }
    // Gradle 内嵌 Kotlin 会把 org.jetbrains:annotations 钉在 13.0，
    // 而 AGP 9.5 依赖 23.0.0。加上 SQLDelight 插件后这个 classpath 冲突
    // 会让 configure 直接失败。显式抬到 23.0.0（向后兼容，只是注解更多）。
    resolutionStrategy {
        eachPlugin {
            if (requested.id.id.startsWith("app.cash.sqldelight")) {
                useModule("app.cash.sqldelight:gradle-plugin:2.4.1")
            }
        }
    }
}
plugins {
    id("org.gradle.toolchains.foojay-resolver-convention") version "1.0.0"
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        maven("https://maven.aliyun.com/repository/public")
        maven("https://maven.aliyun.com/repository/google")

        // 兜底：镜像可能滞后或缺失个别 artifact
        google()
        mavenCentral()
    }
}

rootProject.name = "Nexus"
include(":app")

// core:* —— 纯 Kotlin 优先，不依赖 feature
// 依赖方向：core:common ← core:* ← feature:* ← app
include(":core:common")
include(":core:model")
include(":core:sqlite")
include(":core:database")
include(":core:storage")
include(":core:hashing")
include(":core:gallerydl")
include(":core:nhentai")
include(":core:ehentai")
include(":core:importer")
include(":core:queue")
include(":core:metadata")
include(":core:pixiv")

// spike —— 临时验证模块，确认 core:database 的 schema 落地后删除
include(":spike:sqldelight")
