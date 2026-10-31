# AGENTS.md

Nexus 是一个 Android 原生应用：**手机上的完整媒体库节点**（扫描 / 哈希 / 打标 / 搜索 / 下载 / 做种全部在手机上）。
当前只做 Android（AOSP），minSdk 30，包名 `io.github.universalprogressions.nexus`。

设计文档在 [`docs/`](docs/README.md)。**动手写代码前先读 [`docs/README.md`](docs/README.md) 的「已定决策」表**，
它是所有实现选择的权威来源；具体行为规格在 [`docs/spec/`](docs/spec/README.md)。

---

## Vendored Repositories

本项目通过 `git subtree` 把外部仓库 vendor 在 [`repos/`](repos/) 下。

- **把 vendored 仓库当作只读参考材料**，不是应用代码。
- 写相关功能时，**优先参考 `repos/` 里的真实实现**，不要靠猜测或网络搜索。
- **不要编辑 `repos/` 下的任何文件**，除非明确被要求。
- **不要从 `repos/` import 任何东西**，它也不参与 Gradle 构建。应用代码只依赖正常的 Gradle 依赖。

### 更新 vendored 仓库

```bash
git subtree pull --prefix=repos/gallery-dl https://github.com/mikf/gallery-dl.git master --squash
```

### `repos/gallery-dl`

[gallery-dl](https://github.com/mikf/gallery-dl) 的 Python 源码（GPL-2.0），本项目的**行为参考**。
我们的 Kotlin 复刻版在 [`core/gallerydl/`](core/gallerydl/)。

**写 Danbooru / 提取器相关代码时，先读这些位置：**

| 位置 | 内容 |
|---|---|
| `repos/gallery-dl/gallery_dl/extractor/danbooru.py` | 本项目当前唯一在实现的站点 |
| `repos/gallery-dl/gallery_dl/extractor/common.py` | 提取器基类：`items()` / `images` / `metadata` 的契约 |
| `repos/gallery-dl/gallery_dl/extractor/` | 其他站点的实现，未来按需参考 |
| `repos/gallery-dl/test/` | 上游的行为测试，可当规格用 |

> ⚠️ 上游是 GPL-2.0 的 Python 代码，我们是**独立实现的 Kotlin 复刻版**。
> **不要逐行翻译或复制粘贴上游代码** —— 参考它的*行为*（URL 规则、API 字段、错误处理），
> 用 Kotlin 的惯用写法重新表达。署名声明见 [`NOTICE`](NOTICE)。

---

## 工程约定

### 模块结构

```
app/                 ← 装配：Application、MainActivity、导航、DI
core/*               ← 纯 Kotlin 优先，可单测
feature/*            ← UI 功能，互不依赖
service/             ← 前台服务、WorkManager、BT 进程托管
bt/                  ← Go BT sidecar（独立 module，不在 Gradle 里）
spike/               ← 临时验证模块（当前：sqldelight），不发布
repos/               ← vendored 参考源码，不参与构建
docs/                ← 设计文档
```

依赖方向：`app → feature:* → core:*`，`app → service → core:*`。
**`feature:*` 之间不互相依赖；`core:*` 不依赖 `feature:*`。**

### 一些硬性约束

- `core/model`、`core/common` 是**纯 Kotlin**，不依赖 Android SDK（方便 JVM 单测）。
- 数据库只用 **SQLDelight**，不用 Room（见 ADR-AND-021）。`.sq` 是权威 schema。
- UI 只用 **Compose**，不用 XML 布局；不做应用内 WebView（ADR-AND-019）。
- 哈希用 Kotlin `MessageDigest` 的 SHA-256（ADR-AND-014）。
- 版本集中在 `gradle/libs.versions.toml`，**不要随手升级 AGP / Kotlin / Compose**。

---

## 构建与验证

```bash
./gradlew :app:assembleDebug          # 构建
./gradlew test                        # JVM 单测
./gradlew :core:gallerydl:test        # 单模块单测
```

改动后至少跑一遍对应的单测；UI 改动用真机或 `render_compose_preview` 验证。
