# 安全（宏观）

> 状态：v1 · 2026-10-31 · 不写 DDL
> 相关：[runtime.md](../runtime.md) · [backup.md](backup.md)

## 1. 威胁模型

- 手机丢失/被盗；
- 同一局域网的其他设备；
- 恶意 App 尝试访问本地 HTTP；
- 公开做种暴露 IP；
- 备份介质丢失；
- 供应链（依赖、APK 签名）。

## 2. 本地 HTTP（Kotlin 核心 / BT sidecar）

- 只绑 `127.0.0.1`；
- 随机 token，写 app 私有目录；
- 请求带 `X-Nexus-Token` 或 HttpOnly cookie；
- 校验 `Host`，防 DNS rebinding；
- 不开 `Access-Control-Allow-Origin: *`；
- BT sidecar 同样 token；
- 只允许本机 UI 调用；不暴露到 LAN，除非用户显式开启 host 模式。

## 3. LAN host（后置）

- 默认关闭；
- 开启时：密码/配对码 + 只读优先；
- 写操作需要显式授权；
- TLS 可选（自签/局域网）；
- mDNS 发现，配对后记住设备；
- 可随时吊销。

## 4. Android 权限

- `MANAGE_EXTERNAL_STORAGE` 很强：只在用户明确授权后使用；
- 不把任意路径暴露给不可信输入；
- Compose UI 是唯一入口，没有 WebView/JS bridge；
- 分享/Intent 只接受白名单 URL；
- 删除文件只针对 managed，且二次确认。

## 5. 凭据

- Danbooru API key 存 app 私有存储（EncryptedSharedPreferences/Keystore 可选）；
- 不进日志、不进备份明文；
- 截图/错误报告不带凭据；
- 用户可随时清除。

## 6. BT

- 公开做种暴露 IP，UI 要说明；
- 私有 torrent 可选；
- DHT/PEX/LSD 可关；
- 分享内容仅限用户有权分发的内容；
- 不默认开公网端口映射。

## 7. 备份

- 只读 API；
- token/配对；
- 可选加密；
- 备份介质由用户保管。

## 8. 数据与设备

- Android FBE 保护静态数据；
- 无远程擦除；
- DB 是否加密仍是待定（open-questions 14）；
- 日志脱敏，request_id 关联。

## 9. 分发

- GitHub Releases 签名 APK；
- 校验签名/哈希；
- 不使用 Play Services；
- F-Droid 可选。

## 10. 检查清单

- [ ] 本地端口只绑 loopback
- [ ] token 随机且不外泄
- [ ] Host 校验
- [ ] 无 CORS *
- [ ] 凭据不进日志/备份
- [ ] 删除 managed 二次确认
- [ ] 公开做种提示
- [ ] APK 签名校验
