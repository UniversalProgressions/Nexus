# 运行时

> 状态：v1 · 2026-10-31

## 进程模型

```
Kotlin App（业务 + UI 在同一进程）
  ├─ core：SQLite、扫描、哈希、打标、搜索、下载、导入
  ├─ Compose UI
  ├─ 前台服务：保活、通知、WorkManager
  └─ BT client ──HTTP/JSON──▶ Go sidecar
                                nativeLibraryDir/libnexus-bt.so
```

- Kotlin 核心在 app 进程内，直接调用，不走 HTTP；
- Go 只负责 BT：下载、做种、零拷贝 storage；
- Go 二进制 `CGO_ENABLED=0` 交叉编译，**不需要 NDK**；
- 打包成 `lib/arm64-v8a/libnexus-bt.so`，`extractNativeLibs=true`，`-buildmode=pie`；
- 前台服务从 `nativeLibraryDir` 启动它，端口/token 写到 app 目录或 stdout；
- UI/Activity 关闭不影响前台服务；进程被杀后由服务/WorkManager 恢复。

## 为什么 BT 用 sidecar

- Go 的 `anacrolix/torrent` + 自定义零拷贝 storage 已经验证；
- Java/Kotlin 侧只有 `jlibtorrent`（JNI + libtorrent），零拷贝做种要重写插件；
- sidecar 是独立进程，崩溃隔离，且不需要 cgo/NDK；
- 边界只有 BT，错误契约小。

## 错误处理

- Kotlin 核心：直接抛异常/`Result`，不需要 HTTP 错误码；
- BT sidecar：HTTP/JSON，统一 `{error:{code,message,details,request_id}}`；
- 任务错误写进 `job.last_error`，UI 可见；
- BT 进程挂了：服务重启它，客户端指数退避重连。

## 任务队列与恢复（Kotlin）

```sql
job(id, kind, state, payload, progress, lease_until, attempts,
    last_error, created_at, started_at, finished_at)
```

- 领取任务写 `lease_until`，心跳续租；
- 启动时把「租约过期且 running」放回 queued；
- 每个任务幂等：扫描用 run_id、下载用 `.part` + Range、导入按 hash 去重、做种从 DB 重建；
- UI 能看到「上次中断，已恢复」。

## 后台常驻

- Kotlin 前台服务 + 常驻通知；
- Android 14+ 声明 `foregroundServiceType`；
- 长期任务优先 `specialUse`（侧载/F-Droid，需 `PROPERTY_SPECIAL_USE_FGS_SUBTYPE`）；
- `dataSync` 有 Android 15 的 6h/24h 上限；长任务不要只靠它，用 `specialUse` 或拆短任务，并处理 `onTimeout`；
- `START_STICKY`、`onTaskRemoved`、`BOOT_COMPLETED`；
- `WorkManager` 做 watchdog（15 分钟级）；
- 电池优化豁免引导；OEM 自启动白名单引导；
- 不承诺永久常驻；目标是「被杀后可恢复」。

## 做种（长期）

- Go `anacrolix/torrent` + 自定义零拷贝 storage；
- **长期做种**：`specialUse` 前台服务 + 常驻通知；
- 默认 Wi-Fi + 充电；上传限速；
- 手机在 NAT 后，公网做种需要 UPnP/NAT-PMP；
- Android 不保证永久存活；被杀后从 DB 重建 torrent，校验文件后继续；
- `specialUse` 不受 `dataSync` 6h 限制，但仍受 Doze/OEM 影响。

## 哈希

- Kotlin `MessageDigest.getInstance("SHA-256")`，Android 走 Conscrypt/BoringSSL 的 ARMv8 SHA2 指令；
- 1 MiB 直接缓冲 + `FileChannel`，避免 `DigestInputStream` 逐字节开销；
- 多文件用 `Dispatchers.IO` + 信号量并行；
- 不需要手写 SIMD；SHA-256 的专用指令比通用 NEON 更合适；
- 不做 BLAKE3 native，除非实测证明哈希是瓶颈（通常 FUSE 读取更慢）。

## 网络

- 默认只绑 `127.0.0.1`；
- 随机 token + HttpOnly cookie / `X-Nexus-Token`；
- 以后要做 LAN host 再开 `0.0.0.0`，配密码/配对；
- 本机 HTTP 明文只用于 loopback。
