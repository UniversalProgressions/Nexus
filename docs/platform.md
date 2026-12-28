# 平台范围

> 状态：v1 · 2026-10-31

## 目标

| 项 | 决定 |
|---|---|
| 主平台 | **Android（AOSP 兼容）** |
| minSdk | **31（Android 12）**；AVIF 解码依赖平台 ImageDecoder |
| targetSdk / compileSdk | 当前最新稳定（以 SDK 为准） |
| 分发 | **GitHub Releases 为主**；F-Droid 可选；不上 Google Play |
| iOS / macOS | 不做 |
| Windows / Linux | **暂缓**；最多作为可选备份/管理端，不是主产品 |

## 为什么是 Android

- 主流移动系统里只有 Android 提供 `MANAGE_EXTERNAL_STORAGE` 这种全文件访问；
- 我们的核心需求是「索引任意目录、就地管理文件、手机做全节点」，iOS 的沙盒 + 选择器模型做不到；
- 侧载/F-Droid 不受 Play 对全文件权限的审核限制。

## 鸿蒙（HarmonyOS）

| 系统 | APK | 全文件访问 | 结论 |
|---|---|---|---|
| HarmonyOS 2/3/4（AOSP 兼容） | ✅ | 走 Android 特殊权限，EMUI 可能限制入口 | 实验性支持，需真机验证 |
| **HarmonyOS NEXT / 5.x**（纯鸿蒙） | ❌ 不能装 APK | ❌ 沙盒 + 文件选择器 | **不支持** |

HarmonyOS NEXT 是另一个应用模型（.hap / ArkTS），且 Go 官方没有 `GOOS=ohos`；单独支持它等于另一个产品，不做。

## 桌面端的角色

- 不是主界面，也不是 hub；
- 可选：一个独立的备份/归档工具，不共享手机核心；
- 备份工具可以是 CLI，不需要完整 UI；
- 手机是唯一「库」，桌面只是冷备份。

具体形态见 [desktop-tool.md](desktop-tool.md)：**手机联动模式下 GUI 留在手机 App**，PC 端跑共享服务
（Nexus Companion，含 PC Web 工作台），通过 `adb reverse` 接收手机发来的小图、返回标签结果。
手机端不新增 HTTP 服务；PC 端的 Pixiv → Danbooru 工作台单独使用 Web UI。

## F-Droid（可选）

- 首选 **GitHub Releases**；F-Droid 放到最后，太麻烦就不上；
- GPL/AGPL 系没问题（本项目 2026-12-06 起为 AGPL-3.0-or-later）；
- `MANAGE_EXTERNAL_STORAGE` 可能被标记为敏感权限，需要在元数据里说明；
- F-Droid 要求从源码构建；Go BT sidecar 要能在其构建环境里 `go build`（纯 Go，不需要 NDK）。

## 设备假设

- 256/512 GB 存储；
- 用户愿意授予全文件访问；
- 主要在家用 Wi-Fi 下使用；
- 不做 root，不依赖系统特权。

> 实测参考机（Redmi Note 13 Pro 5G / 骁龙 7s Gen 2）的 CPU/GPU/NPU/编解码能力
> 见 [device.md](device.md) —— 做性能预算或端侧 AI 方案时以它为依据。
