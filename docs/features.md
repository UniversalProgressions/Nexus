# Nexus Android 功能总览

> 更新：2026-12-29 · 本文回答“当前 Android 应用能做什么、去哪里看细节”。
> 行为细节以 [spec/](spec/README.md) 为准，架构与取舍以 [decisions.md](decisions.md) 为准；
> 未完成事项只看 [todo.md](todo.md)。

## 一句话定位

**手机是完整的媒体库节点**：库、标签、搜索、下载、做种都在 Android 上完成。
桌面 Companion 只做可选的 USB 备份、手机只读查询和 LoRA 训练，不是第二套库，也不是 hub。

## 当前功能

| 功能 | 状态 | 说明 |
|---|---|---|
| 本地媒体库 | 已实现 | 共享存储真实路径 + 库根 `Nexus/`；作品、asset、location、角色/画师等标签、sidecar、DB 缓存与重建 |
| 扫描 / 本地导入 | 已实现 | 文件扫描、同名 sidecar 导入；nhentai 本地导入自动进入 Nexus 布局，Danbooru 下载直接写 hash 分桶布局；仅历史外部位置需手动整理；存储页用汇总卡（按 `location.kind`），不再逐行列“已托管”；明细见 [spec/README.md](spec/README.md) |
| Danbooru | 已实现 | 搜索链接/下载、导入、关系树与 work 归并；相关规格见 [gallerydl.md](spec/gallerydl.md)、[works.md](spec/works.md) |
| nhentai / 其它导入 | 见规格状态 | 客户端/导入规格见 [spec/nhentai.md](spec/nhentai.md)（以该文档状态为准） |
| Pixiv 单作品 | 已实现 | WebView 登录态/网页 Ajax、original 逐页下载、统一前台队列、gallery sidecar v3、去重与手动检查更新（锚点/强制完整核对）；不做作者作品列表、小说、ugoira；见 [spec/artist-supplement.md](spec/artist-supplement.md) |
| 作者中心 | 已实现 | 关注名单持久化在 `artists/followed.json`；作者页分区显示 Danbooru 作品与 Pixiv 本地补充；artist 标签回填 work_artist；Pixiv 作品可重新匹配作者并写 sidecar artists[] |
| 标签系统 | 已实现 | 手动打标、accepted/pending、标签分类、别名/词表；搜索用 accepted 标签 |
| 搜索与浏览 | 已实现 | AND / NOT、标签筛选、作品归并、库页面虚拟系列卡、查看器、DFS 关系树切换 |
| 按来源筛选 | 已实现 | 库页搜索浮层按数据来源多选（OR），与标题/标签 AND；选项从实际 `source.site` 动态生成，含「手动 / 无来源」；见 [search.md](spec/search.md) |
| 下载与做种 | 已实现 | Kotlin 下载核心 + Go BT sidecar、前台服务、重启恢复 |
| Danbooru 账号 | 已实现 | 只读 API key + 用户名，Basic Auth；保存于 Android Keystore，不进导出/日志 |
| 收藏查询与同步 | 已实现 | 保存 Danbooru 查询；首次全量、之后 `updated_at` 增量、失败重试、手动全量核对、收藏备份导出/导入；收藏卡片左侧显示本地最新匹配封面，点击可跳到对应库筛选（纯正标签查询）。见 [spec/favorites.md](spec/favorites.md) |
| USB 完整库备份 | 由 Companion 提供 | Android 库根带 `.nomedia`，PC 通过 ADB 拉取；见 [backup-usb.md](../../nexus-companion/docs/backup-usb.md) |
| 手机只读 API | 实验性，已实现 | 仅监听手机 `127.0.0.1:8720`；PC 经 `adb forward` 查询库、取资源与缩略图；见 [phone-api.md](../../nexus-companion/docs/phone-api.md) |
| LoRA 训练集来源 | 由 Companion 提供 | 手机 API 为 Companion 的筛选/导出提供只读数据；训练与导出在 PC 进行 |

## 关键设计原则（为什么这样设计）

- **手机是完整节点**：不做 hub/client、不做多端同步；离线也能管理本地库。
- **文件与 sidecar 是权威，SQLite 是可重建缓存**：这样库不依赖某一个数据库，
  扫描/重建和手动整理都能恢复；路径只含 ID，原始媒体不改名。
- **accepted 标签由用户确认**：搜索、训练 caption 只读 accepted work 标签，避免未确认的
  自动结果污染检索与训练。
- **收藏是“保存的查询”而不是本地副本**：完整 Danbooru 查询字符串是唯一权威，
  `keywords` 只做显示索引；全量核对只报告差异，**不自动删除本地作品**。
- **隐私边界**：Danbooru API key 只存 Keystore，只发给 API 源站；手机只读 API 只绑回环，
  不暴露局域网。
- **可选能力不阻塞主链路**：桌面打标、Pixiv 作者作品列表自动抓取等暂停或不排期，现有本地流程仍可独立工作。

## 不做什么 / 尚未做

- **手机端「桌面打标」M1 与 `ai_tagging` 表**：2026-12-20 已暂停、不排期；
  手机不再上传图片给 PC 计算。
- **Pixiv 作者作品列表/批量抓取 / Chrome 插件自动抓取**：未实现，列为可选后置；单 artwork 下载、更新与作者中心已实现。
- **自动删除远端不再返回的作品**：不做；全量核对只读。
- **LAN 备份**：明确不做，USB ADB 备份已满足需求。

## 文档地图

| 想看什么 | 看哪里 |
|---|---|
| 功能行为边界 | [spec/README.md](spec/README.md)（数据模型、打标、搜索、导入、扫描、存储布局等） |
| 重要的技术与产品取舍 | [decisions.md](decisions.md)（ADR-AND-001 … 035） |
| 收藏、Danbooru 账号、同步与核对 | [spec/favorites.md](spec/favorites.md) |
| 当前还没做的事 | [todo.md](todo.md) |
| 旧实现/真机验证记录 | [todo-archive-2026-12-21.md](todo-archive-2026-12-21.md)（历史快照） |
| UI 与测试对应 | [ui-test-map.md](ui-test-map.md) |
| 工程结构、环境、构建 | [structure.md](structure.md)、[../../AGENTS.md](../AGENTS.md)（项目根） |

> 注：[requirements.md](requirements.md) 是 Wails 时代的历史评估，[desktop-tool.md](desktop-tool.md)
> 是暂停的 PC 计算/手机桌面打标方向的旧草案；保留作历史参考，不代表当前路线。
