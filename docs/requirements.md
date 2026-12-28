# Android requirements (Wails v3 feasibility)

> **历史评估，未采用。** 本文假设「Go 核心 + WebView + Wails」，后来改为「Kotlin 核心 + Compose + Go BT sidecar」。
> 当前架构见 [README.md](README.md)、[runtime.md](runtime.md)、[structure.md](structure.md)；本文只保留需求清单与评估记录。

> Status: draft · 2026-10-31 · to be validated with Wails maintainers / Copilot
>
> **Answer format for each item:** Supported / Partial / Not supported · workaround · docs or issue link · version/roadmap.
>
> Context (historical): Nexus was GPL-2.0-only at the time (AGPL-3.0-or-later since 2026-12-06),
> sideload-only, Android-only. At the time of this
> assessment the assumed stack was Go core + WebView + Wails; that was not adopted.
> No iOS/macOS, no Play Services, minSdk 30 (historical; current minSdk 31 since 2026-12-20), arm64-v8a.

## Must have

### M1. CI build and distribution
Build a signed release APK from a headless Linux CI runner, without Android Studio.
Configurable `minSdk`/`targetSdk`, custom keystore, `arm64-v8a` (optionally `x86_64` for emulator).

### M2. Offline WebView UI
The WebView loads a bundled SPA from local assets and works with no network.
No dependency on a remote UI origin.

### M3. Long-lived Go backend
Go code runs in a component that outlives the Activity/WebView: start/stop from the UI,
survive rotation and Activity destruction, show a persistent notification, and keep running
while the screen is off. It must be possible to run work (scan/download/seed) without an
Activity being visible.

### M4. Shared-storage access by real path
With `MANAGE_EXTERNAL_STORAGE` granted, Go must read/write/rename files under
`/storage/emulated/0/...`, SD card and OTG roots, and enumerate available volumes.
App-specific directories must work without any permission.

### M5. Permission lifecycle
Detect whether all-files access is granted, open the system settings page, handle revocation
at runtime, and degrade to app-specific storage without crashing.

### M6. Background transfer resources
Hold CPU/Wi-Fi locks during long scans/downloads; guide the user through battery-optimization
exemption; release locks promptly.

### M7. Local HTTP API
Run an HTTP server bound to `127.0.0.1` with a per-session token; the WebView may load it or
call it. Loopback cleartext must work.

### M8. External URL intake
Receive a URL from the Android share sheet (`ACTION_SEND`, `text/plain`) and from
`ACTION_VIEW` for supported hosts. Also handle a custom `nexus://` scheme. The app may be
cold-started by the intent.

### M9. Permissions
Declare at least: `INTERNET`, `POST_NOTIFICATIONS`, `FOREGROUND_SERVICE` (+ type-specific),
`WAKE_LOCK`, `ACCESS_WIFI_STATE`, `CHANGE_WIFI_MULTICAST_STATE`,
`MANAGE_EXTERNAL_STORAGE`, `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS`,
`RECEIVE_BOOT_COMPLETED`, `REQUEST_INSTALL_PACKAGES` (self-update).

### M10. Media playback
Play local video/audio in the WebView using HTTP Range requests, and open files in external
apps when needed.

### M11. MediaStore visibility
After writing files to shared storage, trigger a MediaStore scan so gallery apps see them.

### M12. Process-death recovery
Persist job state in SQLite; resume interrupted downloads from `.part` files; make scan/import
idempotent; restart the backend after the OS kills the process.

### M13. Native payloads
Package extra native binaries/assets (future ffmpeg/ONNX Runtime, or a pure-Go executable)
and execute a bundled Go binary from `nativeLibraryDir` if needed. No Play size limits.

### M14. Manifest / Gradle customization
Edit `AndroidManifest.xml` and Gradle config: services, receivers, intent filters, permissions,
`extractNativeLibs`, ABI filters, signing config.

### M15. Debuggability
See Go logs and crashes on a device via `adb logcat`; attach a debugger; no Android Studio
required for day-to-day work.

### M16. OS coverage
Android 10–16/17 (API 29+), `arm64-v8a` mandatory, `x86_64` optional for emulators.
No Google Play Services / Firebase dependency.

## Nice to have

- **N1** Background BitTorrent seeding (long-lived, Wi-Fi/charging constrained; note Android 15
  `dataSync` 6h/24h cap).
- **N2** Start the service after reboot (`BOOT_COMPLETED`), subject to OS restrictions.
- **N3** In-app APK self-update (`REQUEST_INSTALL_PACKAGES`).
- **N4** Share files out via the share sheet.
- **N5** Notification actions (pause/resume/stop).
- **N6** mDNS discovery for the LAN web UI.
- **N7** SAF fallback when all-files access is denied (copy/stream via Kotlin).
- **N8** Native thumbnails / ffmpeg decoding.
- **N9** Multiple windows or PiP (not required).

## Acceptance tests

1. CI produces a signed APK; install on a real device.
2. Grant all-files access; scan ~10k files; DB and thumbnails created.
3. `adb shell am kill <pkg>`; the backend restarts and the job queue resumes.
4. Share a Danbooru post URL from Chrome → Nexus → download → import → it is searchable.
5. Play a local video in the WebView and seek.
6. Reboot with autostart enabled; the service starts (or reports why it cannot).
7. Deny all-files access; the app still opens and can use app-specific storage.
8. Airplane mode during a transfer; no crash; retry later.

## Wails-specific questions

- **W1** What is the current Android support status in Wails v3 (alpha/beta/stable), and the
  roadmap to production?
- **W2** Does `wails3 build` produce an APK/AAB? Can we set `minSdk`/`targetSdk`, ABI filters,
  and a custom keystore?
- **W3** Can the Go backend run in an Android **foreground service** independent of the WebView
  Activity? If not, what is the recommended pattern?
- **W4** Can we customize `AndroidManifest.xml` (services, receivers, intent filters, permissions)?
- **W5** Can we add Kotlin/Java code (share intents, permissions, MediaStore, SAF) and call it
  from Go, and call Go from Kotlin? What is the binding mechanism?
- **W6** Can Go use `MANAGE_EXTERNAL_STORAGE` and real file paths? Any Wails storage abstraction
  that would interfere?
- **W7** Does Wails require cgo/NDK on Android? Which NDK and Go versions are supported? Can
  packages in a pure-Go module stay `CGO_ENABLED=0`?
- **W8** Can we bundle extra native binaries and execute them from `nativeLibraryDir`?
- **W9** Can the WebView load `http://127.0.0.1:<port>` from a Go HTTP server? Any cleartext or
  mixed-content restrictions?
- **W10** What happens on Activity destroy, rotation, process death? Are there lifecycle hooks
  to persist/restore state and reconnect the WebView?
- **W11** Are notifications and foreground-service APIs exposed by Wails, or must they be written
  in Kotlin?
- **W12** Are file picker / SAF / share APIs exposed by Wails, or Kotlin only?
- **W13** Which ABIs are supported? Emulator support? Expected APK size?
- **W14** Can we build on a headless Linux CI (JDK/SDK/NDK installation, no Android Studio)?
- **W15** Can the app be cold-started by an `ACTION_SEND`/`ACTION_VIEW` intent, or is a Kotlin
  entry point required?
- **W16** Is there a headless/background mode without a WebView, for a pure service process?
- **W17** What are the known limitations versus a native Kotlin + WebView shell, and when would
  you recommend the native shell instead?
- **W18** Does the Android build depend on Google Play Services or any proprietary component?

---

## 评估结论（2026-10-31）

> 依据：Wails v3 源码与文档逐条核对（`v3/ANDROID.md` 等），加上对上述 M/W 条目的可行性判断。
> 状态：**评估完成，暂不锁定方案**；等三个 spike 的结果。

### 关键发现

- Wails v3 Android **仍是 experimental**，不在稳定桌面的兼容性承诺内。
- Wails 真正提供的是：APK/keystore/Gradle/Manifest 定制、WebView + 本地资源、JS ↔ Go ↔ Kotlin 桥、构建任务、adb/Chrome 调试。
- 仍然必须用 Kotlin/Java 写：**前台服务、权限流程、全文件存储、Intent/分享、MediaStore、进程恢复、电池/锁**。
- Android 构建需要 **cgo + NDK**；Server Build 只是 headless HTTP，不是 Android 原生服务。
- 因此：**Wails 能当壳，但没有消掉 Android 的复杂度。**

### 两条路线的取舍

| | Wails Android | Native Kotlin + 纯 Go binary |
|---|---|---|
| Android 稳定性 | experimental | 稳定 Android |
| 核心构建 | cgo + NDK | `CGO_ENABLED=0`，无 NDK |
| 前台服务 | 仍需 Kotlin | Kotlin service |
| 权限 / 存储 / Intent | 仍需 Kotlin | Kotlin |
| WebView 桥 | Wails bindings | 本地 HTTP / JS interface |
| 构建 | `wails3` + Gradle | Gradle + Go 交叉编译 |
| 桌面复用 | 同一框架 | 桌面仍可用 Wails |

### 建议

1. **核心保持 shell 无关**：`nexus serve`（HTTP + 静态前端）是唯一入口，桌面和 Android 都只是壳。
2. **桌面用 Wails**：这块稳定，收益明确。
3. **Android 优先原生 Kotlin 壳 + 纯 Go 可执行文件**：
   - 无 NDK、无 cgo；
   - 核心就是同一个 `nexus` 二进制；
   - 前台服务、Intent、MediaStore 都在 Kotlin，和 Wails 方案里要写的代码量差不多；
   - 不依赖 Wails 的 experimental API。
4. **Wails Android 作为备选**：如果原生壳维护成本超出预期，再切回；因为核心是 HTTP 服务，切换只影响壳。

### 待验证的 spike（真机）

1. Kotlin 前台服务能否稳定拉起并持有 Go 进程（`nativeLibraryDir` + exec）。
2. 全文件权限下，Go 能否读写 `/sdcard`，写完后 MediaStore 是否可见。
3. Share sheet / `nexus://` 冷启动能否把 URL 交给 Go。

这三项通过，原生壳方案成立；不通过，Wails 也救不了——因为 Wails 同样要写这些 Kotlin。

### 决策状态

暂不锁定。当前默认路线是「核心 API 化 + 桌面 Wails + Android 原生 Kotlin 壳」；Wails Android 保留为备选，等 spike 结果和 Wails 的移动端稳定性再定。
