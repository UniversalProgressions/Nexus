# 待定问题

> 状态：2026-10-31 · 已答的标为「已定」，剩下的才是待定。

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
17. ~~OEM 测试矩阵~~ **延后**：小米/华为/OPPO/vivo 的权限入口和杀后台策略，等有真机再测。

## 关于「Share/Intent 冷启动」

场景：你在 Chrome 里看到一张图，点「分享」→ 选 Nexus。此时 Nexus 可能**根本没在运行**。

Android 会用一个 `Intent` 启动我们的 Activity：

- `ACTION_SEND` + `EXTRA_TEXT`（URL），或
- `ACTION_VIEW` + `intent.data`（URL）。

App 要在 `onCreate`/`onNewIntent` 里读这个 URL；如果进程是冷启动的，还要先把前台服务/下载队列拉起来，再把 URL 入队。**「冷启动」就是指「App 没在运行，被 Intent 拉起来」这个情况。**

需要你定的是交互：直接入队并通知，还是先打开 App 显示「下载这个？」让你确认。我倾向**先确认**，避免误分享就下载。
