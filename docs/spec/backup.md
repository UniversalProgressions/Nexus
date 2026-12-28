# 备份（宏观）

> 状态：v1 · 2026-10-31 · 不写 DDL
> 相关：[data-model.md](data-model.md) · [storage.md](../storage.md)

## 1. 定位

- 手机是唯一库；桌面备份工具只是**冷备份/归档**；
- 不是 hub、不是第二套库、不做同步；
- 备份是核心功能，不是「以后再说」。

## 2. 备份什么

| 内容 | 必须 | 说明 |
|---|---|---|
| 媒体文件 | ✅ | 库主体 |
| manifest | ✅ | 这次备份的资产清单 |
| DB 导出（可选） | ⚠️ | 手动标签/作品/集合只在 DB；不做自动快照，但可手动导出 |
| 旁车 JSON | ✅ | 来源元数据 |
| 缩略图 | ❌ | 可重建 |

## 3. 格式

```
backup/
  objects/<sha256>          # 内容寻址，自动去重
  manifests/2026-10-31.json # 资产清单
  db/export-2026-10-31.json # 可选：用户数据导出
```

manifest 内容：version、device、created_at、assets（hash/size/mime/paths）。

- 同一内容只存一份；
- 增量：对比 hash；
- 恢复不依赖路径。

## 4. 协议（后定）

候选：

1. **手机跑只读 HTTP API，桌面拉**：需要前台服务、配对/token；
2. **OTG/外置盘**：手机直接写，或桌面读；
3. **USB/MTP**：慢、Android/data 不可读，只作兜底。

建议：**LAN HTTP 为主，OTG 冷备**；协议在备份阶段再定。

## 5. 删除策略

- 默认**归档**：手机删了，备份保留；
- 可选镜像：省空间，但误删不可恢复；
- 版本化：每次备份一个 manifest，保留 N 份。

## 6. 恢复

1. 新手机装 App，授予全文件访问；
2. 把 `objects/<hash>` 复制到库根；
3. 恢复 DB 导出（如果有）；
4. 扫描重建 asset/location；
5. 标签/作品/集合从导出恢复；没有导出则丢失。

- 内容 hash 不变，路径可变；
- 恢复后要跑 doctor。

## 7. DB 重建

- DB 损坏 → 重扫文件，重建 asset/location；
- 手动标签/作品/集合/审核状态会丢；
- 是否做轻量 JSON 导出仍是待定（见 [open-questions](../open-questions.md) 13）。

## 8. 桌面工具

- 可以是 Go/Kotlin/Rust 的 CLI，不需要共享手机核心；
- 只读备份源；
- 校验 hash、增量、报告；
- 可选简单 UI。

## 9. 安全

- 备份 API 只读；
- token/配对；
- 不把 Danbooru API key 写进备份；
- 可选加密（年龄/GPG），后置。

## 10. 验收

- 备份 → 卸载 App → 重装 → 恢复 → 重扫，文件与标签回来；
- 增量只传新对象；
- 删除源后归档仍可恢复；
- 备份中断可续传；
- 恢复后 doctor 无严重问题。

## 11. 收藏/描述导出（v1，2026-12-20）

- 文件：`Nexus/backups/favorites-<UTC时间>.json`，UTF-8 JSON；
- 顶层：`format: "nexus-favorites-backup"`、`schema: 1`、`exportedAt`、`favorites` 数组；
- 每个 favorite：`meta`（与 `favorites/<uuid>/meta.json` 相同的查询、标题、keywords、
  keywordCategories、时间、sync 游标/pendingPostIds）+ `note`（`note.md` 的完整 Markdown 原文）；
- **不包含**媒体文件、Danbooru 登录/API key、库数据库；
- 恢复：只补缺失的收藏 UUID，不覆盖已有收藏；重新生成 `meta.json` + `note.md`；
- 备份文件固定放在库根 `backups/`，收藏页提供导出和从该目录选择恢复的入口。
  MIUI 文件选择器不列出 JSON，因此 v1 不走系统 OpenDocument 选文件。

## 12. 完整媒体库 USB 备份 v1（companion，2026-12-20 已实现）

- 入口：`nexus-companion/backup_library.py`（纯标准库 CLI，PC 端通过 ADB 拉取）；
- Android 端 `android:allowBackup="false"`；不备份 App 私有目录/SQLite/登录凭据；
- 备份来源：手机库根（默认 `/storage/emulated/0/Nexus`，可 `--source`）；除
  `.nexus-staging/` 外整根文件都进入 manifest；
- 存储：
  - `objects/<sha256>`：内容寻址的对象池；
  - `snapshots/<UTC时间>/manifest.json`：每次备份的完整文件列表（相对路径、sha256、
    size、mtime_ns、createdAt、sourceRoot）；manifest 必须包含 `.nomedia`。
- 传输：
  - 首次（无旧 manifest）或变化很多时：一次 `adb pull` 整树到临时目录；
  - 通常增量：通过设备 `find -printf` 的 NUL 输出列文件，比较 manifest 的 path/size/mtime，
    只对新增/变化的文件逐文件 `adb pull`；删除的文件只从新 manifest 消失，旧快照不动。
  - `.nomedia` 缺失时拒绝备份；临时文件/未完成的快照不会成为可见快照。
- 保留策略：
  - `--mode archive`（默认）：保留旧快照和旧对象，可恢复历史；
  - `--mode mirror`：新 manifest 提交成功后删除旧快照并回收无引用对象。
- 恢复：`restore` 读取指定 manifest，把对象复制到 PC 空目录并校验 SHA-256，恢复目录含
  `.nomedia`；当前只写本地目录，不自动推回手机。
- 不加密；`.nomedia` 仅防图库扫描。不能与同步下载并发写入时仍建议先停止同步再备份。
