// SQLDelight spike（临时模块，验证完即可删除）
// 目的：按 ADR-AND-021 的要求，验证 SQLDelight 能否承接 data-model.md 需要的
// 四类 SQLite 特性：WITHOUT ROWID / 部分索引 / 视图 / BLOB 主键 + 复杂搜索查询。
plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.sqldelight)
}

kotlin {
    jvmToolchain(17)
}

sqldelight {
    databases {
        create("SpikeDb") {
            packageName.set("io.github.universalprogressions.nexus.spike.db")
        }
    }
}

dependencies {
    implementation(libs.sqldelight.sqlite.driver)
    // 真实 CSV 的解析验证要复用 core:common 里的解析器
    testImplementation(project(":core:common"))
    testImplementation(libs.junit)
}
