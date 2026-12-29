plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
}

android {
    namespace = "io.github.universalprogressions.nexus"
    compileSdk {
        version = release(37)
    }

    defaultConfig {
        applicationId = "io.github.universalprogressions.nexus"
    minSdk = 31
        targetSdk = 37
        versionCode = 1
        versionName = "1.0"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    buildTypes {
        release {
            optimization {
                enable = true
                packageScope = setOf("androidx.**", "kotlin.**", "kotlinx.**")
            }
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
    buildFeatures {
        compose = true
    }
    testOptions {
        unitTests {
            // Compose Preview 和 Robolectric 都需要编译后的 Android 资源
            // 来解析 layout XML 与 theme 属性。关掉会导致
            // `generateDebugComposePreviewRunfiles` 任务创建失败。
            isIncludeAndroidResources = true
        }
    }
    androidResources {
        // SQLite 文件不能被 APK 压缩：
        // 1. 压缩后 `assets.openFd()` 拿不到文件描述符（已实测报 FileNotFoundException）；
        // 2. 即使能读也要先解压，13 MB 的库纯属浪费 CPU。
        // 这个文件已经是紧凑的二进制，ZIP 对它的压缩收益也不大。
        noCompress += "db"
    }
    packaging {
        resources {
            // OpenAPI 插件的 swagger-parser 依赖链带进了多个相同许可证文件。
            pickFirsts += listOf(
                "META-INF/ASL-2.0.txt",
                "META-INF/LGPL-3.0.txt",
                "META-INF/LICENSE",
                "META-INF/LICENSE.md",
                "META-INF/LICENSE.txt",
                "META-INF/MANIFEST.MF",
                "META-INF/NOTICE",
                "META-INF/NOTICE.md",
                "META-INF/NOTICE.txt",
                "META-INF/DEPENDENCIES",
                "draftv3/schema",
                "draftv4/schema",
            )
        }
    }
}

// 构建前确保预编译词表库是最新的。
//
// 不能挂在 :core:sqlite 的 classes 上（JavaExec 需要 runtimeClasspath，
// 而 runtimeClasspath 依赖 classes，会形成循环）。所以从消费端（:app）反向依赖它。
tasks.matching { it.name == "preBuild" }.configureEach {
    dependsOn(":core:sqlite:generateVocabularyDb")
}

dependencies {
    // core:* —— 领域逻辑，纯 Kotlin
    implementation(project(":core:common"))
    implementation(project(":core:model"))
    implementation(project(":core:hashing"))
    implementation(project(":core:sqlite"))
    implementation(project(":core:database"))
    implementation(project(":core:nhentai"))
    implementation(project(":core:ehentai"))
    implementation(project(":core:importer"))
    implementation(project(":core:storage"))
    // Danbooru 关系树拉取：导入页需要 DanbooruClient / DanbooruTreeFetcher
    implementation(project(":core:gallerydl"))
    implementation(project(":core:queue"))
    implementation(project(":core:metadata"))
    implementation(project(":core:pixiv"))
    // Android driver：只在 app 层引入，core:database 保持 driver 无关
    implementation(libs.sqldelight.ad)
    // OkHttp 客户端实例由 app 提供
    implementation(libs.okhttp)
    // 仅本机 127.0.0.1 的只读手机 API（Companion 经 adb forward 访问）。
    implementation(libs.ktor.server.core)
    implementation(libs.ktor.server.cio)
    implementation(libs.ktor.server.cors)
    implementation(libs.ktor.server.content.negotiation)
    implementation(libs.ktor.serialization.kotlinx.json)
    implementation(libs.ktor.openapi)
    implementation(libs.schema.kenerator.core)
    implementation(libs.schema.kenerator.reflection)
    implementation(libs.schema.kenerator.serialization)
    implementation(libs.schema.kenerator.swagger)

    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material.icons.extended)
    implementation(libs.markdown.renderer)
    implementation(libs.markdown.renderer.m3)
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.media3.exoplayer)
    implementation(libs.media3.ui)
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    // 内存 SQLite：让 LibraryViewModel 的测试跑真实 repository，而不是 fake 掉数据库逻辑
    testImplementation(libs.sqldelight.sqlite.driver)
    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation(libs.androidx.compose.ui.test.junit4)
    androidTestImplementation(libs.androidx.espresso.core)
    androidTestImplementation(libs.androidx.junit)
    debugImplementation(libs.androidx.compose.ui.test.manifest)
    debugImplementation(libs.androidx.compose.ui.tooling)
}

configurations.all {
    // swagger-parser 2.1.x 同时带旧 javax.validation:validation-api:1.1.0 与
    // jakarta.validation-api:2.0.2（后者仍使用 javax.validation 包名），
    // 两者包含完全相同的类。只保留 Jakarta 2.x 的实现。
    exclude(group = "javax.validation", module = "validation-api")
}
