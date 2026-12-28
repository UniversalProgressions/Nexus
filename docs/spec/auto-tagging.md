# 自动打标（AI tagger）

> 状态：2026-12-07 · **实验已做，未实现** · 相关：[tagging.md](tagging.md) · [tag-vocabulary.md](tag-vocabulary.md) · [device.md](../device.md)

## 0. 这份文档是什么

解决一个具体场景：**本地已经有大量图片，但没有标签，手动打不现实。**

典型来源是从 E-Hentai 下载的某位画师的全套画集（几百到几千张），导入后只有文件名。
需要模型自动识别内容（角色、作品、服装、构图、分级），再以「AI 标签」的形式进入库，
由用户批量审核。

本文记录**模型选型实验的实测数据**与**部署结论**。功能本身**尚未实现**；
数据模型的位置早就留好了（`source=ai` / `review=pending`，见 [tagging.md](tagging.md) §三条来源）。

## 1. 需求与约束

| 项 | 要求 |
|---|---|
| 隐私 | 图片不出设备（理想）；退一步：上 PC 但不离开局域网/本机 |
| 规模 | 一次几百~几千张，可中断、可续跑 |
| 质量 | 角色/作品识别准；general 标签够用；能识别分级 |
| 入库方式 | 全部 `source=ai`、`review=pending`，不污染搜索 |
| 设备 | 手机是主力（Redmi Note 13 Pro 5G / 骁龙 7s Gen 2，见 [device.md](../device.md)） |

## 2. 与现有数据模型的关系

- 标签断言已有三来源：manual > import > ai；AI 默认 `pending`，搜索只认 `accepted`；
- 打标目标支持 asset / work；**建议先打 asset，再在 work 层聚合展示**；
- **缺口**：`tagging` 表目前只有 `(target, tag, source)`，**没有 `producer` 列**。
  `tagging.md` 要求「producer = 模型名 + 版本」，实现 AI 打标前需要补：
  加一列（如 `producer TEXT`）或单独建一张 `ai_tagging(asset, tag, model, version, score)`。
  后者更干净：模型版本、置信度分数都能留下，也方便换模型重跑。

## 3. 模型评估：PixAI Tagger v1.0

来源：[pixai-labs/pixai-tagger-v1.0](https://huggingface.co/pixai-labs/pixai-tagger-v1.0)，**Apache-2.0**。

| 项 | 值 |
|---|---|
| 参数量 | **486.3M** |
| 输入 | **1008 × 1008**（保持比例、补边） |
| 输出 | **30,877 个标签**，分 6 类：general 15,043 / character 8,308 / style 4,917 / copyright 2,460 / meta 145 / rating 4 |
| Backbone | 微调过的 SAM3 backbone（ViTDet 分类头，仓库内自定义代码） |
| 权重 | `model.safetensors`，**1.81 GiB（fp32）**；无 ONNX / TFLite |
| 推荐阈值 | general 0.17 · character 0.27 · style 0.15 · copyright 0.24 · meta 0.17 · rating 0.41 |

### 3.1 实测环境与样本

- 环境：PC（Ryzen 7 5700G，8C16T），Windows，Python 3.12，transformers 5.26；
  - **CPU**：torch 2.15.0+cpu（首轮）；
  - **GPU**：torch 2.14.1+cu126 + **Tesla V100-SXM2-32GB**（第二轮，fp32 / fp16 都测了）；
- 样本：2 张带 Danbooru 旁车标签的插画 + 2 张 nhentai 漫画页（来自本机库）；
- 计时：CPU 轮加载 6.1 s，每张 3 次推理（1 次预热 + 2 次计时）；
  GPU 轮 batch 4 单次前向计时（含预处理与后处理），batch 1 逐张计时。

### 3.2 结果

| 图片 | 预测（节选，默认阈值） | vs 旁车 | 单张耗时 |
|---|---|---|---|
| hololive 插画 | `shishiro_botan` 1.00、`hololive` 1.00、`rating:e` 1.00、`virtual_youtuber` 1.00、`lion_ears` 0.98、`after_fellatio` 0.89、`cum_on_hair` 0.87… | P 0.71 / R 0.87（48 预测 / 39 真值 / 34 命中） | 32–33 s |
| azur_lane 插画 | `august_von_parseval_(azur_lane)` 1.00、`azur_lane` 1.00、`rating:e` 1.00、`fellatio` 0.96、`irrumatio` 0.89、`mechanical_horns` 0.81… | P 0.55 / R 0.86（78 / 50 / 43） | 25–26 s |
| nhentai 漫画页 1 | `comic` 0.83、`monochrome` 0.54、`speech_bubble` 0.48、`rating:s` 0.89、`mature_female` 0.73… | 无真值 | 23–26 s |
| nhentai 漫画页 2 | `onee-shota` 0.97、`age_difference` 0.94、`shota` 0.92、`fingering` 0.91、`rating:e` 1.00… | 无真值 | 24–25 s |

> **GPU（V100 32GB）实测（同一批图）**：
> - fp16 **batch 4：278 ms/张**；batch 1：**183–321 ms/张**；
> - fp32 batch 4：约 590 ms/张；
> - fp16 与 fp32 的标签集合**完全一致**（4 张图 Jaccard 全为 1.0，最大分数差 0.0017）；
> - 显存峰值约 **2.9 GiB**（fp16，batch 4），8 GB 显卡也能跑。

### 3.3 观察

1. **角色 / 作品 / 分级非常准**：两张插画的 character 与 copyright 都是满分，rating 也对——
   这是它明显强于 WD14 类小模型的地方；
2. **标签密度高**：默认阈值下每张输出 29–76 个 general 标签。落地要抬阈值或限制 top-N；
3. **P/R 里的 P 是下界**：旁车标签本身不全，模型多给的很多是合理标签
   （如 `tongue_out`、`irrumatio`），真实准确率应高于 0.55–0.71；
4. **漫画页只给通用标签**：能看出「这是一页漫画 / 黑白 / 有对话气泡 / 性行为类型」，
   但角色和作品基本识别不出（nhentai 同人本不在 Danbooru 体系里）——符合预期；
5. **CPU 太慢**：PC 8 核都要 25–33 s/张；手机 CPU 只会更慢，批量必须靠 GPU。
   同一台 PC 的 V100（fp16）只要 **~0.28 s/张** —— 1000 张约 **5 分钟**，这才是可接受的速度。

### 3.4 预处理：等比缩放 + 补边（不拉伸）

模型仓库的 `RescalePadProcessor`（`tagger_pipeline.py`）不是把图拉成正方形：

```
r = min(1008/H, 1008/W)         # 整张图等比缩到能放进 1008×1008
居中补零（黑边）到 1008×1008     # 归一化后是 -1
透明图先合成到白底；normalize 用 mean=std=0.5
```

实测（用模型自带的 processor）：

| 原图 | 1008² 里的内容区 | 补边 |
|---|---|---|
| 1760×2240 | 792×1008 | 左右各 108 px |
| 4096×3719 | 1008×915 | 上下各 ~46 px |
| 1786×2530 | 711×1007 | 左右各 ~148 px |
| 4000×1000（合成的超宽图） | 1008×252 | 上下各 ~378 px（**75% 是黑边**） |

含义：

- **不拉伸**，宽高比保持；黑边是模型训练时就有的一部分，不引入偏移；
- **极端长宽比**（超宽/超长）下，有效内容分辨率会很小——小细节、小角色可能识别不好，
  这是模型本身的限制，不是预处理 bug；
- **手机端上传时只要把图等比缩到长边 1008 再发**，内容就和模型看到的完全一致
  （PC 侧再补边），不需要传原图；
- 以后若要在超宽/超长图上提升召回，可以考虑**分块（tile）**再合并标签，
  但那会改变训练/推理分布，需要先做一致性验证，不放进 v1。

**尺寸规则（手机端上传时）**：

| 原图长边 | 手机做什么 | PC 侧 |
|---|---|---|
| **≤ 1008**（像素画、小图） | **原样发原文件，不放大、不重编码** | fit + pad（会放大到 1008，和参考预处理一致） |
| **> 1008** | 解码 → 缩到**正好 fit 的尺寸**（长边 1008）→ 编码 | 只补边（不再缩放，避免二次重采样） |

> 小图像素画不要抢先在手机上放大：放大算法（bilinear）和参考实现的一致性、以及
> 放大后再 JPEG 的损失都不划算；交给 PC 的 processor 统一处理最稳。

**和「预览缩略图」的关系**：库里的预览是 256px 的 `Thumbnails` 缓存（BitmapFactory），
打标图是 1008px、**按需生成**——不要为全库预生成 1008 版本（缓存会涨到 GB 级），
也不要落盘；一次批处理内可以放内存 LRU 复用。

## 4. 词表重合（落地成本的关键）

模型 30,877 个标签与项目预编译词表（126,884 条 Danbooru tag）对比：

| 分类 | 数量 | 词表命中 |
|---|---:|---:|
| general | 15,043 | **98.5%** |
| character | 8,308 | **99.1%** |
| copyright | 2,460 | **99.2%** |
| style | 4,917 | **99.7%** |
| meta | 145 | 99.3% |
| rating | 4 | **0%**（`rating:g/s/q/e`，单独处理） |
| **合计** | 30,877 | **98.9%（30,534）** |

→ 模型输出大多能直接 `resolve` 成现有 tag 实体；只有 343 个词表外的标签（新标签/风格词）。
rating 不属于 tag 体系，建议映射到 work/asset 的 rating 字段，而不是写进 tagging。

## 5. 部署选项

| 方案 | 质量 | 速度（估算/实测） | 成本 | 结论 |
|---|---|---|---|---|
| **PC 跑 v1.0** | 最高 | **V100 fp16 278 ms/张**（batch 4）/ 183–321 ms（batch 1）；fp32 约 590 ms/张；H100 官方 25 ms/张；CPU 25–33 s/张 | 低（已有 PC + Python） | **推荐做高质量批量** |
| **手机 GPU 跑小模型**（WD14 ConvNeXt 等 448²） | 中 | 估算 0.1–0.5 s/张 | 中（LiteRT/ORT + 模型转换） | **推荐做手机增量** |
| **手机 GPU 跑 v1.0** | 高 | 估算 **5–20 s/张**（Adreno 710 FP32 ≈ 0.48 TFLOPS，v1.0 ≈ 5 TFLOPs/张） | 低 | **不现实** |
| **手机 NPU 跑 v1.0**（int8 + QNN） | 高 | 理论 0.2–0.5 s/张 | **高**（ONNX 导出 + 量化 + QNN 适配） | 研究项，先验证再承诺 |
| 手机 CPU 跑 v1.0 | 高 | 几十秒/张 | 低 | 不现实 |

> **换一台「支持 NNAPI」的手机不会让 v1.0 变快。**
> NNAPI 是给 TFLite/ONNX 类模型的委托接口，**不能直接吃 PyTorch 自定义模型**；
> 它的算子覆盖有限（窗口注意力、SDPA 之类经常回退到 CPU），驱动质量也参差；
> 而且它在 Android 15 已被官方弃用（[迁移指南](https://developer.android.com/ndk/guides/neuralnetworks/migration-guide)）。
> 真正提速靠两件事：**更小的模型**（手机端）和**厂商 SDK 的量化**（QNN）；
> 换机或换 ROM 都不是解法。

v1.0 上手机的硬约束：

- 权重 fp32 **1.81 GiB**（fp16 ≈ 0.9 GiB、int8 ≈ 0.45 GiB）；
- 仓库**只有 PyTorch 自定义代码**（`ViTDetCls` + SAM3），没有 ONNX/TFLite；
  要先做导出与数值对齐，QNN 还要 int8 量化和 HTP 编译；
- 本机 NPU 是 HTP v69，且 **NNAPI 不可用**（[device.md](../device.md) §3），只能走 QNN/SNPE SDK。

## 6. 分阶段计划

| 阶段 | 内容 | 验收 |
|---|---|---|
| **P0** | 在真实画集上评估（≥200 张，人工抽检 50 张）：阈值、标签密度、角色准确率 | 抽检 precision ≥ 0.7、角色 top-1 正确率 ≥ 0.8（可按实际调整） |
| **P1（2026-12-20 暂停）** | ~~PC 计算服务 + 手机端「桌面打标」~~：手机解码/缩图 → `adb reverse` → PC 推理 → 结果写入手机 DB。用户已改主意：手机不再使用 PC 算力；改做 PC 本地图片打标/审核工作台。 | ~~1000 张可中断续跑；重复运行幂等~~ |
| **P2** | **手机轻量 tagger**（GPU delegate，模型 ≤ 150 MB）：逐张/小批，后台服务 + 进度 | 单张 ≤ 2 s；不阻塞 UI；可暂停 |
| **P3（可选）** | v1.0 的 ONNX 导出 + int8 量化 + QNN 实验 | 与 PyTorch 输出 top-1 一致率 ≥ 99%；单张 ≤ 1 s |

> P1 和 [tagging.md](tagging.md) 里的「AI 暂缓实现」不冲突：P1 是**离线工具**，
> 不改变 App 的默认行为；App 只在用户点「AI 打标」时才消费这些结果。

## 7. 待定与风险

1. **`producer` / 分数没有落点**：建议新增 `ai_tagging` 表（见 §2），或给 `tagging` 加列；
2. **漫画页 vs 单图**：整页多格会稀释标签；以后可做分格，短期接受页级噪声；
3. **画师标签不可得**：模型不认识 e-hentai 的 `artist:` 名字，画师标签仍靠来源或手动；
4. **旁车不是强真值**：当前 P/R 只能当粗略参考，P0 需要人工抽检；
5. **模型体积**：1.81 GiB 不能打进 APK；按需下载 + 校验 sha256；
6. **许可证**：Apache-2.0，允许分发，但商用前仍应确认训练数据来源；
7. **阈值**：官方阈值是按它的评测集选的，实际饱和度偏高；建议每类单独调，并在 P0 钉住。

## 8. 实验资产（**暂时保留，不要删**）

路径：`C:\Users\GF\source\repos\NexusProjects\nexus-companion\`（不在仓库内）

**已改用 uv 管理**（`pyproject.toml` + `uv.lock`；`.venv` 由 `uv sync` 生成）。

| 内容 | 路径 |
|---|---|
| uv 项目定义（依赖、本地 CUDA wheel 来源） | `pyproject.toml` / `uv.lock` |
| 离线 wheel（从阿里云 `pytorch-wheels` 镜像下载） | `wheels\` |
| 模型（`model.safetensors` 1.81 GiB + config + 自定义代码） | `model\` |
| 样本（2 插画 + 旁车 JSON + 2 漫画页） | `samples\` |
| 推理脚本（阈值、P/R、计时、批量、GPU/CPU） | `run_tagger.py` |
| Gradio 前端（上传/文件夹、阈值、表格、JSON 下载） | `app.py` |

```powershell
cd C:\Users\GF\source\repos\NexusProjects\nexus-companion
uv sync

# 复跑（GPU，fp16，批量 4）
uv run python run_tagger.py --device cuda --batch 4 --half --compare --out result.json

# 启动 Gradio 前端 → http://127.0.0.1:8719
#（上传走浏览器 File/Blob → 自定义二进制 POST，无 base64、内存解码；-B 禁止写 .pyc）
uv run python -B app.py

# 测自己的图片（递归目录）
uv run python run_tagger.py --input "D:\my_images" --device cuda --batch 4 --half --top 30 --out my_tags.json

# 重新下载模型
uv run python -c "from huggingface_hub import snapshot_download; snapshot_download('pixai-labs/pixai-tagger-v1.0', local_dir='model', allow_patterns=['*.json','*.py','model.safetensors'])"
```

> GPU 版 torch 的 wheel 从 **阿里云 pytorch-wheels 镜像**下（`torch-2.14.1+cu126`、`torchvision-0.29.1+cu126`），
> 依赖是自带的（Windows wheel 内置 CUDA 库，不需要再拉 `nvidia-*`）。
> 首轮 CPU 结果保留在文档里做对照；速度差距约 **90 倍**（25–33 s → 0.28 s）。
