# Android 设计与决策

> 状态：2026-10-31 · **当前只做 Android（AOSP）**
> 本文档是 Android 实现的设计基线，可独立带走；旧 Go 仓库只作行为参考，迁移完成后删除。
> 相关：[实施交接](handoff.md) · [需求清单](requirements.md) · [平台](platform.md) · [存储](storage.md) · [运行时](runtime.md) · [工程结构](structure.md) · [UI 与工具链](ui.md) · [决策](decisions.md) · [待定](open-questions.md)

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
| minSdk | **30（Android 11）**；target/compile 最新 |
| 包名 | `io.github.universalprogressions.nexus` |
| 分发 | GitHub Releases 为主；F-Droid 可选；不上 Google Play |
| BT | Go `anacrolix/torrent` + 零拷贝；长期做种（`specialUse`）；Wi-Fi + 充电 |
| 备份 | 内容寻址 + manifest；协议后定；默认归档不镜像删除 |
| URL 入口 | Share sheet / `ACTION_VIEW`；剪贴板兜底；**不做应用内 WebView** |

## 文档

| 文档 | 内容 |
|---|---|
| [handoff.md](handoff.md) | 在别处开始：新工作区、bootstrap、里程碑、测试、风险 |
| [requirements.md](requirements.md) | ⚠️ **历史文档**：英文需求清单 + Wails 可行性评估（Wails 未采用）。其中 M2「WebView UI」、M7「本地 HTTP API」**已被 ADR-AND-019 / ADR-AND-003 推翻**，仅 M1、M3–M6、M8–M12 的验收项仍有参考价值 |
| [platform.md](platform.md) | 平台范围、鸿蒙、桌面角色、F-Droid |
| [storage.md](storage.md) | 全文件访问、共享/专有目录、移动语义、卸载与重建；**布局细则见 [spec/storage-layout.md](spec/storage-layout.md)** |
| [runtime.md](runtime.md) | Kotlin 核心 + Go BT sidecar、前台服务、任务恢复、错误契约 |
| [structure.md](structure.md) | Gradle multi-module 布局（**Gradle 根 = 仓库根**）、依赖方向、Go BT 打包 |
| [database.md](database.md) | SQLDelight vs Room、schema 约定、迁移与测试 |
| [spec/](spec/README.md) | 宏观规格：数据模型、打标、搜索、导入（不写 DDL） |
| [ui.md](ui.md) | Compose、Flutter/WebView 取舍、minSdk、包名、工具链 |
| [decisions.md](decisions.md) | Android 侧 ADR |
| [open-questions.md](open-questions.md) | 还没定的事 |
