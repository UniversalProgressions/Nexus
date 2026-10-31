# 库扫描：为什么不做全盘扫描

> 状态：v1 · 2026-10-31 · **全盘扫描已否决**
> 相关：[core-storage.md](core-storage.md) · [importer.md](importer.md) · [ingest.md](ingest.md)

## 1. 结论

**不做全盘扫描。库的构成由用户导入决定，扫描只维护已有内容。**

当前只提供「刷新这个作品」——在作品详情页，只重扫**该作品的目录**。

## 2. 全盘扫描为什么不可行

### 2.1 产出没有意义（决定性理由）

扫描只能产生 `Asset` + `AssetLocation`，**没有 Work，没有标签**。

而这条链路的价值全在「一本漫画 + 它的标签」上。用户扫描完只会看到一堆无法归类的碎片。

### 2.2 程序猜不出漫画的边界

`Download/Quarantine/xxx/` 里可能混着三本漫画，也可能一本散在两处。
目录结构说明不了任何事，**只有用户知道哪几张图属于同一本**。

### 2.3 实测数据

| 指标 | 实测 |
|---|---|
| `/storage/emulated/0` 上的媒体文件 | **约 2.5 万** |
| 首次扫描耗时 | **3 分钟以上仍未完成** |
| 扫描后 DB 体积 | 从 13 MB 涨到 36 MB |

每张图都要算 SHA-256。2.5 万个文件不是能随手跑的量。

## 3. 当前实现：刷新单个作品

`app/.../library/WorkRefresher.kt`

```
详情页 → 点「刷新这个作品」
          ↓
从该 work 现有 location 推出要扫的目录（可能不止一个）
          ↓
对每个目录跑一次 LibraryScanner（定向扫描）
          ↓
文件还在 → 刷新 location
内容变了 → 更新 hash，可能指向新 asset
文件没了 → 标 missing（不删 asset）
```

### 关键约束

- **目录不存在时不标 missing**。这与 [core-storage.md §5](core-storage.md) 同一套语义：
  根不存在 ≠ 文件被删。用户把漫画文件夹挪走、或 SD 卡拔出，都不该触发 mass-missing。
- 结果用 **AlertDialog** 展示，不是横幅也不是 Snackbar（见 §4）。

## 4. 一个 UI 教训

刷新结果的提示试了三种方案：

| 方案 | 结果 |
|---|---|
| `Box` 里 `align(TopCenter)` 的横幅 | ❌ 被同级的 `LazyVerticalGrid` 盖住（兄弟节点绘制顺序在后的在上） |
| `Snackbar` + `SnackbarHost` | ❌ `showSnackbar` 是挂起的，而 detail state 刷新后还会更新，effect 被取消，Snackbar 还没显示就被收走 |
| `AlertDialog` | ✅ 独立窗口层，不受布局层级和 effect 生命周期影响 |

**这类「一次性结果通知」用对话框最省心**，尤其是当触发它的操作本身还会改动同一份 state 时。

## 5. 保留的能力

`core:importer` 的 `LibraryScanner` 完整保留，25 个测试都在：

- `(size, mtime)` 未变 → 跳过 hash，只 touch
- 按批提交（每批落一次库）
- 逐文件 hash 并发
- `runId` 持久化在 `meta` 表，跨重启单调递增（否则重启用小 runId 会把整库标 missing）
- 只有 `ScanOutcome.Completed` 才清扫 missing

这套能力现在服务于「刷新单个作品」。如果以后需求变化（比如真的要做全盘索引），代码已经在。

## 6. 将来可能需要的

- **多库根**：现在 `deviceId` / `rootId` 是固定值（`local` / `shared`）。多库根时要在导入时记录真实标识。
- **增量扫描**：`runId` 已经支持，但还没有「只扫 mtime 变化的目录」这种优化。
- **自动触发**：现在只能手动点。`service` 的任务队列做好后可以做成后台任务。
