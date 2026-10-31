# 实施交接（在别处开始）

> 状态：2026-10-31 · 本文档是 Android 实现的设计基线，可独立带走。
> 旧 Go 代码只作行为参考，**不迁移、不双维护**；迁移完成后旧工作区可整体删除。

## 工作区布局

**Gradle 根就是这个仓库的根目录**（扁平布局），不再外套一层 `android/`。
理由：Android Studio 的默认打开单元、CI 的 `./gradlew` 工作目录、`docs/` 的相对链接都指向仓库根，
多一层 `android/` 只会让这三者都要多跳一级。

```
Nexus/                       ← Gradle 根（就是本仓库根）
  settings.gradle.kts
  build.gradle.kts
  gradle/libs.versions.toml
  app/                       ← Application、MainActivity、导航、DI 装配
  core/{common,model,database,storage,hashing,network,ui}/
  feature/{library,tags,works,download,settings,player}/
  service/
  core/bt/                   ← Kotlin 客户端 + jniLibs
  bt/                        ← Go sidecar（独立 module，不在 Gradle 里）
    go.mod
    cmd/nexus-bt/
    internal/torrent/
  docs/                      ← 设计文档（本套文档）
```

旧仓库的 `core/`、`gallerydl/`、`cmd/nexus/` 不进入本仓库。

## Bootstrap

1. Android Studio 新建 **Empty Compose Activity**：
   - Project：`Nexus`
   - Package：`io.github.universalprogressions.nexus`（与现有工程一致；命名空间可用，但**不要求有真实域名**）
   - Language：Kotlin
   - Minimum SDK：**API 30（Android 11）**
2. 改成 multi-module：`app` + `core:*` + `feature:*` + `service` + `core:bt`。
3. 加 `gradle/libs.versions.toml`，固定 AGP/Kotlin/Compose/Media3/SQLDelight 版本。
4. 加 Go BT 构建任务：`GOOS=android GOARCH=arm64 CGO_ENABLED=0 go build -buildmode=pie -o core/bt/src/main/jniLibs/arm64-v8a/libnexus-bt.so ./cmd/nexus-bt`。
5. Manifest：`MANAGE_EXTERNAL_STORAGE`、`POST_NOTIFICATIONS`、`FOREGROUND_SERVICE` + `specialUse` 类型 + `PROPERTY_SPECIAL_USE_FGS_SUBTYPE`、`WAKE_LOCK`、`RECEIVE_BOOT_COMPLETED`、`REQUEST_INSTALL_PACKAGES`、`extractNativeLibs=true`、`hasFragileUserData=true`。

## 里程碑

| 里程碑 | 交付 | 验收 |
|---|---|---|
| **M0 骨架** | app 可装；Compose 首页；权限引导；前台服务空壳 | 真机启动，全文件权限可开/可检测 |
| **M1 存储 + 扫描** | SQLDelight schema；storage 抽象；扫描/哈希/去重/location | 1 万文件首扫；重扫不哈希；移动/重命名可跟踪 |
| **M2 打标 + 搜索** | 手动打标、审核、AND/NOT、works/collections | 打标后 `find` 命中；作品归并；标签合并 |
| **M3 下载 + 导入** | Kotlin Danbooru 客户端；旁车导入；external_ref | 一条 Danbooru URL：下载→入库→可搜 |
| **M4 BT sidecar** | Go BT 进程；下载/做种；零拷贝 | 手机添加 torrent；Wi-Fi 下做种；重启恢复 |
| **M5 后台 + 恢复** | FGS 类型、Doze、boot、WorkManager、job 队列 | `am kill` 后任务恢复；重启后服务恢复 |
| **M6 备份** | manifest + 内容寻址对象；备份协议后定；DB 重建/可选导出 | 备份→卸载→重装→恢复→重扫 |
| **M7 打磨 + 分发** | 播放器、分享、F-Droid 元数据 | 真机全流程；F-Droid 构建 |

## 数据层

- 宏观模型见 [spec/data-model.md](spec/data-model.md)；**不预先固定 DDL**，实现时按 SQLDelight 写；
- 保留：`WITHOUT ROWID`、部分索引、视图、`tagging` 多态等 SQLite 特性；
- `asset` 内容 hash、`asset_location` 路径、`work` DAG、`collection` 成员模型；
- 旧 Go 测试如果保留副本，可作行为参考；否则以文档为准。

## 测试策略

- `core:*` 纯 Kotlin 单测（JVM），不依赖 Android；
- `core:database` 用内存 SQLite 测 schema/查询；
- `core:storage` 用临时目录测扫描/移动/缺失去重；
- 真机 instrumentation 只覆盖：权限、前台服务、MediaStore、分享 Intent、BT 进程；
- 每个里程碑至少一条「杀进程/重启」恢复测试。

## 风险

- Kotlin 重写 SQL/扫描语义漂移 → 以 spec 文档为规格；旧测试若保留副本可参考；
- FGS 类型/Android 15 `dataSync` 限制 → 长期任务用 `specialUse`；`dataSync` 只做短任务；处理 `onTimeout`；
- Go BT 进程生命周期 → 前台服务 + 看门狗；
- 全文件权限被拒/被收回 → 私有库 + SAF 回退；
- 模块拆太细 → 先 8–10 个，按需加。
