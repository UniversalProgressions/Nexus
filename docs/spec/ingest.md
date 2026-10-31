# 导入与扫描（宏观）

> 状态：v1 · 2026-10-31 · 不写 DDL
> 相关：[data-model.md](data-model.md) · [tagging.md](tagging.md)

## 1. 原则

- **文件领先，DB 跟随**；
- DB 可以落后于磁盘；反过来只能是显式的 `missing`；
- 扫描/导入必须可中断、可重入、幂等；
- 不默认复制文件；就地索引。

## 2. 库根

- 用户显式添加一个或多个根；
- 允许重叠，重叠时按最深的根归属；
- 可移动卷（SD/OTG）标记为 removable；未挂载时整根离线，不把文件标 missing；
- 忽略：隐藏文件、系统目录、`Thumbs.db`/`.DS_Store`、临时文件（`.tmp/.part/.crdownload`）、旁车 JSON。

## 3. 扫描

- 遍历根，收集 `(path, size, mtime)`；
- `(size, mtime)` 未变 → 只 touch，不重算 hash；
- 变化/新文件 → 算 SHA-256；
- hash 命中已有 asset → 复用；否则新建；
- 新路径 → 新增 location；旧 location 在完整扫描后标 missing；
- 每个文件记录本次 `run_id`；
- 只有整棵树走完，才清扫 `last_seen_run < 本次` 的 location；
- 批次提交（200–1000），崩溃最多丢一批。

## 4. 移动 / 改名 / 副本

- 移动/改名：hash 命中 → 新 location + 旧 location missing；asset、标签、集合关系不变；
- 副本：同 hash 多 location；UI 标注「另有 N 个副本」；
- primary：最多一个；失效后重新选举；
- 删除 location 不等于删除 asset。

## 5. 不复制，移动整个 Work 文件夹

- 默认不把文件复制进库；
- 用户把整个 Work 文件夹移进库；App 只更新 location；
- 跨卷移动：整文件夹复制 → fsync → 校验 hash/大小 → rename/落位 → 删源；
- 任一步失败：保留源，清理目标临时文件，可重试；
- 不逐文件复制，避免破坏 Work 结构；
- 只有用户明确选择「导入/收编」时才复制。

## 6. 旁车与 external_ref

- 下载器写「文件 + 同名 JSON」；
- 扫描忽略 JSON，不把它当 asset；
- 导入器：媒体必须已入库（按 hash）→ 写 external_ref → 写标签；
- `external_ref` 按 `(site, post, page)` 去重/更新，payload 保留原始 JSON；
- 重复导入幂等；拒绝墓碑不复活。

## 7. 下载

- Kotlin 版 Danbooru 客户端：先取 metadata，再下载文件；
- 文件直接落到目标库目录（或临时目录后移动）；命名用站点文件名；
- 下载完成 → 算 hash → 扫描/入库 → 导入标签；
- 失败：`.part` + Range 续传；任务队列记录错误；
- 与扫描共用同一套 hash/入库逻辑，不单独造 asset。

## 8. 写入顺序与崩溃

1. 文件落盘/移动完成；
2. DB 事务：asset/location（批量提交）；
3. 旁车/manifest（如启用）最后写；
4. 异步任务（缩略图、元数据）进队列。

崩溃结果：

| 崩溃点 | 结果 | 恢复 |
|---|---|---|
| 复制中 | 临时文件 | 启动清理 |
| 文件完成、DB 前 | 文件在、索引无 | 下次扫描按 hash 入库 |
| DB 事务中 | 回滚 | 重扫该批 |
| 扫描中途 | 部分 run_id | run_id 保护，不误标 missing |
| 清单写完前 | 旧清单有效 | 后台重写 |

## 9. 删除与重建

- 删除文件只针对 `managed`；`original` 只 unlink/forget；
- 删除顺序：先文件（回收站），再 DB；崩溃方向是「文件没了、索引还在」，下次扫描标 missing；
- DB 损坏：重建 = 重扫文件 + 重建 asset/location；手动标签/作品/集合会丢（是否轻量导出仍待定）。

## 10. 测试

- 首扫 1 万文件；重扫不哈希；
- 移动/改名/副本/删除/恢复；
- 扫描中断后 missing 不误标；
- 旁车导入幂等；
- 跨卷移动失败可重试；
- 下载→入库→打标闭环。
