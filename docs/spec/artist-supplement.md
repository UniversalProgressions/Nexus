# Danbooru 作者中心与 Pixiv 补充采集

> 状态：**Phase 5 已完成，Phase 6 待开始**（2027-01-01）。
> 用户已接受破坏性数据库重建；本文是后续 Pixiv、作者、标签与数据库改造的设计基线。
> 相关：[pixiv.md](pixiv.md)（端点可行性记录）、[multi-source-gallery.md](multi-source-gallery.md)、[storage-layout.md](storage-layout.md)、[tag-vocabulary.md](tag-vocabulary.md)、[ADR-AND-039](../decisions.md)。
>
> 实现前必须读完本页。第 9 节的未定项不能在实现时临时猜；第 10 节是施工顺序；
> 若实现中发现某条已定项必须改变，先更新本页和 ADR，再改代码。

本文修订以下旧约定（仅限本文覆盖的范围）：

- ADR-AND-028 / `storage-layout.md` 的“managed 成员按文件名排序”：页序以
  `work_asset.position` 和 sidecar `files[]` 的数组顺序为准，文件名只供人阅读；
- ADR-AND-038 / `multi-source-gallery.md` 的一层 gallery 目录：改为按内部 Work UUID
  两层分桶；
- ADR-033 / `pixiv.md` 的“暂不实现”和旧 `pixiv/{user_id}/` 布局：Pixiv 进入首期范围，
  使用共享 gallery；
- `tag-vocabulary.md` 的纯静态词表更新模式：新增按需联网解析标签和别名；
- 旧单来源 `work.source_*`、`external_ref` 等兼容结构：数据库重建时不再保留。

## 实现不变量

以下边界不能为了局部实现方便而改变：

- Pixiv Work 与 Danbooru post 不自动匹配、不自动合并；作者关联也不是标签；
- 文件内容的来源与元数据的来源是两个独立维度：
  `file_source_site` 是实际字节来源，`sources[].site` 是 metadata 来源；
- 同一来源内 Asset 身份是 `(file_source_site, sha256)`；**MD5 保留**，用于
  Danbooru 下载前查重；
- 一个 Work 的文件来自同一文件来源；可以有多条 metadata 来源，但不要因此改写
  文件来源身份；
- 页序权威是 `work_asset.position` 和 sidecar `files[]` 的数组顺序；文件名只供人读；
- 一个 Work 只保留不同内容哈希的图片；更新只追加新哈希，**不引入版本/历史元数据，
  不删除旧图片**；
- 文件和 sidecar 是权威，DB 是缓存；手工标签、作者关联和内部 Work UUID 必须在
  sidecar 中可恢复；
- 标签只在来源标签列表里保存一份；canonical 映射是派生的，不写进 sidecar；
- 所有下载入口必须共用一套任务队列/前台服务；第一版不做多作品并发；
- 训练 caption 只用 Danbooru canonical 标签；未映射原始标签、标题和描述不进入；
- 不把 Pixiv 的完整原始 Ajax 响应、文件字节大小、每页像素尺寸写进 sidecar；
  不把 Danbooru 的 SHA 分桶布局强套到 gallery 上。

## 0. 目标

- 以 **Danbooru 作者**为中心组织本地库；
- 把 Pixiv（后续可扩展 Fanbox、Patreon 等）的作品作为该作者的本地补充；
- 为后续 AI 训练提供保留来源、作者、描述和标签的不同内容图片库；
- 不把 Pixiv 作品伪装成 Danbooru post，也不自动把 Pixiv 作品与 Danbooru post 合并。

## 1. 首期范围

- 从 WebView 当前 URL 识别单个 Pixiv artwork，支持 `/artworks/{id}`；
  用户自己登录、浏览，应用读取 WebView Cookie；
- 走网页端点，不用 App API / OAuth；
- 一个 illust = 一个 Work，多页图片作为成员；
- 用户作品列表、收藏、搜索、小说、ugoira 首期不做；ugoira 和小说明确标为不支持；
- 不自动扫描或批量下载某个 Pixiv 作者的全部作品；
- 采集界面以 WebView 为主，不额外实现站点已有功能；
- 不做 Pixiv 到 Danbooru post 的自动匹配，不跨来源自动合并 Work。

## 2. 作者模型

### 2.1 实体

使用 Danbooru artist id 作为作者稳定身份，不使用显示名字做身份：

```text
danbooru_artist
  id            Danbooru artist id
  name
  other_names
  group_name
  is_deleted / is_banned
  fetched_at

danbooru_artist_url
  id
  artist_id
  url
  platform
  normalized account key
  is_active

work_artist
  work_id
  artist_id
  origin        pixiv_user_id / danbooru_tag / manual
  confirmed
  created_at
```

- 作者与作品是多对多；一个组合账号可以关联多个作者，一个作者也可以有多个平台账号；
- `group_name` 目前只作为资料展示，不假设它是另一条 Danbooru artist 记录；
- `other_names`、Pixiv `userName`、`userAccount` 只能作为弱线索，自动关联优先使用
  Danbooru `artist_urls` 中的 Pixiv 数字 `userId`；
- 作者关联与标签无关：Pixiv 作品可以没有 Danbooru canonical 标签，也仍然可以归到作者；
- 作者不会自动变成作品标签，也不自动写入 training caption。

### 2.2 同步与手动重新匹配

- “作者资料同步”只拉取 artist 记录、别名、group_name、社交 URL 和 active 状态；
  不负责扫描或下载该作者的作品；
- 首次把作者加入本地名单时拉取，之后可按需刷新；
- 本地“关注作者”名单的建立入口、是否从现有保存的 artist 查询导入，仍待定；
- 用户先在 Danbooru 网站补上/修改作者平台链接后，可以在库里选中 Pixiv 作品触发
  “重新匹配作者”：
  - 从作品来源元数据取 Pixiv `userId`；
  - 直接查询 `artist_urls.json?search[url]=https://www.pixiv.net/users/{id}`；
  - 有唯一候选时显示并确认，多个候选或无候选则让用户选择/保持未关联；
  - 更新 `work_artist` 和 sidecar 的 `artists[]`，不重新下载图片；
  - 可顺便把确认的作者加入本地关注名单；
  - 不依赖旧的本地作者缓存。

## 3. 元数据与标签

### 3.1 保留的 Pixiv 字段

使用网页 Ajax 的规范化结果，不保存完整原始响应：

- `illustType`、标题；
- 原始描述 HTML、展示用纯文本（纯文本可由 HTML 派生）；
- 标签：原始名、来源提供的英文翻译（可选）；
- 作者：Pixiv `userId`、`userName`、`userAccount`；
- `createDate`、`uploadDate`、`reuploadDate`；
- 宽高、当前 `pageCount`、`xRestrict`、`aiType`；
- 收藏、浏览、评论、点赞数（存档性质，非当前功能必需）。

`illustId` 不重复放进 payload，由 source identity 表达。标签不放 metadata payload，
放在来源级统一标签列表中。

### 3.2 Pixiv 标签到 Danbooru 标签

- 映射直接来自 Danbooru Wiki 页面的 `other_names`，不是 `tags.json` 的
  `tag_aliases`；
- 请求
  `/wiki_pages.json?search[other_names_match]={rawTag}&only=title,other_names,tag`；
  只接受带有效 `tag` 结果的命中；
- 唯一精确匹配时自动映射到该 Danbooru canonical 标签；
- 多个匹配时不自动选择，保留原始标签或让用户选择；
- 没有匹配时保留原始标签，不建立 canonical tag，不参与训练 caption；
- 映射按原始标签缓存，记录抓取时间；旧映射可按新数据重算；
- `description`、标题、未映射的原始标签都不参与训练 caption。

### 3.3 标签改名、别名和合并

- canonical 标签增加 Danbooru tag id 作为外部稳定身份；本地 tag id 在改名时保持不变；
- 同一标签改名时：改 `tag.name`、保留原 id、旧名进入 `tag_alias`，不需要迁移
  tagging；
- 两个标签合并时：除 alias 外还要迁移 `tagging`、来源标签映射和别名目标，
  处理主键/来源冲突；仅加 alias 不够；
- `tag_alias` 保存 Danbooru alias 状态；只有 active 状态参与自动解析，历史
  inactive 记录保留但不自动解析；
- 收藏查询字符串可以保持旧名，通过 Danbooru/本地 alias 解析；分类缓存需要刷新；
- 标签词表更新、映射和 alias 是缓存还是需要持久化，仍待定；数据库重建后若在线
  重新拉取，则应在恢复流程中明确说明。

## 4. 下载、更新和去重

### 4.1 下载

- 元数据：`GET /ajax/illust/{id}`；页面列表：`GET /ajax/illust/{id}/pages`，
  按数组顺序取每页 `urls.original`；
- 图片只接受 original；任何一页没有 original 都失败，不回退到 master/medium；
- 图片请求带 `Referer: https://www.pixiv.net/` 和合适 User-Agent；会话 Cookie
  只在 WebView/需要登录的请求中使用，不写日志、DB 或 sidecar；
- 全局下载任务队列和各来源执行器分离；原收藏同步、Danbooru 导入、nhentai/e-hentai
  直下载、Pixiv 下载统一接入一个前台服务/任务队列；
- 第一版不做多作品并发下载；之前的全局并发默认 2 不再作为当前目标；
  单帖多页仍是同一个任务，页级并发在实现时再定；
- 保留现有通知进度；支持暂停、继续、取消；App 被系统杀死后从持久化队列恢复，
  被用户强制停止后至少下次启动可恢复；
- 每页失败自动重试 3 次；仍失败时任务进入失败态，保留 staging 和已完成页面，
  不创建 Work；手动重试从 staging 续用已完成页面；
- 用户明确取消时才清理 staging；失败清理只允许删除未完成的 `.part`；
- 不预先检查剩余磁盘空间；空间不足时任务停在失败态并保留已完成文件。

### 4.2 作品内容与重复

- Asset 身份是 `(file_source_site, sha256)`；同一 Work 的图片按不同哈希保存；
- 一个 post 内内容完全相同的页面只保留一份；`page_count` 是来源当前页数，和本地
  不同图片数量是两个字段，UI/导出必须区分；
- 不引入历史版本模型：不保存旧时刻的标题、描述、标签、作者关系；
- 更新只补充以前没出现过的图片哈希，不删除已保留的图片；
- 源站删除、私密、作者删号或不可见时，本地文件保留；
- 如果未来必须保留重复页面的出现次数，需要额外页面 occurrence 模型；当前设计不做；
- 训练去重只按内容哈希；视觉近似但字节不同的图片由以后再处理的训练前检查负责。

### 4.3 更新判断

- 更新只由用户手动“检查更新”触发，不做自动轮询；
- 拉取最新 metadata；标题、描述、标签等 metadata 每次都可以更新；
- Pixiv 顶层没有 `updateDate`，`uploadDate` 被 Danbooru Pixiv extractor 和多个社区
  工具当作图片内容最后修改时间；它随图片增删、替换、重排等变化，编辑描述不改变它；
- 保存 `uploadDate`、`reuploadDate`（若存在）和 `pageCount`，用它们做**图片内容**
  的快速锚点：
  - 锚点未变化：只更新 metadata，不下载图片；
  - 锚点变化、缺失或其他不确定性：下载当前全部页面，计算 SHA-256，与 Work 的
    不同哈希集合比较；只补充新哈希，更新锚点；
- 提供“强制完整核对”作为兜底，不把未文档化的 `uploadDate` 语义当作唯一保证；
- 当前响应头没有 ETag / Last-Modified；`/ajax/illust/{id}/pages` 是核对页面内容的
  必要请求；
- 重复页面被折叠时，更新后用哈希集合判断，不使用 `page_count == 本地文件数`。

## 5. 落盘与 sidecar

### 5.1 布局

```text
/Nexus/gallery/<workId[0:2]>/<workId[2:4]>/<workId>/
  .nexus.json
  {illustId}_p0.jpg
  {illustId}_p1.jpg
  ...
```

- `workId` 是内部 Work UUID，不是 Pixiv illustId；
- 现有 gallery 目录迁移到两层桶；nhentai/e-hentai 的现有 Works 也在迁移范围内；
- 原 `/Nexus/pixiv/{user_id}/...` 方案废弃；
- 图片保留原始文件名；更新后内容冲突时使用短哈希后缀；页序由 `work_asset.position`
  和 sidecar 数组顺序决定，不由文件名决定；
- 不使用历史目录；同一 Work 的所有不同图片都是普通成员；
- Danbooru 的一图一 Work 和 SHA 分桶布局保持不变，不套用 gallery 的 Work sidecar；
  数据库层仍统一使用 Work / WorkSource。

### 5.2 共享 Work sidecar v3

```jsonc
{
  "schema": 3,
  "work": { "id": "内部WorkUUID", "title": "…", "kind": "sequence" },
  "file_source_site": "pixiv",
  "files": [
    { "name": "115093123_p0.jpg", "sha256": "…" }
  ],
  "sources": [{
    "site": "pixiv",
    "source_kind": "illust",
    "source_id": "115093123",
    "url": "…",
    "fetched_at": 0,
    "metadata": { /* 来源规范化 payload，带 payload_schema */ },
    "tags": [
      { "raw_name": "狐耳", "raw_category": null, "translated_name": null }
    ]
  }],
  "artists": [
    { "artist_id": 148975, "origin": "pixiv_user_id" }
  ],
  "user_tags": [
    { "name": "fox_ears", "category": "general" }
  ]
}
```

- 内部 `work.id` 写入 sidecar，数据库丢失后保持 Work 身份；
- 顶层旧 `site/work_id/kind/url/fetched_at/artist/tags` 不再使用；来源身份都进
  `sources[]`；
- `files[]` 只保留文件名和 sha256；不再保存文件字节大小、`page`；保留 sha256 用于
  完整性、内容身份和更新比较；
- `file_source_site` 是实际文件字节来源，`sources[].site` 是 metadata 来源；一个 Work
  可以有多个 metadata 来源，但当前约定其成员文件来自同一文件来源；
- `sources[].tags[]` 是来源标签的唯一规范位置；metadata payload 不再另放一份 tags；
  来源 tag 统一保留原始名、原始分类/namespace/type，能提供时保留来源翻译和来源 tag id；
- `canonical` 映射结果不写入 sidecar，由原始标签和映射数据重算；
- `artists[]` 只保留 artist_id 和关联来源，不复制可重新同步的别名/URL；
- 用户手工标签也进 sidecar；否则数据库重建会丢失它们；
- sidecar 的 `user_tags[]` 存 canonical tag 的 `name` 和 `category`，不存本地
  tag id；恢复时按当前词表/alias 解析，必要时创建本地 tag；
- 所有来源 payload 要有自己的 `payload_schema` 版本号，共享层只当不透明 JSON。

### 5.3 来源数据

- 所有来源统一到“共同 source 外层 + 来源 payload + 来源标签”三层；
- nhentai 的 `NhentaiSidecar`、e-hentai 的 `EhentaiGallery`、Pixiv 的
  `pixiv.illust.v1` 都属于来源 payload；旧 payload 没有版本号或把 tags 内嵌在
  payload 中，数据库重建时统一迁移；
- Danbooru 保留现有 `DanbooruPostSidecar` 的特殊磁盘结构（父帖关系、md5、raw 等），
  数据库中的 source 外层仍统一；其来源 payload 同样要有版本号；
- 完整 raw Ajax 只保留在 Danbooru 现有 post sidecar 中；Pixiv 不保存完整 raw。

## 6. 数据库重设计

- 用户接受**破坏性数据库更新**：新版本可以删除旧 DB，从 sidecar/文件重新建立；
  不为旧 schema 保留兼容列和维护多级迁移。
- 数据库是查询缓存，文件和 sidecar 是权威；重建前必须先把当前 DB 中独有的数据
  写入 sidecar（尤其手工标签和内部 Work UUID）。
- 保留 MD5：`asset.md5` 和 Danbooru 的 `post.md5` 是 Danbooru 下载前避免重复的
  必要缓存；查询必须按 `file_source_site` 限定。
- 删除：`external_ref`、`collection`、`collection_member`、`work.ownership`、
  `work.source_site/source_post`、`asset.forgotten_at`、位置表的 `size`、
  `device_id`、`root_id`（当前只有单机、单库根）；`work_source_tag` 重做。
- 保留为缓存/行为字段：`asset.byte_size`、`asset.media_kind`、`asset.indexed_at`、
  `asset_location.mtime_sec/last_seen_run/is_primary/is_missing/kind`、tag 统计等。
- 新表：Danbooru artist、artist URL、Work–artist 关联、来源标签映射缓存；
  现有 tag 增加外部 tag id，alias 增加状态/更新时间。
- `tagging` 仍用于作品/资产上的 canonical 标签断言，区分手工、导入和 AI；
  `tagging_origin` 记录该断言由哪条 `work_source` 的标签映射贡献；手工标签没有
  origin；
- Work 不保存 `primary_source_id`；按 `work_source(created_at, id)` 最早的来源作为
  展示主来源。`Work.title` 是独立显示值，后来附加来源不覆盖它；

### 6.1 目标表轮廓（最终 DDL 在 Phase 0 冻结）

以下是给实施者对照的轮廓，不是最终 SQL：

```text
work
  id, title, kind, layout, folder_path, sidecar_path, created_at

work_source
  work_id, site, source_kind, source_id, url, metadata_json, fetched_at, created_at

work_source_tag
  id BLOB PK, work_source_id, raw_name, raw_category, translated_name,
  source_tag_id（可选）, mapped_tag_id（可空）

asset
  id, file_source_site, content_hash, md5（保留）, byte_size, media_kind, indexed_at

asset_location
  id, asset_id, path, kind, is_primary, is_missing, mtime_sec, last_seen_run

work_asset
  work_id, asset_id, role, position

tag
  id, danbooru_tag_id, name, category, post_count, is_deprecated

tag_alias
  alias, tag_id, status, updated_at

tagging
  target_kind, target_id, tag_id, source, review, created_at

tagging_origin
  target_kind, target_id, tag_id, source, work_source_id
  PRIMARY KEY(target_kind, target_id, tag_id, source, work_source_id)

source_tag_mapping（缓存）
  raw tag/key -> canonical tag id, 解析时间、来源等

danbooru_artist
  id, name, other_names, group_name, is_deleted, is_banned, fetched_at

danbooru_artist_url
  id, artist_id, url, platform, normalized account key, is_active

work_artist
  work_id, artist_id, origin, confirmed, created_at

meta
  数据库/同步元信息
```

`work_source_tag` 使用自己的 BLOB 主键，同一来源下的 raw tag 名唯一。
`source_tag_mapping` 是可丢弃的缓存表，字段在 Phase 3 实现映射服务时再确定。

## 7. 下载队列

- 当前实现中，收藏同步、Danbooru 导入、nhentai/e-hentai 直下载是分开的；
  新设计统一到一个任务队列与一个前台服务，各来源只保留自己的解析/下载/入库执行器；
- 收藏同步作为批量任务类型进入统一队列；Pixiv 不新增第四套队列；
- 当前决定不做多个作品任务同时下载，也不新增“批量并发下载”入口；旧“全局并发默认 2”
  不再作为当前目标；单帖多页首期按页串行；
- 保留现有通知体验；暂停、继续、取消、失败、重试和任务恢复在统一队列里定义；
- 队列和任务的持久化放在 app 私有 JSON 文件中，不新增数据库表；失败/暂停保留
  staging，明确取消才清理 staging；
- 标签同步、作者资料同步和手工打标不是下载任务，但会写同一个 Work；需要按 Work
  串行化写 sidecar/DB，避免并发覆盖。

## 8. 训练数据的已定方向（导出实现延后）

- 训练标签只使用 Danbooru canonical 词汇；任何来源的原始标签只要映射到 canonical
  标签都可以作为候选标签（包括 nhentai/e-hentai）；未映射的原始标签、标题和描述
  不参与 caption；
- 最终是否采用、删除或替换某张图的标签，由用户在 Nexus Companion 的标签审核界面
  逐张检查决定；Android 库保存 canonical 标签和每条标签的来源 provenance；
- 训练只排除 AI 生成作品；R-18、低分辨率、缺标签都允许进入；
- 本地保留的历史图片可以进入训练集；
- 导出时按内容哈希去重，Danbooru 内容优先，其他来源的图片其次；
- 只有训练特定作者风格时按作者切分训练/验证集；
- 导出格式、AI 生成判定字段来源、标签组织和训练前视觉近似重复检查以后再设计；
- 视觉相同但压缩/尺寸不同的图片不靠哈希识别，留给训练前的专用检查。

## 9. 仍未定

- 本地关注作者名单的入口、作者页/筛选、已有 Danbooru 作品的作者回填；
- 多 artist 标签、组合账号的处理；
- 标签完整同步频率、多候选映射的 UI、标签合并的完整事务；
- 统一队列的优先级、页级并发、强制停止/系统杀进程的恢复细节、旧队列迁移；
- 多个操作同时修改同一 Work 的串行化实现；
- 训练导出全部细节，以及 AI 生成判定字段来源。

## 10. 实施顺序

建议的依赖顺序：

```text
Phase 0 → Phase 1 → (Phase 2 ∥ Phase 3) → Phase 4 → Phase 5 → Phase 6
```

不要把 Phase 1 的破坏性数据迁移和 Phase 2 的下载队列重构塞进同一个改动；
每个阶段单独验证，出问题才能定位和回退。

### Phase 0 — 冻结 schema 级决定

- 关闭第 9 节中影响主键/关系的未定项，尤其是：主来源与展示字段、标签的
  `work_source` provenance、手工标签在 sidecar 中的表示、标签 alias 保留策略、
  下载队列的持久化/状态模型、作者关注名单的最小数据模型；
- 冻结目标数据库表/主键/唯一键、source payload 的 schema 名与字段、
  sidecar v3 JSON、旧数据→新结构的转换规则；
- 产出：更新本规格和 ADR；不写业务代码。

2026-12-29 已确认：

- 多来源 Work 以最早加入的 `work_source` 为主；不新增 `primary_source_id`，
  `Work.title` 独立且不被后来来源覆盖；
- 训练标签使用 canonical 词汇，任何来源的原始标签映射到 canonical 后都是候选；
  用户最终在 Nexus Companion 审核；库中保留 `tagging_origin` 的标签来源；
- 在线取得的标签 alias、映射和作者资料是可重新获取的缓存；DB 重建后可联网补拉；
- 手工标签在 sidecar 按 canonical 名称/分类保存；alias 只有 active 参与自动解析；
- 下载队列持久化使用 app 私有 JSON；作者关注名单作为用户数据持久化在受管文件中，
  不新增数据库字段；标签映射缓存表到 Phase 3 再冻结。

### Phase 1 — 新数据层、sidecar v3 与一次性迁移

实施分两段，先做增量基础、再做破坏性切换：

- **1A（2026-12-29 已完成）**：追加新表/列、sidecar v3 的独立读写类与测试；
  完成时运行时仍使用旧的 `work`/`tagging` 和 v2 sidecar，由后续 1B 切换。
- **1B（2026-12-29 完成）**：运行时切到 sidecar v3 和两级 gallery 路径，恢复仍可读 v2；
  旧 DB 导出已接入启动流程；schema v8 已删除旧表/列；真实库副本完成 v4→v8 dry-run。

- 实现新的 SQLDelight schema：删冗余表/列，保留 MD5，加入 artist、tag 外部 id、
  alias 状态、来源标签映射等新表；整改 `work_source_tag`；
- 实现 sidecar v3 读写、旧 v2 读取，以及每个来源 payload 的版本/归属；
- 把 nhentai/e-hentai/Danbooru 的来源结构和 tags 统一到 source 外层；
- 实现一次性迁移：从旧 DB 补出内部 UUID、手工标签和其他不可重建数据，生成完整
  v3 sidecar；把 gallery 目录迁到两层 UUID 桶；
- 按“新库可直接重建”的方式破坏性重置 DB，适配扫描、恢复、导入、删除、搜索和
  Phone API；
- **完成门槛**：在库副本上 dry-run；手工标签和 Work UUID 不丢；现有 nhentai/
  e-hentai/Danbooru 数据能迁移并重建；目录路径正确；DB 丢失后能从 sidecar 重建。

2026-12-29 验证结果：

- 真实库副本（schema v4）迁移到 v8：4795 work、5099 asset/location、5099 work_asset、
  1241 work_edge、4795 work_source、224208 tagging 保持不变；`integrity_check=ok`、
  `foreign_key_check` 为空；139 条来源标签映射全部保留；
- 空库仅凭 v3 sidecar 重建的测试通过，Work UUID、文件顺序、来源标签、手工标签和
  author 关系均保留；
- v7→v8 迁移测试在 `foreign_keys=ON` 下验证不会因重建父表级联删除成员/来源数据。

### Phase 2 — 统一下载任务队列

实施进展（2026-12-29）：

- 新增 `core:queue` 纯 Kotlin 模块：统一 `TaskKind` / `TaskStatus` / `TaskProgress` /
  `TaskError` / `DownloadTask`、队列级与任务级暂停、去重、重试、取消、杀进程后
  Running→Queued 归一；私有 JSON 使用临时文件 + fsync + rename；
- 单个 `DownloadQueueService` 前台服务已接入：任务入队、队列/任务级暂停继续、
  重试、取消、移除、杀进程恢复、统一通知与一个来源执行器注册点；
- 收藏同步已改走统一队列和 `FavoriteSyncTaskExecutor`；旧
  `favorite-sync-queue.json` 在服务启动时迁移，旧 `FavoriteSyncService` 已删除；
- nhentai/e-hentai 直下载也已改走统一队列：确认按钮提交 URL 任务，服务重新拉
  元数据后调用既有下载器；任务使用固定 staging key，下载页先写 `.part` 再改名，
  失败/暂停保留 staging 与已完成页，明确取消时由服务清理；
- Danbooru 导入也已接入：`DanbooruImportViewModel` 改为队列状态适配器，服务
  执行器负责拉树/下载/写库，旧 `import-queue.json` 启动时迁移；UI 仍保留预览、
  失败项、重试和清除已完成；
- Activity 启动时会唤醒有持久化任务的队列服务，即使系统杀进程后也能恢复
  Running→Queued 并复用 staging；
- 所有现有来源（收藏、Danbooru、nhentai、e-hentai）均已接入同一个前台服务；
  真机验证完成（见下）。

- 定义统一任务类型、状态、持久化结构和单个前台服务；复用现有通知；
- 收藏同步、Danbooru 导入、nhentai/e-hentai 直下载全部改走同一队列，各来源保留
  自己的解析、下载、导入执行器；
- 支持暂停/继续/取消、失败/暂停保留 staging、杀进程恢复；旧队列数据迁移或明确
  清理；
- 第一版不做多作品并发，批量并发入口不做；
- **完成门槛**：同一个服务能执行所有现有来源；App 被杀/重启后可恢复；取消与失败
 的 staging 行为分开；不出现重复 Work；通知进度正常。

2026-12-29 验证结果：

- 真机（保留应用数据覆盖安装）从数据库 schema v4 成功迁到 v8：4795 work、
  5099 asset/location、5099 work_asset、1241 work_edge、4795 work_source、
  139 source tags、224208 tagging 全部保留，`integrity_check=ok`、外键检查为空；
- 6 个 nhentai gallery 目录从一层迁到两级 UUID 桶，6 份 sidecar 均已转为 v3；
- 旧收藏/导入队列文件启动后迁移并删除；
- 真机通过安全冒烟任务验证统一服务实际依次执行收藏、nhentai、e-hentai、Danbooru
  四个执行器分支，失败状态与错误消息写入队列；通知渠道、前台服务和 WakeLock
  正常启停；
- 模拟系统杀进程留下 `Running` 任务，重启后归一为 Queued、进度清零并重新执行
  （attempts 增加），验证了持久化队列恢复路径；
- `./gradlew test`、`:app:assembleDebug` 通过；staging 续用/失败保留有自动测试覆盖。

### Phase 3 — Danbooru 标签、alias 与作者资料服务（可与 Phase 2 并行）

2026-12-29 实施结果：

- schema v9 增加 `source_tag_mapping`：按 `(site, raw_name)` 保存 unique / ambiguous /
  unmapped 三种结果、mapped canonical tag、候选本地 tag ids、抓取时间；
- `TagSyncService`：标签资料刷新、正常/多候选/无匹配 Wiki `other_names` 映射与缓存、
  active/inactive alias 同步、已保存查询的 alias 解析；
- `TagMaintenanceService`：改名保留本地 id/tagging，合并显式迁移 tagging、alias、
  work_source_tag、source_tag_mapping 与 tagging_origin；active alias 让旧名继续解析；
- `ArtistSyncService`：拉取 artist/artist_urls 资料，按平台账号规范化 URL，
  按 Pixiv userId 反查并区分 unique / multiple / none，显式确认后绑定并保留手工关联；
- 收藏页的标签分类补全已接入 `TagSyncService`，可解析远端 alias 并把标签/分类缓存写回；
- 真实 Danbooru API 核对：Wiki `other_names` 为数组，`tag_aliases` 保留 deleted 等状态，
  `artist_urls.json?search[url]=...` 可按 Pixiv 用户 URL 反查；
- 新增 metadata 模块与服务测试，覆盖映射缓存、alias、改名、合并、作者资料/匹配。

- 在 Phase 1 的表上实现 Wiki `other_names` 解析、标签外部 id、alias 状态、
  标签改名/合并、映射缓存和按需刷新；
- 支持已保存收藏查询的 alias 解析和标签分类缓存刷新；
- 实现 Danbooru artist/artist_urls 拉取、按 Pixiv userId 反查作者、手动重新匹配
  的后端；作者资料同步只取资料，不扫描作品；
- **完成门槛**：能区分唯一匹配/多候选/无匹配；标签改名不丢 tagging，合并能迁移
  tagging 与来源映射；已知作者 URL 修改后能重新匹配；手工标签不受在线刷新影响。

### Phase 4 — Pixiv 单帖下载、入库与更新

2026-12-29 实施结果：

- `core:pixiv`：URL 解析（`/artworks`、语言前缀、`/i/`、旧式 `member_illust.php`，
  拒绝小说/用户页/ugoira）、网页 Ajax 客户端、`/pages` 原数组页序、只接受
  `urls.original`、规范化 `pixiv.illust.v1` payload（不含 tags）、每页最多自动重试
  3 次、`.part` 原子落盘、跳过已完成 staging 页；
- `PixivGalleryImporter`：一个 illust 对应一个内部 UUID Work；同一 Work 按 SHA-256
  只保留不同内容，多页按 `/pages` 顺序写 `work_asset.position`；写
  `work_source`/`pixiv.illust.v1` metadata、来源原始标签、canonical 映射和
  `tagging_origin`；已有 Work 只追加新哈希，不删除旧成员；
- 入库/整理：gallery 两级 UUID 桶 + v3 sidecar；`LibraryOrganizer` 对 Pixiv 保留
  DB 页序，不再按共享 illustId 前缀的文件名重排（107 页测试覆盖）；
- 更新：`PixivUpdatePolicy` 解析 `upload_date`/`reupload_date`/`page_count` 锚点，
  未变化只刷新 metadata 与 sidecar；变化/缺失/强制核对时下载全部当前页并按哈希
  只追加新内容，不把 `page_count` 与本地文件数比较；
- `LibraryWriter`/`GalleryWorkCommitter`：追加新成员时保留旧 sidecar files[]，
  重写完整 v3 sidecar，只把新成员 location 迁为 Managed，旧文件不删；
- 统一队列：`TaskKind.PixivIllust` payload、`PixivIllustTaskExecutor`、
  `DownloadQueueService` 执行分支；从 WebView `CookieManager` 当场读 Cookie 注入
  请求头，不落盘；失败/暂停保留 staging，取消由队列清理；已存在的 Work 自动走
  检查更新，payload 的 `force_full_check` 提供强制完整核对；
- 标签：执行器用 `TagSyncService.mapSourceTag("pixiv", raw)` 解析唯一/多候选/无匹配，
  写入 importer；作者关联按 §2.2 保留“重新匹配 + 确认”流程，随 Phase 5 的 UI 接入；
- 采集页：`LinkAnalyzer` 支持 Pixiv 单作品、拒绝小说/用户页并给出说明；
  `CollectSites`、`CollectOffer.DirectDownload`、`PixivDirectScreen` 和导入首页入口
  已接入；支持查看队列状态、暂停/继续/取消/重试和强制完整核对；
- 自动化验证：URL/Ajax/ugoira/R18 失败、重复页折叠、失败不建 Work 且重试续用、
  metadata-only、锚点变化追加、替换页保留旧图并加后缀、强制核对、107 页顺序、
  标签 provenance、队列 payload、采集决策与站点表测试全部通过；
- 真机：debug APK 覆盖安装保留数据，设备数据库从 v8 迁移到 v9（integrity ok，
  4795 works / 5099 assets / source_tag_mapping 表存在）；本次受设备锁屏 PIN 限制，
  未执行 Pixiv 真机下载 UI 烟测，公开/R-18 真机下载留待解锁后复验。

- **完成门槛**：公开与 R-18（登录后）作品可下载；107 页作品能完成；单页失败保留
  staging 且无 Work；重试不会重复；插入/替换图片后能补新图；重复页面折叠后不因
  `page_count` 反复判定更新；ugoira/小说明确拒绝。

### Phase 5 — 作者中心

2026-12-29 实施结果：

- `FollowedArtistStore`：关注名单只保存稳定 Danbooru artist id，持久化在受管库文件
  `artists/followed.json`（schema 1，原子写入），不新增数据库字段；数据库重建后仍在；
- 作者中心（库顶栏「作者」入口）：`AuthorsViewModel` / `AuthorsScreen` 合并关注名单
  与已有 `work_artist` 的 artist id，显示资料缓存名（缺资料时仍按 #id 显示），支持
  输入 artist id 关注（先联网刷新资料确认）、取消关注、以及
  「回填 Danbooru 作品作者」；`ArtistDetailViewModel` / `AuthorDetailScreen` 展示资料、
  别名、group_name、平台账号（inactive 标记）和作品，并把 **Danbooru 作品**、
  **Pixiv 本地补充**、其他关联分区分源标记；
- `ArtistBackfillService`：扫描 Danbooru 来源 Work 的已审核 artist 标签，按规范名精确
  匹配本地 artist 缓存，缺失时用 `/artists.json?search[name]=...` 解析唯一精确名称；
  一个作品多个 artist 标签全部绑定，`origin=danbooru_tag`，不覆盖已有 manual 等关系；
  未匹配/多候选只报告、不猜测；
- 重新匹配作者：Work 详情页显示作者关联，Pixiv 来源作品有「重新匹配作者」入口 →
  `AuthorMatchScreen` 从该作品 Pixiv metadata 的 `user_id` 直接查询
  `artist_urls.json?search[url]`（不依赖旧缓存）；唯一候选需确认、多候选由用户选择，
  确认后更新 `work_artist`（只替换 `pixiv_user_id` origin，保留 manual），并用
  `GalleryWorkCommitter` 重写 gallery sidecar 的 `artists[]`，不重新下载图片；
  `GallerySidecarV3Builder` 从 `work_artist` 生成 artists[] 的行为有测试覆盖；
- 没有作者关联的作品仍按原逻辑出现在库列表，不因作者页/回填失败而被隐藏；
- 自动化测试：关注文件持久化/损坏保护、Danbooru artist 名称检索、tag 回填多 artist/
  手工关系保留/未匹配与多候选、artistsWithWorks、作者页 Danbooru/Pixiv 分区、
  rematch 候选查询与手动关系保留、sidecar artists[] 写入；`test` 与 APK 构建通过。

- **完成门槛**：作者页能同时列出 Danbooru 作品和本地 Pixiv 补充；Danbooru 网站补
  作者 URL 后可重新匹配；没有作者关联的作品仍可正常显示和导出。

### Phase 6 — 训练数据导出（接下来进行，方案待定）

- 用户决定接下来进行；具体导出方案待进一步说明。Phase 1–5 的采集、作者和标签工作
  不依赖它。
- 原始计划：
- 确定导出格式、caption 组织、AI 生成判定来源、哈希去重、按作者切分和训练前视觉
  近似重复检查；
- 不阻塞 Phase 1–5 的采集、作者和标签工作。

## 11. 验证与实践记录

- 2026-12-29：确认 Danbooru Wiki 的 `other_names` 可查询 Pixiv 日文标签到
  Danbooru 标签的候选映射（如 `狐耳 → fox_ears`、`八重神子 → yae_miko`）；
- 2026-12-29：确认 `artist_urls.json?search[url]=...` 可用 Pixiv 用户 URL 反查
  Danbooru 作者；
- 2026-12-29：确认 Pixiv 顶层没有 `updateDate`、响应头无 ETag/Last-Modified；
  `uploadDate` 可作为图片内容修订锚点；
- 2026-12-29：Phase 0 决策冻结；Phase 1A 新增 schema v5 基础结构（danbooru artist、
  artist URL、work-artist、tagging provenance、tag 外部 id、alias 状态）和
  `GallerySidecarV3` 编解码器；JVM 全量测试与 `:app:assembleDebug` 通过。
- 2026-12-29：Phase 1A 追加作者资料/URL/Work-artist 数据层和
  `TaggingRepository` origin 读写；作者资料刷新不会级联删除 work_artist，active
  alias 的解析行为已有测试。
- 2026-12-29：Tag 模型/仓库支持 Danbooru tag id 查询与回写、alias 状态写入/更新；
  inactive alias 被保留但不参与自动解析。
- 2026-12-29：随机词表库已随 schema 重新生成（当时 v6）；Pixiv 客户端尚未开始。
- 2026-12-29：`work_source_tag` 迁到 schema v6：独立 BLOB id、同一来源 raw_name
  唯一、canonical 映射可空（删除 canonical tag 时只置空）、保留来源翻译和来源
  tag id；旧数据映射不丢。导入和服务路径同时写入 `tagging_origin`。
- 2026-12-29：实现纯函数 v2→v3 sidecar 转换器与基于旧 DB 的一次性导出服务；
  导出内部 Work UUID、来源标签、手工标签和 artist 关联，补算缺失 sha256，
  并把旧来源 payload 的 `tags` 移出来源级、补 `payload_schema`。
- 2026-12-29：运行时切换第一阶段：gallery 写入、整理、下载与恢复改为 v3；恢复仍能
  直接读取旧 v2（无 DB 时生成新 UUID，有 DB 时复用来源对应 Work）；整理/下载写入的
  v3 组合来源标签、手工标签、来源标签和 artist 关系。`LibraryWriter` 修复了复用
  文件排在页尾的顺序问题。gallery 目录改为两级 UUID 桶，并增加一层目录迁移。
- 2026-12-29：`work_artist` 不再依赖 `danbooru_artist` 资料缓存，数据库清空后可按
  sidecar 的 `artist_id + origin` 重建关系。
- 2026-12-29：导出服务接入启动流程（目录迁移与来源标签回填之后、可重复执行）；
  新增“旧 DB 导出 v3 → 空库仅凭 sidecar 恢复”的 dry-run 测试，验证 Work UUID、
  文件顺序、来源标签、手工标签和作者关系不丢。
- 2026-12-29：schema v8 完成 Phase 1 清理：删除 `external_ref`、collection、
  `work.ownership/source_*`、`asset.forgotten_at`、位置表的 device/root/size；
  保留 MD5、来源内内容身份、显式页序和 artist/tag 新结构。7.sqm 用无外键临时表
  按依赖顺序重建，避免级联删除；真实库副本 dry-run 与空库恢复测试均通过。
- 2026-12-29：Danbooru post sidecar 增加 `payload_schema=danbooru.post.v1`，
  导入时把来源 payload 写入 `work_source.metadata_json`；`WorkTagBackfill` 改为
  优先使用 `work_source_tag`，仅在无来源标签时读取磁盘 sidecar。
- 2026-12-29：Phase 2 统一队列在真机通过覆盖安装验收：库 v4→v8、gallery sidecar
  v3、两级目录、旧队列迁移、四类执行器冒烟与 Running 任务重启恢复均通过。
- 2026-12-29：Phase 3 实现在线 tag/alias/artist 服务，schema 升至 v9 并加入
  `source_tag_mapping`；真实 Danbooru API 核对 Wiki `other_names`、tag alias 状态
  和 artist_urls URL 反查响应；元数据服务与合并/改名测试通过。
- 2026-12-29：Phase 4 开始：真实 Pixiv 网页 Ajax 核对 detail/pages 字段，
  `core:pixiv` 完成 URL 解析、Cookie/Referer 请求、规范化 payload、original 校验、
  页序、ugoira/小说拒绝与每页重试 3 次/staging 复用的下载器测试。
- 2026-12-29：Phase 4 完成：Pixiv importer（唯一内容/来源标签/provenance）、
  all-or-nothing 下载器、锚点更新策略（metadata-only/全量 SHA-256/强制核对）、
  `GalleryWorkCommitter` 追加与 sidecar v3、统一队列执行器（WebView Cookie +
  `TagSyncService` 标签映射）、采集页 DirectDownload 与 PixivDirectScreen、
  导入首页入口全部接入；107 页顺序测试发现并修复共享 illustId 前缀被通用自然排序
  重排的问题（Pixiv 整理改为保留 DB position/sidecar 顺序）。全量测试与 APK 构建
  通过；设备 v8→v9 迁移 integrity ok，真机 Pixiv 下载 UI 烟测因设备锁屏 PIN 未执行。
- 2026-12-29：Phase 5 完成：`FollowedArtistStore` 把关注名单保存在库内
  `artists/followed.json`；作者中心列表/作者页接入库顶栏入口并分区显示 Danbooru
  作品与 Pixiv 本地补充；`ArtistBackfillService` 用 artist 标签精确回填
  `work_artist`（多 artist 绑定、manual 保留、未匹配/多候选只报告）；
  Work 详情提供「重新匹配作者」→ 按 Pixiv userId 直查 `artist_urls`、确认后绑定并
  重写 sidecar `artists[]`；相关后端/UI 测试与全量测试、APK 构建通过。
- 2026-12-29：真机 107 页 Pixiv 下载发现 organizer 失败路径缺陷：旧安装包按文件名
  重排（第一段数字是共享的 illustId，p10 排到 p2 前），在 `work_asset_order` 唯一
  索引上触发 UNIQUE constraint；`LibraryWriter` 已先删 staging，但 DB 位置迁移事务
  回滚，Work 仍指向空的 staging，因此缩略图/查看器全黑，而 gallery 里的文件本身
  校验有效、sidecar 完整。修复：Pixiv 整理保留 DB position（已在 `ec5bc49e`）；
  organizer 改为 DB 迁移成功后才删源、迁移前把成员位置整体挪到负数临时位置再写
  最终位置、目标目录若带同一 Work UUID 的 sidecar 允许续写恢复；补充唯一位置索引
  重排与目标续写回归测试。`PixivDirectViewModel` 改为按路由 key 隔离，URL 变化时
  立即从队列重算当前任务，页面区分“当前作品排队/运行”和“后台正在运行的其他任务”，
  通知栏并显示等待排队数。
- 2026-12-29：真机恢复进一步发现：失败的旧 Work 锚点已是最新时，更新路径会误走
  metadata-only；且恢复任务若下载到新 stagingKey 目录，DB 成员仍指向旧 staging，
  organizer 会报 NoMembers。补上 `isGalleryWorkComplete`：只有 sidecar、成员数
  与每个 Managed location 都指向 gallery 内现存文件时才允许 metadata-only；
  否则强制走完整下载/整理恢复，并复用旧 Work 成员 location 指向的 staging 目录。
  真机把已有下载页放回旧 staging 后重试成功：DB 107 个成员全部 Managed、位置 0..106，
  sidecar files 顺序 p0→p106，staging 清理，库缩略图与查看器恢复正常。
- 2026-12-29：补齐统一的全局下载队列 UI：`DownloadQueueScreen` /
  `DownloadQueueViewModel` 直接观察全量队列，按运行/排队/暂停/失败取消/已完成分区，
  列出所有来源任务及进度、排队位置与操作按钮；导入首页新增「下载队列」入口，Pixiv
  下载页新增「查看全部下载队列」；底栏任务数和采集页队列计数改为统一队列活跃数；
  Pixiv 下载页保留按路由隔离、URL 即时重算、后台运行任务说明与通知栏排队数。
  新增队列 UI 映射、路由和底栏标签测试；待真机按“大任务运行中再下载另一个 post”
  场景复测。
