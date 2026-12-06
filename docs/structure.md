# 工程结构（Android Multi-Module）

> 状态：v1 · 2026-10-31

## 目标

- 用 **Gradle multi-module** 对应 Go workspace 的「多个独立单元」；
- 模块边界就是依赖方向：feature 不互相依赖，core 不依赖 feature；
- 先 8–10 个模块，不要为了「看起来干净」拆成 30 个。

## 仓库布局

> **Gradle 根 = 仓库根**（扁平布局）。旧 Go 仓库的 `core/`、`gallerydl/`、`cmd/nexus/` 不迁移。

```
Nexus/                        ← Gradle 根（仓库根）
  settings.gradle.kts         ← 相当于 go.work 的 use()
  build.gradle.kts
  gradle/libs.versions.toml   ← 版本集中管理
  app/                        ← Application、MainActivity、导航、DI 装配
  core/
    common/                   ← Result、错误、协程调度器、工具（纯 Kotlin）
    model/                    ← Asset/Tag/Work/Collection（纯 Kotlin）
    database/                 ← SQLDelight schema、DAO、迁移
    storage/                  ← 存储抽象、扫描、文件操作
    hashing/                  ← SHA-256、并行哈希
    network/                  ← Danbooru/gallerydl、BT 客户端
    ui/                       ← 设计系统、通用组件
  feature/
    library/                  ← 网格、搜索
    tags/                     ← 标签管理、审核
    works/                    ← 作品/集合
    download/                 ← URL 队列、下载进度
    settings/                 ← 权限、库根、备份
    player/                   ← Media3 播放
  service/                    ← 前台服务、WorkManager、BT 进程托管
  core/bt/                    ← BT 的 Kotlin 客户端 + jniLibs（独立模块）
  bt/                         ← Go 源码（独立 module，不在 Gradle 里）
    go.mod
    cmd/nexus-bt/
    internal/torrent/
  repos/                      ← vendored 上游源码（git subtree，只读参考，不参与构建）
    gallery-dl/               ← 见 AGENTS.md「Vendored Repositories」
  docs/                       ← 设计文档
  AGENTS.md                   ← 给编码 agent 的入口：约定 + vendored 仓库的使用方式
  LICENSE                     ← AGPL-3.0 全文（GNU Affero，v3.0-or-later）
  NOTICE                      ← 本仓库许可声明 + 第三方署名（gallery-dl GPL-2.0 / nhentai MIT）
```

> 备选（暂不采用）：若以后要加桌面端/服务端代码，再引入 `android/` 子目录把 Gradle 根下沉；
> 在那之前保持扁平，避免空目录和多余路径跳转。

## 依赖方向

```
app ──▶ feature:* ──▶ core:database / storage / network / model / common / ui
app ──▶ service ──▶ core:bt / storage / database
core:* ──▶ core:model / core:common
feature:* 之间不互相依赖
```

- `core:model`、`core:common` 是**纯 Kotlin**（不依赖 Android），方便测试；
- `core:database` 只暴露 repository，feature 不直接碰 DAO；
- `service` 是唯一持有 BT 进程生命周期的模块；
- `app` 只做装配，不写业务。

## 与 Go workspace 的对应

| Go | Gradle |
|---|---|
| `go.work` 的 `use` | `settings.gradle.kts` 的 `include` |
| `go.mod` | 每个模块的 `build.gradle.kts` |
| `import` 路径 | `implementation(project(":core:database"))` |
| 统一依赖版本 | `gradle/libs.versions.toml` |

## Go BT sidecar

```
bt/
  go.mod                       module github.com/UniversalProgressions/nexus/bt
  cmd/nexus-bt/main.go         HTTP server
  internal/torrent/            anacrolix + 零拷贝 storage
```

- Kotlin 侧 `core:bt` 是客户端：`POST /torrents`、`GET /torrents`、`DELETE`、`GET /events`；
- Gradle 任务调 `go build` 输出到 `core/bt/src/main/jniLibs/arm64-v8a/libnexus-bt.so`；
- `GOOS=android GOARCH=arm64 CGO_ENABLED=0`，**不需要 NDK**；
- Kotlin 前台服务从 `nativeLibraryDir` 启动它。

## 起步模块（按顺序加）

1. `app`
2. `core:common`、`core:model`
3. `core:database`、`core:storage`、`core:hashing`
4. `core:network`、`core:bt`
5. `feature:library`、`feature:settings`
6. `service`
7. 其余 feature 按需加

## 不要做的事

- 不要一上来做 `build-logic` convention plugin；先让模块能跑，再抽；
- 不要让 feature 直接依赖 DAO/HTTP；
- 不要把 Go BT 源码塞进 Gradle 模块的 `src/`；
- 不要为了「多模块」把 model 拆成十个包。
