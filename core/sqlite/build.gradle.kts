// 纯 Kotlin（JVM）模块：只有 SQLDelight schema 与生成的 Queries 接口。
//
// 为什么单独一个模块：
// - SQLDelight 的 driver 分 JVM（scalar 单测用）和 Android（运行时装用）两种，
//   schema 本身与 driver 无关，放这里可以被两边共用；
// - 生成的代码不依赖 Android SDK，所以 JVM 单测能直接跑真实 schema。
//
// 本模块**不含** repository 实现 —— 那些在 :core:database。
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
            // 迁移用 .sqm，禁止破坏性迁移（docs/database.md §5）
            deriveSchemaFromMigrations.set(false)
            verifyMigrations.set(true)
        }
    }
}

dependencies {
    api(libs.sqldelight.coroutines)
}
