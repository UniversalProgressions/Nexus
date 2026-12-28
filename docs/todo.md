# TODO / 待办

> 更新：2026-12-22 · **这里只记录未完成、暂停或未排期的事项。**
> 已完成的功能、设计理由和验证记录见 [功能总览](features.md)、[规格目录](spec/README.md)；
> 2026-12-21 之前的完整工作台记录已归档在
> [todo-archive-2026-12-21.md](todo-archive-2026-12-21.md)。

## 当前待做

- [ ] **多来源画廊数据模型（e-hentai / nhentai）**
  设计已冻结（2026-12-28）：来源中立的 `/Nexus/gallery/<workId>/`、`work_source` 多来源
  元数据、`asset.file_source_site` 与来源内去重、`work_source_tag`、`work_asset.position`
  及现有 nhentai 目录/data 迁移。**施工前先读**
  [spec/multi-source-gallery.md](spec/multi-source-gallery.md)；尚未实施。

- [ ] **LoRA 训练续训 API / UI（Companion）**
  每 epoch 的 `-state` 目录已由 `--save_state` 保存，但还没有从指定 state 恢复训练的
  API/UI 入口。现有的启动、实时日志/进度、checkpoint、取消、状态文件都已可用；
  续训仍应走同一套 caption 全部确认、预检、GPU 租约与卸载 Tagger 的约束。
  设计见 [LoRA 导出与训练设计](../../nexus-companion/docs/lora-workflow-design.md)。

- [ ] **第二轮 LoRA 的后续验证**
  当前基线的用户初步反馈是“效果非常不错”。还需要继续验证多个 seed、姿势、场景下的
  角色稳定性，以及用 `red hair`、`short hair` 等标签改变发色/发型的可控性。
  若不够，再决定是否增加高质量发色/发型变体图或做第三轮训练。
  记录见 [训练环境记录](../../nexus-companion/docs/training-environment.md)。

## 候补 / 可延迟

- [ ] **从其它位置导入收藏备份**：v1 只能从手机 `Nexus/backups/` 列出
  `favorites-*.json`（系统文件选择器没有显示 JSON 文件）。以后可加系统文件选择器或
  从其它目录导入；当前功能可用。
- [ ] **USB 备份自动推送回手机**：`backup_library.py restore` 目前只恢复到 PC 上空目录，
  尚未实现自动 push 回手机。
- [ ] **Chrome 插件自动抓 Pixiv**（可选、后置）：见
  [pixiv-danbooru-flow.md](../../nexus-companion/docs/pixiv-danbooru-flow.md)；
  目前仍由 PC 手动下载/打标，不阻塞现有流程。

## 暂停 / 不排期

- 手机端「桌面打标」入口（M1）与 `ai_tagging` 表设计：2026-12-20 用户改主意，暂停、不排期；
  手机不再上传图片给 PC 计算。旧 M0 服务仅作历史/备用保留。

## 已完成（入口）

已完成功能的“怎么用 / 为什么这样设计 / 如何验证”不再混在本文件里，见：

- [Android 功能总览](features.md)
- [收藏 / Danbooru 账号 / 同步 / 核对设计](spec/favorites.md)
- [规格目录](spec/README.md) · [ADR 决策日志](decisions.md)
- [旧 Todo 归档](todo-archive-2026-12-21.md)（保留逐项实现与真机验证记录）
