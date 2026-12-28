# 桌面工具（Nexus Companion）

> 状态：2026-12-07 · **旧方向草案（已暂停；M0 仅作历史/备用）** · 相关：[platform.md](platform.md) · [spec/auto-tagging.md](spec/auto-tagging.md) · [device.md](device.md)

> 2026-12-20 更新：**M0 已实现**——`nexus-companion.cmd serve --serial <serial> --port 8719`
> 会绑定 `127.0.0.1:8719`、打印 Bearer token、执行 `adb reverse`，并提供需 token 的
> `GET /v1/health`。M0 不加载模型权重，`/v1/tag` 尚未实现。

> 2026-12-20 方向调整（用户决定）：**手机端不再使用 PC 算力，手机联动 M1 暂停/不排期**。
> 已实现的 M0 serve 骨架保留为备用，不继续扩展。当前 PC 方向改为本地 Web 工作台：
> 在电脑上处理已经下载好的 Pixiv / X 等本地图片 → Companion 自动打标 → 查看每张图的标签；
> 用户确认不要求精修流程，也不要求自动上传 Danbooru（用户在网页上手动上传）。
> **现有 `app.py` Gradio 打标页已满足这个需求，无需新写工作台。**
> 本文下面的手机联动接口作为历史设计保留。

> 2026-12-18 更新：PC 端项目已定名为 **Nexus Companion**（原 nexus-tagger / nexus-tool）。
> 新增 PC Web 工作台（Pixiv → Danbooru 流程）和共享服务；本文档的手机联动与导出协议仍有效，
> “PC 无 GUI”只适用于手机联动模式。服务端口统一为 **8719**。

## 0. 定位：手机是 GUI，PC 是计算服务

上一版草案把 GUI 放在 PC（本地 Web + manifest 索引）。讨论后修正为：

> **GUI 留在手机 App（复用现有 Compose 界面），PC 只做一个无界面的计算服务。**

理由：

- **不维护两套 UI**：浏览、过滤、缩略图、多选、审核都在手机现有界面里；
- **缩略图/解码在手机**：手机已经有 `Thumbnails` / `Ugoira` / `AnimatedImages`，
  预览不需要把 2–30 MB 的原图传到 PC；
- **打标不需要原图**：模型输入是 1008×1008，手机解码后缩小再发（约 0.2–0.4 MB/张），
  Ugoira 取一帧即可；
- **PC 端代码简单**：FastAPI + tagger，无 GUI、无索引、无 manifest；
- **adb reverse 已验证**：手机里的 `curl http://127.0.0.1:8719/` 能到达 PC 的 loopback 服务
  （实测返回 `hello-from-pc`）。

一句话：

> **手机负责 UI、数据、审核；PC 负责 GPU 计算。**

## 1. 架构

```
┌──────────────────────────── 手机 App（Compose GUI）────────────────────────────┐
│ 库 / 缩略图 / 多选 / 标签过滤 / AI 标签审核                                     │
│        │  选中的图片 → 解码 → 缩放到 ≤1008 → JPEG/PNG                          │
│        ▼                                                                       │
│  OkHttp →  http://127.0.0.1:8719/v1/tag   （只走 loopback）                    │
└───────────────────────────────┬────────────────────────────────────────────────┘
                                │  adb reverse tcp:8719 tcp:8719
                                ▼
┌──────────────────────────── PC：nexus-companion serve（无 GUI）──────────────────────┐
│  FastAPI + PyTorch/transformers（PixAI Tagger v1.0，GPU）                      │
│  内存里收字节 → 推理 → JSON 返回；不落盘                                        │
└────────────────────────────────────────────────────────────────────────────────┘
```

- PC 服务只绑 `127.0.0.1`，通过 `adb reverse` 暴露给手机；
- 不走局域网、不开公网端口；
- 图片**不经过 PC 磁盘**（打标场景）；手机端只有 DB 写入。

## 2. 为什么是「PC 服务 + 手机客户端」，而不是反过来

`adb forward`（手机开服务、PC 去拉）也成立，但对当前形态更麻烦：

| | PC 服务 + `adb reverse`（推荐） | 手机服务 + `adb forward` |
|---|---|---|
| 手机端工作量 | OkHttp 客户端（已有依赖）+ 任务 UI | 起 HTTP 服务、端口、生命周期、鉴权 |
| PC 端工作量 | FastAPI（几十行） | HTTP 客户端 + 拉取/轮询 |
| 预处理在哪 | **手机**解码、缩放、取帧，只传小图 | PC 拉原图，PC 还得支持 ugoira/zip 解码 |
| 带宽 | 0.2–0.4 MB/张（打标） | 2–30 MB/张（原图） |
| 何时需要手机服务 | 只有「PC GUI 要浏览手机库」时才需要 | 默认就要 |

> 如果以后真的要做 PC GUI（大屏筛选/预览），再补手机端的只读 API（`adb forward`）不迟；
> 打标/导出这条主链路不需要它。

## 3. 连接与安全

- PC 启动：`nexus-companion serve --serial <adb serial> --port 8719`
  - 自动执行 `adb reverse tcp:8719 tcp:8719`；
  - 生成一次性 token 打印到控制台（8–12 位），手机首次连接时输入并保存；
- 手机 App：`GET http://127.0.0.1:8719/v1/health` 判断「桌面已连接」；
- 所有请求带 `Authorization: Bearer <token>`；
- **不做 TLS、不做复杂鉴权**：通道是 USB/adb，端口只在 loopback；
  唯一风险是手机上的其他 App 也能连 loopback——token 足够拦住误用/滥用；
- 断线重连：USB 重插/PC 重启后 `adb reverse` 会失效，PC 重新执行即可；
  App 侧显示「未连接桌面」，不阻塞手机自身功能。

## 4. 接口（v1）

### 4.1 `GET /v1/health`

```json
{"ok": true, "model": "pixai-tagger-v1.0", "device": "cuda", "version": "0.1.0"}
```

### 4.2 `POST /v1/tag`（核心）

`multipart/form-data`：

| 字段 | 说明 |
|---|---|
| `image` | 手机解码后的图（≤1008 长边；JPEG q95 或 PNG） |
| `model` | `pixai-v1`（以后可多模型） |
| `thresholds` | 可选，JSON，覆盖每类阈值 |

响应：

```json
{
  "schema": 1,
  "model": "pixai-tagger-v1.0",
  "elapsed_ms": 240,
  "tags": [
    {"name": "1girl", "score": 0.99, "category": "general"},
    {"name": "shishiro_botan", "score": 1.0, "category": "character"}
  ],
  "rating": {"label": "rating:e", "score": 0.99}
}
```

- **用原始 body 解析，不用 `UploadFile`**：Starlette 的 `UploadFile` 超过阈值会落临时文件，
  与「打标不落盘」冲突（≤0.4 MB 的图通常不会，但不要依赖默认值）；
- 单张一次请求；手机可以并发 2–4 个（GPU 侧 batch，或服务端排队）。

### 4.3 导出（训练集）

导出必然产生文件（数据集就是产物），所以这里落盘是预期行为：

```
POST /v1/export/start      {name, layout, options}      -> {export_id}
POST /v1/export/{id}/file  multipart: relative_path + bytes
POST /v1/export/{id}/finish                            -> 统计/manifest
```

- 手机流式上传原图（`RequestBody` 从文件读，不整份进内存）；
- PC 写到 `dataset/{export_id}/…`，最后写 `manifest.json`；
- 断点：`/file` 幂等（同 relative_path 覆盖）。

## 5. 手机端要加什么

| 项 | 说明 |
|---|---|
| 「桌面计算」入口 | 连接状态、模型选择、待处理数量、进度、取消 |
| 任务队列 | 复用现有选择（库列表多选 / 作品页多选）；排队、重试、断点 |
| 预处理 | 长边 **>1008** 才解码缩放（缩到正好 fit 的尺寸）；**≤1008 直接发原文件**（不放大、不重编码）；Ugoira/GIF 取一帧；补边由 PC 侧做（见 [spec/auto-tagging.md](spec/auto-tagging.md) §3.4） |
| 上传 | OkHttp（已有）流式请求；token 存 DataStore |
| 结果写入 | 直接写 DB：`tagging(source=ai, review=pending)` + `ai_tagging(producer, score)` |
| 长任务 | 前台服务 + 通知；锁屏/切后台不中断 |

> 这条路线**不需要** App 起服务器、不需要 manifest、不需要读 DB 的桌面工具。

## 6. 数据契约

### 6.1 结果入 DB

- `tagging(target_kind=asset, source=ai, review=pending)`；
- `ai_tagging(asset_id, tag_id, model, version, score, created_at)`（新表，见
  [spec/auto-tagging.md](spec/auto-tagging.md) §2/§7）；
- 冲突：manual / import 不被覆盖；AI 只补空缺；审核在手机上进行。

### 6.2 训练集

> 2026-12-20：训练集导出的当前调研和流程见
> `nexus-companion/docs/anima-lora-training.md`（面向 Anima LoRA：kohya 兼容的
> `dataset/图片+同名.txt`、manifest、训练参数与未决问题）。下面旧布局（images/ + captions/）
> 是早期讨论，实际实现以新文档为准。

```
dataset/{export_id}/
  images/{sha}.png|jpg
  captions/{sha}.txt        # 逗号分隔
  meta.jsonl                # sha, source, work, tags, rating, 标签来源
  manifest.json
```

- 默认只用 accepted 标签（manual > import > ai）；
- `--max-tags` / `--min-score` / `--min-resolution` 之类在手机端导出选项里给；
- Ugoira：导出帧还是跳过，待定（见 §9）。

## 7. PC 端命令

```powershell
nexus-companion serve --port 8719            # 启动服务 + adb reverse + 打印 token
nexus-companion tag --path "D:\images"       # 无手机，本地实验（这次的脚本正式化）
nexus-companion doctor                       # adb / GPU / 模型缓存检查
```

## 8. 非目标

- **PC GUI**：v1 不做（GUI 在手机）；以后若做大屏浏览，再用手机只读 API；
- **手机服务端**：v1 不做（见 §2）；
- 第二套库 / 同步 / hub：不做；
- 云端推理：不做；
- **手机端上传到 Danbooru**：不做 —— 上传涉及 API key、标签人工审核和账号限流，
  更适合在电脑上完成（PC 的 tagger 工具 / 浏览器）；
- 训练本身：v1 只做导出。

## 9. 待定与风险

### 9.1 待你确认（2026-12-07 记录，不阻塞 M0）

1. **打标图的编码**：JPEG q95 的再编码是否影响标签？（需要和原图对比 top-1 一致率；不行就改 PNG）
2. **Ugoira/GIF 导出**：打标取首帧；导出训练集时是导出帧、导出首帧，还是跳过？
3. **前台服务**：长任务在锁屏/切后台的保活策略与失败恢复（需要前台服务 + 通知）。
4. **token UX**：首次输入一次；以后能不能从 PC 通过 adb 自动下发（要写一个小文件，权衡「无意义落盘」）。

### 9.2 其他风险

5. **`adb reverse` 生命周期**：重插 USB/重启 PC 后失效，PC 需要能重新应用（watch devices）；
6. **`ai_tagging` 表**：producer/score 的落点，决定审核与回溯能力；
7. **多模型/多版本**：同一张图可能有不同模型的结果，DB 要能并存；
8. **代码位置**：`C:\Users\GF\source\repos\NexusProjects\nexus-companion\`（PC 服务 + 脚本）与 App 端改动分开。
