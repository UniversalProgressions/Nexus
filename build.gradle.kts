// Top-level build file where you can add configuration options common to all sub-projects/modules.
//
// 关于插件声明方式：Kotlin DSL 里 `libs.plugins.kotlin.jvm` 会和内建的 `jvm`
// 访问器冲突，所以 JVM/serialization 插件用全限定坐标声明。
buildscript {
    configurations.classpath {
        resolutionStrategy {
            // Gradle 9.6 内嵌 Kotlin 把 org.jetbrains:annotations 钉在 13.0，
            // 而 AGP 9.5 需要 23.0.0 —— 不抬这个就解析不出 classpath。
            // 23.0.0 对 13.0 向后兼容，只是多了些注解。
            force("org.jetbrains:annotations:23.0.0")
        }
    }
}

plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.kotlin.compose) apply false
    id("org.jetbrains.kotlin.jvm") version "2.2.10" apply false
    id("org.jetbrains.kotlin.plugin.serialization") version "2.2.10" apply false
    alias(libs.plugins.sqldelight) apply false
}
