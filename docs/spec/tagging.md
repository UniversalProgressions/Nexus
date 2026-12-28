# 打标（宏观）

> 状态：v1 · 2026-10-31 · 不写 DDL
> 相关：[data-model.md](data-model.md) · [search.md](search.md) · [ingest.md](ingest.md)

## 三条来源

优先级：**手动 > 溯源（import） > AI**。三者写同一个标签断言模型，用 `source` + `producer` 区分。

| 来源 | 例子 | 成本 | 可靠性 |
|---|---|---|---|
| 手动 | 用户在 App 里点选 | 人力 | 最高 |
| 溯源 | Danbooru API、旁车 JSON、EXIF | 网络/文件 | 高 |
| AI | 本地/远程模型 | 算力 | 视模型，默认 pending |

AI **暂缓实现**，但模型里保留位置：`source=ai`、`producer=模型名+版本`、`review` 默认 `pending`。
模型选型与实测见 [auto-tagging.md](auto-tagging.md)（PixAI Tagger v1.0，2026-12-07 实验）。

## 词表与标签身份

- `tag` 是实体；名字有历史；改名不删旧名；别名指向实体。
- **全局约束**：一个标签只有一个当前名，一个当前名只属于一个标签。
- 多来源同名按**规范化名字**合并；来源是「断言」的属性，不是标签的身份。
- 词表标签 ID 可由名字确定性生成（重建/跨设备稳定）；本地标签用随机 ID。
- 输入解析统一走「当前名 + 活跃别名」的索引；别名解析不到再提示「新标签」。
- 标签分类：general / artist / copyright / character / meta；E-Hentai 的 `artist:`/`parody:`/`character:` 映射到对应分类，原始前缀保留在显示名里。

## 手动打标

- 默认 `accepted`；
- 可以新建标签（`source=local`）；
- 对同名标签：复用已有实体，不新建重复；
- 手动打标可以覆盖同名 AI 预测（source 变 manual，review 变 accepted）；
- 重命名/合并/别名属于「标签治理」，要写 audit。

## 溯源打标

- 每个来源写一条 `external_ref`：site、post、page、url、payload；
- 多页 gallery：page 不同，指向不同 asset；
- 同一张图来自两个站点：一个 asset、多条 ref，标签合并；
- `producer` 记站点名（`danbooru`、`pixiv`、`gallery-dl`…）。

### 冲突与刷新规则

- 手动标签**永远不被导入覆盖或删除**；
- 用户拒绝过的导入标签留**墓碑**（asset + tag + producer = rejected），刷新时跳过；
- 刷新时：
  - 新集合里有的：upsert；
  - 没有的、属于该 producer、且用户没接受过的：删除；
  - 用户接受过的：保留；
- 同一 asset 的多条 ref 合并标签，不重复插入。

### Kotlin 适配器（概念）

```kotlin
interface SourceAdapter {
    fun site(): String
    fun match(url: String): SourceRef?
    suspend fun fetch(ref: SourceRef): SourceMeta
}
```

- `SourceRef(site, postId, page, url)`
- `SourceMeta(tags, title, artist, rating, raw)`
- 失败不阻塞入库；错误进任务队列，可重试；
- 每个站点独立限流、缓存、退避。

### 站点优先级

1. **Danbooru**：公开 API，单帖 JSON，约 1 req/s，UA 必须；
2. **已有旁车 JSON**：零网络，直接导入；
3. Pixiv：cookie + Referer，Cloudflare，限速；
4. E-Hentai：API key/HTML，命名空间。

Android 第一阶段只做 **Danbooru + 旁车 JSON**。

## 旁车导入

- 下载器写「文件 + 同名 JSON」；JSON 不进入 asset 索引，由导入器消费；
- 必填：site、post id、files（name/url）、tags；
- 导入顺序：先确认媒体已入库（按 hash），再写 `external_ref`，再写标签；
- 重复导入幂等：按 `(site, post, page)` 更新 ref，按 hash 找 asset；
- 没有旁车、但有 URL 时，走 `SourceAdapter` 补元数据。

## 审核

- `pending`：AI 或低置信来源，搜索默认不返回；
- `accepted`：搜索可见；
- `rejected`：保留墓碑，防止刷新复活；
- 批量接受/拒绝要逐项返回结果，不因一条失败回滚整批；
- UI 只需展示 code + 标签名 + 来源，不需要模型内部细节。

## 标签治理

- **rename**：同一实体改名；旧名自动变别名；
- **alias**：只做解析，不建实体；源名已是标签则提示用 merge；
- **merge**：迁移标签断言、名字变别名、源标签标记废弃保留；同目标冲突按 manual > import > ai、accepted > pending > rejected；
- **deprecate**：只打标记，不动断言；
- 所有操作写 audit。

## 作用域

- 标签打在 **asset 或 work** 上，不自动继承；
- 作品内的成员可以有自己的标签（页级），但默认在作品层展示；
- 搜索命中成员时归并为作品卡片，见 [search.md](search.md)。
