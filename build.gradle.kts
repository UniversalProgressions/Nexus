// Top-level build file where you can add configuration options common to all sub-projects/modules.
// 这里用全限定坐标而不是 `alias(libs.plugins.x)`：Kotlin DSL 里 `libs.plugins.kotlin.jvm`
// 会和内建的 `jvm` 访问器冲突，`apply false` 声明用字符串 id + version 最稳。
plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.kotlin.compose) apply false
    id("org.jetbrains.kotlin.jvm") version "2.2.10" apply false
    id("org.jetbrains.kotlin.plugin.serialization") version "2.2.10" apply false
}
