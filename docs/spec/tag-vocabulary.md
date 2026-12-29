# 标签词表（Danbooru 导入）

> 状态：v1 · 2026-10-31 · 实测数据 + 导入策略
> 相关：[tagging.md](tagging.md) · [search.md](search.md) · [data-model.md](data-model.md)
>
> **2026-12-29 后续：** 新设计计划增加在线标签/Wiki `other_names` 映射、Danbooru
> tag id、alias 状态和后台词表更新；见 [artist-supplement.md](artist-supplement.md)。
> 本页仍描述当前随 APK 预编译的静态词表。

## 1. 数据来源

Danbooru 官方每日导出，Hugging Face 上有镜像。文件无表头，每行 4 列：

```
1girl,0,8570570,"sole_female,1girls"
^     ^ ^        ^
名称  分类 帖子数  别名（RFC 4180 引号，可空）
```

| 列 | 用途 | 我们存不存 |
|---|---|---|
| 1 名称 | tag 当前名 | ✅ |
| 2 分类 | general/artist/copyright/character/meta | ✅ |
| 3 帖子数 | 排序、补全建议排序 | ✅ |
| 4 别名 | 旧名解析 | ✅ |

## 2. 实测数据画像（2026-10-22 导出）

| 指标 | 值 |
|---|---|
| 文件大小 | 3.4 MB |
| 行数 / tag 数 | **126,884** |
| 有别名的 tag | **27,575**（21.7%） |
| 别名条目总数 | ~13,000+ |
| tag 名平均长度 | 14.8 字符 |
| 最长 tag 名 | 118 字符 |
| 解析耗时（JVM） | ~100 ms |
| **全量导入耗时（JVM + 内存 SQLite）** | **~6.7 s** |
| 导入后 DB 体积（含索引） | ~22 MB |

### 为什么是 6.7 秒而不是 100 毫秒

100 ms 只是 **CSV 解析**。真正花时间的是落库：12.7 万次 INSERT +
3.5 万次别名写入，共约 16 万条语句。

已做的一步优化：不再「先 SELECT 查重、再决定 INSERT 还是 UPDATE」，
改为 `INSERT OR IGNORE` + `changes()` 判断（省掉 12.7 万次额外查询，
8.2 s → 6.7 s）。

**结论：6.7 秒不能放主线程。** 首次启动需后台线程 + 进度提示。
曾考虑但未采用的方案：

- 预构建 SQLite 文件打包（最快，但 schema 变更时要重新生成，且与迁移策略耦合）；
- 只导入前 N 万热门 tag（会让冷门 tag 无法解析，违背“词表是搜索基础”）。

## 3. CSV 格式陷阱

### 3.1 引号不止在第 4 列

早期实现假设「只有别名字段可能带引号」，结果 126,884 行里**漏了 15 行**。

真实数据里 tag 名本身可能含双引号，整行按 RFC 4180 用 `""` 转义：

```
"don't_say_""lazy""",3,1104,don't_say_lazy
```

解析后名称是 `don't_say_"lazy"`（去掉外层引号，`""` 还原成 `"`）。

**结论：必须实现完整的字段扫描器**，不能「切前三列 + 剥第四列引号」。
实现见 `core/common/.../DanbooruTagCsv.kt` 的 `splitCsvLine`。

### 3.2 其他容错

- 第 4 列可能不存在（整行只有 3 列）；
- 引号可能没闭合 → 宽容地吃到行尾，不丢行；
- 别名可能等于 tag 名 → 过滤掉；
- 重复别名 → 去重；
- 未知分类码（如 2，历史 style 分类）→ 保留为 `Unknown`，不丢行；
- 坏行 → 跳过并通过回调上报，**不静默丢弃**。

## 4. 打包与导入

### 4.1 打包

**CSV 不随 APK 发布**，只作为**构建期输入**放在仓库根（如 `danbooru-2026-10-22.csv`）。

随 APK 发布的是构建期生成好的 **预编译 SQLite 库**
`app/src/main/assets/nexus-preset.db`（13 MB，**不压缩**）。

> `noCompress += "db"` 是必需的：被压缩的 asset 无法 `openFd()`
> （实测报 `FileNotFoundException: ... it is probably compressed`），
> 而且解压 13 MB 纯属浪费 CPU。

更新词表：拿新 CSV 替换仓库根的文件，重新构建即可（任务会检测输入变化）。

### 4.2 为什么预编译而不是启动时导入

启动时导入 12.7 万 tag 的真机实测数据：

| 阶段 | 耗时 |
|---|---|
| CSV 解析 | 2.4 s |
| 生成 ID（旧实现）| 14 s |
| SQL 写入 | 24 s |
| 提交（含 fsync） | 6 s |
| **合计** | **44–66 s** |

预编译后首次启动只需把文件从 assets 拷到私有目录：**实测 25–80 ms**。

500 倍以上的差距，所以运行时**不再保留 CSV 导入器** ——
`TagVocabularyImporter` 已删除，词表变更完全在构建期完成。

### 4.3 为什么必须内置

DB 损坏时 ADR-AND-017 要求「重建」：重扫文件能恢复 asset/location，
但恢复不了 **tag 词表**——而词表是搜索的基础。没有内置的预编译库，
重建后用户只能看到空标签列表。

同理，离线首次安装也必须能工作。

### 4.4 安装时机

- **首次启动**：`nexus.db` 不存在 → 从 assets 拷贝预编译库；
- **已存在** → **什么都不做**。用户库里已经有自己的 asset / tagging 数据，
  **绝不能因为 APK 升级就覆盖它**；
- 拷贝写 `.part` 再改名，中途被杀不会留下半个库；
- 实现见 `core:database` 的 `PresetDatabase`。

### 4.5 构建期生成器

`./gradlew :core:sqlite:generateVocabularyDb`

- 输入：仓库根的 CSV + `src/main/sqldelight/**/*.sq`；
- 输出：`app/src/main/assets/nexus-preset.db`；
- 由 `:app` 的 `preBuild` 自动触发（不能挂在 `classes` 上 —— JavaExec 需要
  `runtimeClasspath`，而它来自 `classes`，会形成循环依赖）；
- 实测：12.7 万 tag + 3.5 万别名，**6.7 秒**，13 MB；
- 产物包含完整 schema、填满的 `tag` / `tag_alias`、`meta.tag_vocabulary_version`，
  **不含任何 `asset` / `tagging`**（那是用户数据）。

### 4.6 预编译库内的 upsert 规则（构建期）

- tag 用 `INSERT OR IGNORE`，**不能用 `INSERT OR REPLACE`** ——
  后者先 DELETE 再 INSERT，外键 cascade 会连带删掉引用该 tag 的 `tagging` 行；
- 别名可以直接 REPLACE（没有东西引用它）；
- SQLDelight 2.4.1 **不支持 `ON CONFLICT ... DO UPDATE`**（与 `BLOB(16)` 一样是
  生成期语法错），upsert 必须拆成两条语句。

## 5. 与 `tagging` 的关系

**词表（`tag` / `tag_alias`）和断言（`tagging`）是两回事：**

| | 词表 | 断言 |
|---|---|---|
| 表 | `tag`, `tag_alias` | `tagging` |
| 含义 | 「世界上有哪些标签」 | 「这张图有哪些标签」 |
| 来源 | 内置 CSV | Danbooru API / 手动 / 旁车 |
| 重建 | 从 CSV 恢复 | **会丢**（ADR-017） |

内置 CSV 只提供词表，不提供任何图片的标签断言。

## 6. 待定

- 是否需要在内置 CSV 之外支持**用户自定义标签**（已在 `tagging.md` 里预留 `source=local`）；
- 词表更新策略：跟随 APK 版本，还是允许从网络增量更新（见 `open-questions.md`）。
