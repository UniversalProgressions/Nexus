# Android 设计与决策

> 状态：2026-12-29 · **当前只做 Android（AOSP）**
> 本文档是 Android 实现的设计基线，可独立带走；旧 Go 仓库只作行为参考，迁移完成后删除。
> 先看：[当前功能总览](features.md) · [待办](todo.md)
> 相关：[实施交接](handoff.md) · [需求清单（历史）](requirements.md) · [平台](platform.md) · [设备与硬件](device.md) · [桌面工具（旧草案）](desktop-tool.md) · [存储](storage.md) · [运行时](runtime.md) · [工程结构](structure.md) · [UI 与工具链](ui.md) · [决策](decisions.md) · [待定](open-questions.md)

## 一句话

**手机是完整节点**：库、扫描、打标、搜索、下载、做种都在手机上；桌面只做可选的备份/管理，不是 hub，也不是第二套库。

## 已定决策（速查）

| 主题 | 决定 |
|---|---|
| 平台 | Android（AOSP）唯一目标；HarmonyOS NEXT 不支持；iOS/macOS 不做 |
| 形态 | 手机完整节点；**不做 hub/client、不做多端同步** |
| 存储 | 共享存储真实路径 + `MANAGE_EXTERNAL_STORAGE`，库根默认 `Nexus/` + `.nomedia`；**路径只含 ID**、**路径 + sidecar 为权威，DB 为缓存**（ADR-AND-027 / 023） |
| UI | **Kotlin + Compose**；不用 Flutter，不用 WebView 作为主 UI |
| 核心 | **Kotlin 多模块**（SQLite/扫描/打标/搜索/下载/导入）；Go 只做 **BT sidecar** |
| 后台 | 前台服务 + crash-only 任务队列 + 幂等恢复 |
| 哈希 | Kotlin `MessageDigest` 的 SHA-256（硬件指令）+ 协程并行 |
| minSdk | **31（Android 12）**；target/compile 最新；平台 AVIF 解码 |
| 包名 | `io.github.universalprogressions.nexus` |
| 分发 | GitHub Releases 为主；F-Droid 可选；不上 Google Play |
| BT | Go `anacrolix/torrent` + 零拷贝；长期做种（`specialUse`）；Wi-Fi + 充电 |
| 备份 | 内容寻址 + manifest；协议后定；默认归档不镜像删除 |
| URL 入口 | Share sheet / `ACTION_VIEW`；剪贴板兜底；**不做应用内 WebView** |
| Danbooru 关系树 | 查看器左右按 **DFS 先序**切换；库页面**一棵树一张虚拟系列卡**；搜索用草稿+应用；支持添加时间/根 Post ID 排序（ADR-AND-031 / 034 / 035） |
| 收藏 | 保存的是 Danbooru 查询；首次全量、之后 `updated_at` 增量、失败重试、只读全量核对；`favorites/<uuid>/{meta.json,note.md}`，详见 [spec/favorites.md](spec/favorites.md) |
| 作者补充 / Pixiv | 以 Danbooru artist 为中心，Pixiv 作品作为独立 Work 补充；首期单帖、WebView 登录、网页 Ajax；作者实体、标签映射、数据库重设和统一下载队列一并改造。**Phase 0–5 完成，Phase 6 待开始**（ADR-AND-039，详见 [spec/artist-supplement.md](spec/artist-supplement.md)） |
| Work / Pool | 单图 Work、有序 Pool、来源层/用户层分离；来源域 Asset 身份互不去重，local 只做本地哈希去重；用户 Pool 只存数据库+备份；详见 [spec/work-pool.md](spec/work-pool.md)（2027-01-01 开始实施） |
| PC 查询/导出 | 手机只读 HTTP API（Ktor 3.3.x CIO + OpenAPI，仅 `127.0.0.1:8720`）；PC 经 `adb forward` 访问，不复制 catalog/SQLite；「存储」页实验开关；已实现 tags/suggest、library/query、asset content、thumbnail 等，详见 [phone-api.md](../../nexus-companion/docs/phone-api.md) |

## 文档

| 文档 | 内容 |
|---|---|
| [features.md](features.md) | **当前功能总览**：现在能做什么、入口、设计原则与未做事项 |
| [spec/favorites.md](spec/favorites.md) | **收藏 / Danbooru 账号 / 增量同步 / 全量核对 / 收藏备份** 的设计与理由 |
| [spec/artist-supplement.md](spec/artist-supplement.md) | **Danbooru 作者中心与 Pixiv 补充采集**：作者、单作品下载/更新、sidecar v3、数据库重建、标签、统一队列与作者中心（Phase 0–5 完成，Phase 6 训练导出暂缓） |
| [spec/work-pool.md](spec/work-pool.md) | **Work / Pool / Asset 重构规格**：单图 Work、有序 Pool、来源/用户层、sidecar v4、用户数据备份、迁移映射和验收夹具 |
| [handoff.md](handoff.md) | 2026-10-31 的实施交接：早期 bootstrap、里程碑、测试策略（历史参考） |
| [requirements.md](requirements.md) | ⚠️ **历史文档**：英文需求清单 + Wails 可行性评估（Wails 未采用）。其中 M2「WebView UI」、M7「本地 HTTP API」**已被 ADR-AND-019 / ADR-AND-003 推翻**，仅 M1、M3–M6、M8–M12 的验收项仍有参考价值 |
| [platform.md](platform.md) | 平台范围、鸿蒙、桌面角色、F-Droid |
| [device.md](device.md) | **参考机实测能力**：Redmi Note 13 Pro 5G / 骁龙 7s Gen 2 的 CPU、GPU、NPU、DSP、编解码、显示；**NNAPI 不可用**及端侧 AI 的可用路径 |
| [desktop-tool.md](desktop-tool.md) | 旧桌面工具方向：手机 GUI + PC 计算服务（adb reverse）；**已暂停，仅历史记录** | ⏸ 暂停 |
| [todo.md](todo.md) | **当前待办**：只放未完成/暂停/候补事项（2026-12-22 清理） |
| [todo-archive-2026-12-21.md](todo-archive-2026-12-21.md) | **历史工作台归档**：清理前的完整实现/真机验证记录，非当前待办 |
| [storage.md](storage.md) | 全文件访问、共享/专有目录、移动语义、卸载与重建；**布局细则见 [spec/storage-layout.md](spec/storage-layout.md)** |
| [runtime.md](runtime.md) | Kotlin 核心 + Go BT sidecar、前台服务、任务恢复、错误契约 |
| [structure.md](structure.md) | Gradle multi-module 布局（**Gradle 根 = 仓库根**）、依赖方向、Go BT 打包 |
| [database.md](database.md) | SQLDelight vs Room、schema 约定、迁移与测试 |
| [spec/](spec/README.md) | 宏观规格：数据模型、打标、搜索、导入（不写 DDL） |
| [ui.md](ui.md) | Compose、Flutter/WebView 取舍、minSdk、包名、工具链 |
| [decisions.md](decisions.md) | Android 侧 ADR |
| [open-questions.md](open-questions.md) | 2026-10-31 的旧待定记录（部分已答；当前待办看 todo.md） |
| [ui-test-map.md](ui-test-map.md) | UI 行为规则 ↔ 现有自动化测试对照（含 L3/真机缺口） |
