# core:storage 设计（`FileStorage`）

> 状态：v1 · 2026-10-31 · 实现前的接口与执行流程约定
> 相关：[storage.md](../storage.md) · [ingest.md](ingest.md) · [structure.md](../structure.md)

## 1. 定位

`core:storage` 是**纯文件系统层**。它只回答「磁盘上有什么」和「把一个文件挪到另一个位置」。

它**不知道**这些事：

| 不知道 | 归谁 |
|---|---|
| 什么是 asset / location / missing | `core:database` + 扫描编排层 |
| 哪些扩展名算媒体 | 扫描编排层 |
| 旁车 JSON 是什么 | 扫描编排层 |
| `(size, mtime)` 变了意味着什么 | 扫描编排层 |
| 算 hash | `core:hashing` |
| 打标签、作品、集合 | `feature:*` / `core:database` |

> 这条边界的价值：`core:storage` 可以**纯 JVM 单测**（临时目录），不需要 Android 设备，
> 也不需要 SQLite。换存储后端时业务代码零改动。

## 2. 为什么只做 File 抽象

**决定（2026-10-31）**：只实现 `FileStorage`，不保留 `SAFStorage` backend。

理由：

- `MANAGE_EXTERNAL_STORAGE` 是硬前提（ADR-AND-004），真实路径可用；
- SAF 下 `rename` / `fsync` / 卷检测都做不了或语义不同，抽象会为了迁就 SAF 而妥协；
- 过早抽象会产出两头不讨好的接口。

代价：如果未来全文件权限被系统收回（[storage.md](../storage.md) 末尾设想的情形），
需要重新引入 SAF backend，届时 `Storage` 接口大概率要改。

> 这与 [storage.md](../storage.md) 末尾「保留 `PathStorage` / `SAFStorage` 两种 backend」
> 的早期设想不一致，以本条为准。

## 3. 接口

```kotlin
/** 一次扫描请求。 */
data class ScanRequest(
    val root: File,
    val runId: Long,
)

/**
 * 单个条目 —— 纯文件系统事实，不含任何业务字段。
 *
 * @param path canonicalPath，已用于去重。
 * @param mtimeSeconds 截断到秒。**不要**在这里做容差比较，那是编排层的事。
 */
data class FileEntry(
    val path: String,
    val size: Long,
    val mtimeSeconds: Long,
    val isDirectory: Boolean,
)

/** 单个条目的读取失败。不终止扫描，结束后随 [ScanOutcome.Completed] 一起返回。 */
data class PathError(
    /** 出错的路径（尽量给 canonicalPath；连 canonical 都拿不到时给绝对路径）。 */
    val path: String,
    val reason: ErrorReason,
    val message: String = "",
) {
    enum class ErrorReason {
        /** SecurityException：无权限读这个目录/文件。 */
        PermissionDenied,

        /** IOException：IO 错误。 */
        Io,

        /** canonicalPath 解析失败（软链断裂等）。 */
        Unresolvable,
    }
}

/** 扫描结束的原因。 */
sealed interface ScanOutcome {
    /**
     * 整棵树走完。此时编排层才允许清扫 last_seen_run < 本次 的 location。
     *
     * @param emitted 成功读取并 emit 的条目数。
     * @param errors 读取失败的单条目。**不影响扫描继续，也不让扫描变成 Failed**。
     */
    data class Completed(
        val emitted: Long,
        val errors: List<PathError> = emptyList(),
    ) : ScanOutcome

    /** 根不存在 —— 卷未挂载、或被删。**绝不**因此把文件标 missing。 */
    data class RootUnavailable(val root: String) : ScanOutcome

    /** 整次扫描无法开始/继续（如根无法列出目录）。 */
    data class Failed(val reason: String, val cause: Throwable? = null) : ScanOutcome
}
```

```kotlin
interface Storage {

    /**
     * 流式遍历。按 [batchSize] 攒批 emit。
     *
     * 调用方负责每批落库（崩溃最多丢一批，见 ingest.md §3）。
     *
     * **单条目读取失败不会终止扫描**：错误被累积，最后随
     * [ScanOutcome.Completed.errors] 一并返回。只有「根列不出来」这种
     * 无法开始的情形才会得到 [ScanOutcome.Failed]。
     *
     * 元素类型保持纯粹的 `List<FileEntry>`，不混入事件类型 —— 扫描不需要
     * 对单个错误实时反应，结束后一次性处理就够。
     */
    fun scan(
        request: ScanRequest,
        batchSize: Int = 500,
    ): Flow<List<FileEntry>>

    /**
     * 移动一个文件。
     *
     * 同卷 → rename（原子）。跨卷 → 复制 + fsync + 校验 + rename + 可选删源。
     *
     * @param deleteSource 跨卷复制校验通过后是否删源。默认 true。
     *   调用方在「用户未确认删除」等场景显式传 false。
     */
    suspend fun move(
        src: File,
        dst: File,
        deleteSource: Boolean = true,
        onProgress: MoveProgress = MoveProgress.None,
    ): MoveResult
}
```

### `MoveResult`

```kotlin
sealed interface MoveResult {
    /** 同卷 rename，原子完成。 */
    data object Renamed : MoveResult

    /** 跨卷：复制 + 校验通过，源已按 [deleteSource] 处理。 */
    data class CopiedAndDeleted(val sourceRemoved: Boolean) : MoveResult

    /**
     * 失败。**源文件保证未被删除**，目标侧的临时文件已清理。
     * 调用方可据此安全重试。
     */
    data class Failed(val reason: FailureReason, val cause: Throwable? = null) : MoveResult

    enum class FailureReason {
        /** 目标卷剩余空间不足（预先检查发现）。 */
        InsufficientSpace,

        /** 复制后大小/hash 校验不通过。 */
        VerificationFailed,

        /** 目标路径已存在。 */
        TargetExists,

        /** IO 错误。 */
        Io,
    }
}
```

## 4. 扫描执行流程

```
scan(root, runId)
  │
  ├─ 1. root.exists()
  │       否 ──▶ RootUnavailable，立即结束（不 emit 任何条目）
  │              ★ 根不存在 == 卷未挂载 或 库根被删，两者表现一致，
  │                一律**不标 missing**。见 §5。
  │
  ├─ 2. 启动流水线：
  │
  │    walkTopDown()                Channel                8 × worker
  │    (IO 线程，串行)        ──▶   buffered     ──▶     (Semaphore(8) 并发 stat)
  │       每拿到一个 File               │                    读 length()/lastModified()
  │       过 IgnorePolicy               │                    按 canonicalPath 去重
  │       命中则整棵子树跳过              │
  │                                     ▼
  │                              攒够 batchSize 条 ──▶ emit(List<FileEntry>)
  │
  ├─ 3. 单条目异常（SecurityException / IOException / canonical 失败）
  │       → 追加到 errors，**不终止**扫描，继续下一个
  │       → 一个不可读目录不能杀死整次扫描
  │
  └─ 4. 遍历完成 ──▶ Completed(emitted, errors)
```

### 为什么是两级流水

`walkTopDown()` 本身只做 `listFiles()`（目录项枚举），很快；
慢的是对每个文件 `stat`（FUSE 上尤其慢）。

- 第一级：串行枚举，保持目录顺序、便于跳过子树；
- 第二级：并发 `stat`，吃到并发收益但被 `Semaphore(8)` 限制，不打爆 FUSE。

### 根目录自己不上报

`scan()` **不上报 `root` 目录本身**。调用方传入 root 时就知道它存在，
再告诉它一遍只是噪音（而且会让 “空目录 → 0 条” 变成 1 条，容易写错判断）。

### 不跟随符号链接

`walkTopDown()` 默认会**展开软链目录**，导致同一条路径被枚举两次
（一次经真实目录，一次经软链）。仅靠 `canonicalPath` 去重不够：
不同文件系统对软链的规范化行为不一致，而且重复遍历的开销已经产生了。

所以 `IgnorePolicy` 之外还有一条硬规则：**软链目录直接剪枝，不展开**。
这在 Android 上很关键 —— `/sdcard` 本身就指向 `/storage/emulated/0`。

### `runId` 在哪里用

`core:storage` **只把它带进 [ScanRequest]，不消费**。
`runId` 的实际用途是编排层写 `asset_location.last_seen_run`，
以及最后清扫 `last_seen_run < 本次 runId` 的旧 location。

## 5. 根不存在 vs 文件被删（关键规则）

> **「根不存在」永远不等于「文件被删」。**

- 根不存在 → `RootUnavailable` → 一条 location 都不动；
- 根存在但完整扫描后某文件没出现 → 由编排层标 missing。

这条规则同时覆盖两个场景且不需要区分它们：

| 场景 | 表现 | 结果 |
|---|---|---|
| SD 卡拔出 / OTG 拔掉 | 根不存在 | location 保留，等重插 |
| 用户删掉整个库根文件夹 | 根不存在 | location 保留，UI 提示「库根已失效」 |

**代价**：用户真的删掉库根后，这些 location 会一直挂着。
**接受理由**：删库根是罕见且明确的用户动作，应该在 UI 上单独提供「移除库根」，
而不是靠扫描把它当成 mass-missing 处理。拔卡是日常操作，绝不能触发 mass-missing。

## 6. 忽略规则（`IgnorePolicy`）

`core:storage` **只做物理层面**的忽略。扩展名白名单 / 旁车 JSON 判定属于业务，在编排层。

默认忽略：

| 规则 | 说明 | 可关闭 |
|---|---|---|
| 名字以 `.` 开头 | 隐藏文件 | ✅ |
| `Android/` 子树 | 其他 App 的 `data`/`obb`，不可读且极慢 | ❌ 硬编码 |
| 后缀 `.part` / `.tmp` / `.crdownload` | 未完成的下载 | ✅ |
| `.nomedia` / `Thumbs.db` / `.DS_Store` | 系统垃圾 | ✅ |

- **符号链接不解引用**；用 `canonicalPath` 去重。
  （Android 上 `/sdcard` 是符号链接指向 `/storage/emulated/0`，
  不处理会产生重复路径。）
- `IgnorePolicy` 由调用方注入，`core:storage` 提供 `DefaultIgnorePolicy`。

## 7. 已知边界

- **mtime 精度**：`File.lastModified()` 在 FAT32 上精度 2 秒，FUSE 上也可能有转换。
  `core:storage` 只做 `lastModified() / 1000` 截断**报告**，
  容差比较（建议 ±2000ms）由编排层实施。
- **不跟随符号链接**：软链到目录不会被展开。
- **不处理 MediaStore**：写完共享存储后需要调 `MediaScannerConnection.scanFile`
  让相册可见——这是 Android 层的事，不归 `core:storage`。
- **`fsync`**：跨卷复制路径里对目标文件与父目录都做 `fsync`，确保 rename 前数据落盘。

## 8. 测试策略

纯 JVM，用 `TemporaryFolder`，不需要设备：

| 用例 | 验证 |
|---|---|
| 空目录 | emit 0 批，`Completed(0)` |
| 根目录自己 | 不出现在 entries 中 |
| 嵌套目录 | 全部条目被 emit |
| 根不存在 | `RootUnavailable`，emit 0 批 |
| 单个目录不可读 | 扫描继续；`Completed.errors` 含该条 `PermissionDenied` |
| 隐藏文件 | 默认被跳过；关闭策略后被 emit |
| `Android/` 子树 | 被跳过 |
| `.part` / `.tmp` | 被跳过 |
| 符号链接目录 | 不被展开；`a.png` 只出现一次 |
| 分批 | `batchSize=2` 时，5 个文件产生 3 批 |
| 同卷 move | `Renamed`，源消失 |
| 跨卷 move | `CopiedAndDeleted`，内容一致 |
| `deleteSource=false` | `CopiedAndDeleted(sourceRemoved=false)`，源仍在 |
| 目标已存在 | `Failed(TargetExists)` |
| 磁盘满（模拟） | `Failed(InsufficientSpace)` |
