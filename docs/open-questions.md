# 待定问题（2026-10-31 历史记录）

> 状态：2026-10-31 · 已答的标为「已定」，剩下的才是待定。
> **注意：这是旧待定记录，部分问题后来已在实现/决策中解决。** 当前功能见
> [features.md](features.md)，当前真正待做与候补见 [todo.md](todo.md)。

## 已定

1. **做种策略**：**长期**。用 `specialUse` 前台服务，Wi-Fi + 充电，上传限速；`specialUse` 不受 `dataSync` 6h 限制，但仍受 Doze/OEM/系统回收影响。
2. **FGS 类型**：优先 `specialUse`；短任务可用 `dataSync`；Android 15 的 6h 上限只影响 `dataSync`，长任务走 `specialUse` + `onTimeout` 兜底。
3. **库目录**：**不复制**；就地索引；用户移动的是**整个 Work 文件夹**，App 只更新 location（跨卷时复制+校验+删源）。
4. **DB 快照**：**不做自动快照**；DB 损坏时提供「重建」：重扫文件、重建 asset/location；手动标签/作品/集合会丢（见下方待定 17）。
5. ~~应用内 WebView~~ **不做**（至少现在）；原生 Compose 足够，WebView 没有复用价值。
6. **缩略图**：优先用系统 API（`ThumbnailUtils` / `ContentResolver.loadThumbnail`），自己缓存；不引入 ffmpeg；系统不支持的格式以后再说。
7. **F-Droid**：可选；**GitHub Releases 为主**；如果 F-Droid 对全文件权限太麻烦，就不上。
8. ~~旧 Go 核心/gallerydl~~ **已定**：不迁移、不双维护；旧仓库只作行为参考，迁移完成后删除。
9. ~~迁移期策略~~ **已定**：不在旧工作区写 Android 代码；以 spec 文档为规格；旧测试若保留副本可参考。

## 待定

10. **备份协议**：手机跑 HTTP 让桌面拉，还是桌面读 OTG？配对/鉴权怎么做？（放到备份阶段再定）
11. **Share/Intent 冷启动**：分享进来时先入队还是先弹确认？（见下方说明）
12. **UI 信息架构**：库/搜索/标签/作品/集合的导航与手势细节。
13. **DB 用户数据导出**：既然不做快照，是否至少把手动标签/作品/集合导出成 JSON，避免重建时全丢？
14. **DB/导出加密**：是否需要（个人设备、本地存储）。
15. **多用户/工作资料**：是否支持 Android 多用户或工作 profile。
16. **播放器**：Media3 够不够（字幕/编码），要不要 mpv。
   → 与 22 相关：音视频查看器会直接决定这个答案。
17. ~~OEM 测试矩阵~~ **延后**：小米/华为/OPPO/vivo 的权限入口和杀后台策略，等有真机再测。

18. ~~`core:storage` 的 SAF backend~~ **已定（消解）**：库根改为真实路径 + `MANAGE_EXTERNAL_STORAGE`（ADR-AND-027），不引入 `SafStorage`；[spec/core-storage.md](spec/core-storage.md) §2「只做 `FileStorage`」的结论**继续成立**，`Storage` 接口不需要改。
19. ~~撞名回退的「内容不同」如何判定~~ **已定**：**比 sha256**。相同 → 幂等不写、只补 location；不同 → 回退 `{work_id}.{ext}`。撞名是异常路径，多一次全文件 hash 读取可接受（[spec/storage-layout.md](spec/storage-layout.md) §3.6）。
20. ~~`.nomedia` 子树继承~~ **已验证**（2026-11-01 · Xiaomi 2312CRAD3C / Android 14）。
    对照实验：同一个 jpg 放在 `/Download/nexuscontrol/`（无 `.nomedia`）会被索引，
    放在 `/Nexus/nhentai/111111/`（祖父目录有 `.nomedia`）不会。
    **结论：`.nomedia` 向子树继承，只在库根放一个就够。**
    注：更低 Android 版本未测（同一套 MediaProvider 逻辑，风险低）。
21. **作者合并后的展示归并**：磁盘不搬文件（[spec/storage-layout.md](spec/storage-layout.md) §4.6），靠 sidecar 的 `artist.aliased_to` 在展示层归并 —— 归并后搜索/筛选的 UI 细节未定。

22. **其它媒体类型的查看器**（已定方向，未实现）。见 [ui.md](ui.md) 「查看器」一节：    - **文本查看器**：通用文本阅读，**不是字幕专用**。
      前置缺口：`MediaKind` 没有 `Text`；`LibraryScanner` 不收文本扩展名。
    - **视频 / 音频查看器**：预留位置，用 Media3。扫描与 `MediaKind` 已支持，
      缺的是导入（只收图片）与查看器。
    - **交互要统一**：单击任意位置切沉浸、返回退出 —— 这套习惯应该抽成共享组件，
      而不是每个查看器各写一遍。

    **实现顺序（2026-11-01 定）**：

    ```
    Danbooru 导入  ← 下一步
       ↓
    遇到视频 post（MediaKind.Video 已预留）
       ↓
    实现视频查看器（Media3）
    ```

    **为什么先做 Danbooru 导入再做视频查看器**：需要真实数据才能确定设计。
    Danbooru 的 post 结构会回答几个直接影响查看器接口的问题：
    视频是独立 post 还是与图片同 post？`file_ext` 是 `mp4` 还是 `webm`？
    有没有 `ugoira`（帧序列转视频）？这些搞清楚之前写查看器是拍脑袋。

    **2026-12-06 已答**：有。Danbooru 的 ugoira 是**原 zip + `animation.json`**
    （逐帧图片 + 每帧延时，单位毫秒），不是视频。已按「下原 zip → 查看器读帧轮播」
    实现，见 [spec/gallerydl.md](spec/gallerydl.md) §5.1；音视频查看器本身仍未做。

    音频与文本查看器暂无明确的数据源驱动，等真需要时再说。

23. **minSdk 30 → 31（为了 AVIF）—— 已确认 A，2026-12-20 已实施**：minSdk 已升 31，
    AVIF 统一走 `ImageDecoder`。原讨论记录：Danbooru 已经有 AVIF 原图
    （`filetype:avif` 可搜到；例 post 12709327，1080×1920、166 KB，
    `file_url` 是 `.avif`，`large_file_url` 是 850px 的 sample **jpg**）。
    平台 AVIF 解码要 **Android 12（API 31）**；当前 minSdk 30 意味着 Android 11 上
    这些图会显示「无法显示」（扫描/导入其实已经收了 `avif` 扩展名）。
    选项：
    - **A. 升到 31**：最省事，放弃 Android 11；项目早期，代价最小；
    - B. 保留 30，带 libavif / Coil-avif 原生解码：多一套 native 库和构建；
    - C. 保留 30，AVIF 帖改下 sample jpg：丢原图（850px），不推荐。
    倾向 A，待确认。

## 关于「Share/Intent 冷启动」

场景：你在 Chrome 里看到一张图，点「分享」→ 选 Nexus。此时 Nexus 可能**根本没在运行**。

Android 会用一个 `Intent` 启动我们的 Activity：

- `ACTION_SEND` + `EXTRA_TEXT`（URL），或
- `ACTION_VIEW` + `intent.data`（URL）。

App 要在 `onCreate`/`onNewIntent` 里读这个 URL；如果进程是冷启动的，还要先把前台服务/下载队列拉起来，再把 URL 入队。**「冷启动」就是指「App 没在运行，被 Intent 拉起来」这个情况。**

需要你定的是交互：直接入队并通知，还是先打开 App 显示「下载这个？」让你确认。我倾向**先确认**，避免误分享就下载。
