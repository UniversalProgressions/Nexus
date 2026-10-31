# 存储

> 状态：v1 · 2026-10-31

## 目录布局

```
/sdcard/Nexus/                  ← 库根（共享存储，用户可见；也可选用户已有目录）
  ...                           ← 就地索引，不复制
  .nexus/                       ← 可选元数据/导出（不做自动 DB 快照）

/data/user/0/<pkg>/files/       ← DB、配置（app 私有）
/data/user/0/<pkg>/cache/       ← 缩略图、临时文件
```

- 库文件放共享存储：卸载 App 不丢、用户可见、可备份；
- DB 放 app 目录：读写快、隔离好；
- 缩略图/缓存放 app 目录：避免 FUSE 大量小文件开销；
- **不做自动 DB 快照**；DB 损坏时提供「重建」：重扫文件、重建 asset/location；手动标签/作品/集合会丢。

## 全文件访问

`MANAGE_EXTERNAL_STORAGE` 给到：

- 共享存储全部文件；
- SD 卡、OTG 根目录；
- 真实路径读写，不需要 SAF/MediaStore。

拿不到：

- 其他 App 的 `Android/data`、`Android/obb`；
- `/data`、`/system`；
- 其他 App 的私有沙盒。

前提：

- targetSdk 30+；
- 用户在设置里手动开「所有文件访问」；
- 检查 `Environment.isExternalStorageManager()`；
- 权限可能被撤销，启动/恢复时重新检查。

## 不复制，就地索引

- 默认**不把文件复制进库**；
- 用户可以把**整个 Work 文件夹**移进来；App 更新 location，不逐文件复制；
- 跨卷移动仍然是复制 + 校验 + 删源；
- 单文件「导入」只在用户明确选择时做。

## 两个挂载点，不要 rename

- `filesDir` 在 `/data`；
- 共享存储和 `getExternalFilesDir()` 在 `/storage/emulated/0` 的 FUSE 挂载上；
- 跨挂载 `rename` 返回 `EXDEV`。

所以「移动」= **复制 + fsync + 校验 hash/大小 + rename 临时文件 + 删除源**。

- 校验通过后才删源；
- 先检查目标剩余空间；
- 失败保留源、清理临时文件；
- 删除源要用户确认（尤其 MediaStore 里不属于本 App 的媒体）。

## 卸载与误删

| 位置 | 卸载后 |
|---|---|
| `filesDir` / `getExternalFilesDir` | 删除 |
| 共享存储 `Nexus/` | 保留 |
| SD/OTG | 保留 |

- `android:hasFragileUserData="true"` 会让系统在卸载时询问「保留应用数据」，但不是保证；
- 卸载后 DB 丢失；文件还在，重装后 `scan` 可重建 asset/location，但手动标签/作品/集合需要另行导出/恢复。

## 未来权限被收回

如果某天只能读写专有目录：

- 导入模型：SAF/MediaStore 选文件 → 复制进专有目录；
- 不再「就地索引任意目录」；
- 备份改为 App 自己的导出接口（桌面不能直接读 `Android/data`）。

> **当前决定（2026-10-31）**：暂**不**保留 `SAFStorage` backend，只实现 `FileStorage`。
> 理由见 [spec/core-storage.md §2](spec/core-storage.md)。上面这段是「权限被收回」时的应急预案，不是当前实现要求。

## FUSE 性能

- 共享存储走 FUSE，元数据/小文件明显慢于 app 私有；
- 媒体库放共享，DB/缓存/临时放私有；
- 大文件用 1 MiB 缓冲 + 多文件并行；
- 写共享后触发 `MediaScannerConnection.scanFile`，否则相册看不到。

## SD / OTG

- 单独挂载点，路径会变；
- 作为 removable root，记录卷 ID/能力，重插后重认；
- 不建议把主库放 SD 卡（速度/可靠性/拔插）。
