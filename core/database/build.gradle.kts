// 纯 Kotlin（JVM）模块：repository 实现。
//
// 关键设计：**不依赖任何 SQLDelight driver**。
// 只依赖 :core:sqlite 生成的 Queries 接口（接口本身与 driver 无关），
// driver 由调用方在使用时构造：
//   - 单测：JdbcSqliteDriver（见本模块 test）
//   - Android：AndroidSqliteDriver（在 :app 装配）
//
// 这样 repository 能在 JVM 上跑真实 SQLite，不需要设备。
plugins {
    alias(libs.plugins.kotlin.jvm)
}

kotlin {
    jvmToolchain(17)
}

dependencies {
    api(project(":core:model"))
    api(project(":core:sqlite"))

    implementation(libs.kotlinx.coroutines.core)
    implementation(libs.kotlinx.serialization.json)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    // 仅测试期需要具体 driver
    testImplementation(libs.sqldelight.sqlite.driver)
}
