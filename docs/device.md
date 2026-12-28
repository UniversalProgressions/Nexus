# 设备与硬件能力（参考机）

> 采集时间：2026-12-07 · 采集方式：`adb` 读取这台具体设备的系统属性、sysfs、VNDK/VINTF 与厂商库。
> 相关：[平台](platform.md) · [UI 与工具链](ui.md) · [待定](open-questions.md)

## 0. 这份文档的边界

- 记录的是**一台具体设备 + 一个具体 ROM** 的实测能力，**不是支持范围承诺**；
- 硬件能力（CPU/GPU/DSP）随 SoC 固定，但**软件能力会随 ROM 变**：

  > 例：这台机器的 NPU 硬件在，但系统**没有 NNAPI**（见 §3）。换一个 ROM
  > （如 LineageOS）或换一台同 SoC 的机器，这一条就可能不同。

- 用途：给「端侧 AI / 性能基线 / 编解码支持」这类未来决策提供**事实依据**。
  当前它是开发者的主力测试机，可以当**性能下限**参考，不代表用户群分布。

## 1. 设备身份

| 项 | 值 | 来源 |
|---|---|---|
| 市场名 | **Redmi Note 13 Pro 5G**（中国版） | `ro.product.marketname` |
| 型号 / 代号 | `2312CRAD3C` / `garnet` | `ro.product.model` / `device` |
| 平台代号 | `parrot` | `ro.board.platform` |
| SoC | **Qualcomm SM7435**（骁龙 7s Gen 2） | `ro.soc.manufacturer=QTI`、`ro.soc.model=SM7435` |
| 工艺 | 4nm（Samsung 4LPX，公开规格） | 外部资料 |
| 系统 | **HyperOS 3.0（OS3.0.307.0.WNRCNXM）**，Android **16**（API 36） | `ro.mi.os.version.name`、`ro.build.version.*` |
| 架构 | `arm64-v8a`（AArch64） | `ro.product.cpu.abi` |
| 存储 | 约 **512 GB**（实测 463 GiB，采集时剩余约 60 GB） | `df -h /data` |

## 2. 处理器功能块

| 块 | 实测情况 | 依据 |
|---|---|---|
| **CPU** | 8 核：4× **Cortex-A78 @ 2.40 GHz** + 4× **Cortex-A55 @ 1.9584 GHz**；ARMv8.2-A | `/proc/cpuinfo`（part `0xd41` / `0xd05`）、`cpu*/cpufreq/cpuinfo_max_freq` |
| **CPU 指令集** | 有：FP16（`fphp`/`asimdhp`）、dotprod（`asimddp`）、AES、SHA1/2、CRC32、atomics<br>**没有**：SVE/SVE2、bf16、i8mm | `/proc/cpuinfo` 的 `Features` |
| **GPU** | **Adreno 710**（940 MHz，公开规格）；OpenGL ES **3.2**；**Vulkan 1.4.0**；OpenCL 可用 | kgsl `gpu_model=Adreno710v1`；`cmd gpu vkjson`；SurfaceFlinger `GLES: Qualcomm, Adreno (TM) 710 …` |
| **NPU** | **有**：Qualcomm Hexagon NPU（HTP **v69**，预置骨架推断） | `/vendor/lib/rfsa/adsp/libQnnHtpV69Skel.so`、`libSnpeHtpV69Skel.so` |
| **DSP** | Hexagon **CDSP / ADSP / SDSP**，走 FastRPC；相机 CV/HDR 等算法跑在 CDSP | `libcdsprpc.so`/`libadsprpc.so`/`libsdsprpc.so`、`libdspCV_skel.so`、`libcamera_nn_skel.so` |
| **ISP** | Spectra ISP（平台规格；设备上未单独验证像素能力） | SoC 规格 |
| **视频编解码** | 系统 codec 配置支持：**H.264 / HEVC / VP9**；**没有 AV1** | `/vendor/etc/media_codecs_parrot_v2.xml` |
| **基带** | 5G（平台集成 X62，公开规格）；Wi‑Fi 6 + BT 5.2 | 状态栏 5G；公开规格 |
| **显示** | 1220×2712，60/90/**120 Hz**，HDR10（HDR type 1） | `dumpsys display` |
| **内存** | **11.55 GB** 物理 + 12.58 GB 虚拟内存（HyperOS 内存扩展） | `/proc/meminfo` |
| **安全** | Qualcomm TEE（QTEE）；**没有** StrongBox 特性 | `libQTEEConnector*`；`pm list features` |
| **公共原生库** | `libcdsprpc.so`、`libadsprpc.so`、`libOpenCL.so` | `/vendor/etc/public.libraries.txt` |

## 3. NPU：硬件在，但公版 AI 接口缺

### 3.1 有什么

- QNN 后端齐全：`libQnnHtp`（NPU）、`libQnnDsp`、`libQnnGpu`、`libQnnCpu`、`libQnnHta`、`libQnnSystem`
  （`/vendor/lib64/libQnn*.so`）；
- DSP 侧有可加载的骨架：**`libQnnHtpV69Skel.so`**、`libSnpeHtpV69Skel.so`
  （另有 SNPE 的 V68/V73 骨架，说明厂商镜像可能多机型共用）；
- 第三方 App 能用 FastRPC 与 OpenCL：`libcdsprpc.so`、`libadsprpc.so`、`libOpenCL.so`
  在 `/vendor/etc/public.libraries.txt` 里（微信就声明了 `libcdsprpc.so:libOpenCL.so`）。

### 3.2 缺什么

| 检查 | 结果 |
|---|---|
| `pm list features` 里的 `android.hardware.neuralnetworks` | **没有** |
| `/vendor/etc/vintf/manifest_parrot.xml` 里的 neuralnetworks HAL | **没有** |
| 系统里的 `libneuralnetworks.so` | **没有**（只剩 `libneuralnetworks_packageinfo.so`） |

→ **这台 ROM 上 NNAPI 不可用**。依赖 NNAPI 的方案（TFLite/LiteRT 的 NNAPI delegate、
ONNX Runtime NNAPI EP 等）在这台机器上走不通。

> **这不是「ROM 不完善」。** NNAPI 自 **Android 15 起被 Google 官方弃用**
> （[NNAPI 迁移指南](https://developer.android.com/ndk/guides/neuralnetworks/migration-guide)），
> Android 16 世代很多 OEM 不再随镜像提供 NNAPI runtime / NN HAL（这台就没有）。
> 换句话说：**换机不保证有 NNAPI，新机只会更少**；它也不是「打开 NPU」的开关
> （见 [spec/auto-tagging.md](spec/auto-tagging.md) §5）。

### 3.3 结论：端侧 AI 的可用路径（按接入成本排序）

| 路径 | 状态 | 备注 |
|---|---|---|
| **GPU（LiteRT GPU delegate / Vulkan 计算 / OpenCL）** | ✅ 可用 | 首选；Adreno 710 + Vulkan 1.4 |
| **CPU（XNNPACK / NEON）** | ✅ 可用 | 有 FP16 + dotprod，但**没有 bf16/i8mm**，大模型偏慢 |
| **NPU（QNN / SNPE SDK）** | ⚠️ 可行但成本高 | 需集成厂商 SDK、处理 HTP 骨架与机型适配；`libcdsprpc.so` 是公共库这一点有利 |
| **NNAPI** | ❌ 不可用 | 不要把产品能力建立在 NNAPI 上 |

> 公开资料没有给出骁龙 7s Gen 2 的 NPU TOPS 数字，这里也不做估算；
> 真要量化，得用 QNN 跑一次 benchmark。

## 4. 对未来的影响（供决策）

1. **端侧打标 / CLIP / 小模型推理**：默认按 **GPU delegate** 设计，CPU 兜底；
   把 NPU 当作「有则更好」的可选加速，而不是前提。
   自动打标的模型选型与实测见 [spec/auto-tagging.md](spec/auto-tagging.md)。
2. **不要把 NNAPI 写进架构**：这台机器没有；用户设备上也不会都一致。
3. **CPU 推理预期要放低**：无 bf16/i8mm，量化 LLM 在这类中端 SoC 上只能跑小模型。
4. **内存不是瓶颈**：11.5 GB 物理内存，跑中等规模视觉模型够用。
5. **视频**：没有 AV1 硬解；以后若要支持 AV1，需要软解或另选设备验证。
6. **这台机器适合当「下限参考」**：它是中端 SoC + 最新 ROM，能力比旗舰低、
   比低端机高；做性能预算时以它为基线是合理但偏保守的选择。

## 5. 怎么重新采集

```powershell
$adb = "$env:LOCALAPPDATA\Android\Sdk\platform-tools\adb.exe"

# SoC / 系统
& $adb shell getprop ro.soc.model
& $adb shell getprop ro.build.version.release
& $adb shell getprop ro.build.version.sdk

# CPU
& $adb shell "grep -E 'processor|CPU part|Features' /proc/cpuinfo"
& $adb shell "cat /sys/devices/system/cpu/cpu0/cpufreq/cpuinfo_max_freq"
& $adb shell "cat /sys/devices/system/cpu/cpu4/cpufreq/cpuinfo_max_freq"

# GPU / Vulkan
& $adb shell "cat /sys/class/kgsl/kgsl-3d0/gpu_model"
& $adb shell "cmd gpu vkjson"

# NPU / DSP
& $adb shell "ls /vendor/lib64 | grep libQnn"
& $adb shell "ls /vendor/lib/rfsa/adsp | grep -i htp"
& $adb shell "pm list features | grep -i neural"
& $adb shell "cat /vendor/etc/public.libraries.txt"

# 编解码 / 显示 / 内存
& $adb shell "grep -hoE 'video/[A-Za-z0-9._-]+' /vendor/etc/media_codecs_parrot_v2.xml | sort -u"
& $adb shell dumpsys display
& $adb shell "grep -E 'MemTotal|SwapTotal' /proc/meminfo"
```

> `/vendor/dsp`、`kgsl` 的部分节点需要更高权限；上面的命令都是**免 root** 可跑通的。
