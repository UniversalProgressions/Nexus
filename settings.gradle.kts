pluginManagement {
    repositories {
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
        google()
        mavenCentral()
    }
}

rootProject.name = "Nexus"
include(":app")

// core:* —— 纯 Kotlin 优先，不依赖 feature
// 依赖方向：core:common ← core:* ← feature:* ← app
include(":core:common")
include(":core:storage")
include(":core:gallerydl")

// spike —— 临时验证模块，验证完删除
include(":spike:sqldelight")
