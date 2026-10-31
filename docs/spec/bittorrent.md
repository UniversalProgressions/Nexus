# BitTorrent（宏观）

> 状态：v1 · 2026-10-31 · 不写 DDL
> 相关：[data-model.md](data-model.md) · [runtime.md](../runtime.md) · [ingest.md](ingest.md)

## 1. 定位

- BT 是**传输层**，不是存储模型；
- `asset` 仍是内容身份；
- `torrent` 是一次分发的文件集合 + 分片布局，通过文件关联到 asset；
- Android 上用 **Go sidecar**（`anacrolix/torrent` + 零拷贝 storage），Kotlin 持有元数据、UI、任务。

## 2. 目录模型

- BT 使用**独立根**（如 `/sdcard/Nexus/BT/`），登记为 `kind=torrent` 的库根；
- torrent 文件**永远不移动、不改名、不整理**；
- 库只是就地索引它；
- 代价：同一内容可能在主库和 BT 目录各一份，**空间浪费明确接受**；
- 换来的是做种路径永远稳定。

## 3. 元数据（Kotlin 侧）

宏观字段：

- **torrent**：infohash（v1 20 字节；v2 以后）、name、magnet、metainfo、private、piece length、total size、file count、origin（created/downloaded/imported）、storage（files/library）、created_at；
- **torrent_file**：infohash、index、path、size、asset 关联；
- **seed**：哪个 torrent、策略（always/charging/wifi）、上传限速、状态；
- **setting**：DHT/PEX/LSD、端口、tracker、限速、默认做种策略。

Kotlin 是元数据唯一写者；Go sidecar 只持有运行时状态，不写 DB。

## 4. Kotlin ↔ Go sidecar

- Go 进程由前台服务从 `nativeLibraryDir` 启动；
- HTTP/JSON，随机端口 + token；
- 端点（概念）：`POST /torrents`（magnet/torrent）、`GET /torrents`、`DELETE /torrents/{infohash}`、`POST /torrents/{infohash}/pause|resume`、`GET /events`、`GET /health`；
- 启动时 Kotlin 把 DB 里的 torrent 重新 add 给 Go（幂等）；
- Go 进程挂了：服务重启，客户端重连；torrent 从文件校验恢复。

## 5. 下载

1. 添加 magnet 或 `.torrent`；
2. 选择文件（默认全部）；
3. 下载到 `<BT>/downloads/<infohash>/`；
4. 完成后校验 → 扫描/入库 → 可选打标；
5. **不移动文件**；做种继续用原路径。

- 下载中 `.part`/临时文件由 anacrolix 管理；
- 磁盘空间不足要提前检查；
- 限速、并发、连接数可配。

## 6. 做种（长期）

- 默认**公开做种**（`private=0`），符合分享理念；
- 用户可选私有 torrent；
- 前台服务 `specialUse` + 常驻通知；
- Wi-Fi + 充电；上传限速；夜间/省电策略可配；
- 手机在 NAT 后：UPnP/NAT-PMP、端口映射；移动网络通常不可达；
- Android 15 `dataSync` 6h 上限不适用于 `specialUse`，但仍受 Doze/OEM 影响；
- 不承诺永久在线；目标是「被杀后恢复」。

## 7. 零拷贝

- 文件在库里，Go storage 直接按路径读，不复制、不物化；
- 文件缺失/移动 → 该 torrent 降级或停止做种，并通知 UI；
- 需要稳定路径：所以 BT 文件不移动、不改名；
- 如果用户坚持整理 BT 目录，明确警告会破坏做种。

## 8. 分享（任意多选）

- 用户多选 asset/work/collection → 「创建分享」；
- 生成 torrent：文件列表、piece length、tracker/私有两种；
- 分享会话可以临时（下载完就停）或长期（加入 seed）；
- 分享前检查：文件存在、路径稳定、总大小；
- 导出 `.torrent` / magnet 给朋友。

## 9. 安全

- 公开做种会暴露 IP；UI 要说明；
- 私有 torrent 只走 tracker/手动 peer；
- DHT/PEX/LSD 可关；
- 分享内容仅限用户有权分发的内容；
- 不在 UI 里默认开启公网端口映射。

## 10. 恢复与失败

| 失败 | 处理 |
|---|---|
| Go 进程被杀 | 服务重启；从 DB 重新 add；校验已有分片 |
| 文件缺失 | 标记 torrent 不完整；暂停做种；提示 |
| 磁盘满 | 暂停下载；保留已完成分片 |
| tracker 不可达 | DHT/PEX 兜底；显示错误 |
| 网络切换 | Wi-Fi-only 策略下暂停；恢复后继续 |

## 11. UI

- 添加：magnet/`.torrent`/分享链接；
- 列表：名称、大小、进度、上下行、peer 数、状态；
- 详情：文件列表、tracker、路径、做种开关；
- 操作：暂停/继续/删除（删除时选择是否删文件）；
- 分享：多选 → 生成 → 复制 magnet/导出 torrent。

## 12. 待定

- BitTorrent v2（32 字节 infohash）是否支持；
- 默认公开/私有；
- 是否内置 tracker；
- 上传限速默认值；
- 分享会话的过期策略；
- 移动网络是否允许（默认否）。
