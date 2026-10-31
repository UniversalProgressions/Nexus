// 纯 Kotlin（JVM）模块：领域模型。
// 只有数据类与不变量检查，没有 IO、没有 Android、没有 SQL。
// 依赖方向：core:common ← core:model ← core:database / core:storage / feature:*
plugins {
    alias(libs.plugins.kotlin.jvm)
}

kotlin {
    jvmToolchain(17)
}

dependencies {
    api(project(":core:common"))

    testImplementation(libs.junit)
}
