# AGENTS.md

Nexus 是一个 Android 原生应用：**手机上的完整媒体库节点**（扫描 / 哈希 / 打标 / 搜索 / 下载 / 做种全部在手机上）。
当前只做 Android（AOSP），minSdk 31，包名 `io.github.universalprogressions.nexus`。

设计文档在 [`docs/`](docs/README.md)。**动手写代码前先读 [`docs/README.md`](docs/README.md) 的「已定决策」表**，
它是所有实现选择的权威来源；具体行为规格在 [`docs/spec/`](docs/spec/README.md)。

---

## Vendored Repositories

本项目通过 `git subtree` 把外部仓库 vendor 在 [`repos/`](repos/) 下。

- **把 vendored 仓库当作只读参考材料**，不是应用代码。
- 写相关功能时，**优先参考 `repos/` 里的真实实现**，不要靠猜测或网络搜索。
- **不要编辑 `repos/` 下的任何文件**，除非明确被要求。
- **不要从 `repos/` import 任何东西**，它也不参与 Gradle 构建。应用代码只依赖正常的 Gradle 依赖。

### 更新 vendored 仓库

```bash
git subtree pull --prefix=repos/gallery-dl https://github.com/mikf/gallery-dl.git master --squash
git subtree pull --prefix=repos/nhentai https://github.com/DiamondMiner88/nhentai.git main --squash
```

### `repos/gallery-dl`

[gallery-dl](https://github.com/mikf/gallery-dl) 的 Python 源码（GPL-2.0），本项目的**行为参考**。
我们的 Kotlin 复刻版在 [`core/gallerydl/`](core/gallerydl/)。

**写 Danbooru / 提取器相关代码时，先读这些位置：**

| 位置 | 内容 |
|---|---|
| `repos/gallery-dl/gallery_dl/extractor/danbooru.py` | 本项目当前唯一在实现的站点 |
| `repos/gallery-dl/gallery_dl/extractor/common.py` | 提取器基类：`items()` / `images` / `metadata` 的契约 |
| `repos/gallery-dl/gallery_dl/extractor/` | 其他站点的实现，未来按需参考 |
| `repos/gallery-dl/test/` | 上游的行为测试，可当规格用 |

> ⚠️ 上游是 GPL-2.0 的 Python 代码，我们是**独立实现的 Kotlin 复刻版**。
> **不要逐行翻译或复制粘贴上游代码** —— 参考它的*行为*（URL 规则、API 字段、错误处理），
> 用 Kotlin 的惯用写法重新表达。署名声明见 [`NOTICE`](NOTICE)。
>
> 除了"独立实现"这个工程理由，还有许可证理由：上游是 **GPL-2.0-only**，本项目是
> **AGPL-3.0-or-later**（ADR-AND-032），两者**不兼容**。一旦把上游代码搬进 `core/`，
> 整个 APK 就没法合法分发。`repos/` 只当参考，永不同步进构建。
>
> 注意"逐行翻译"也算搬运：**翻译是演绎作品，不是原创**。受版权保护的是表达
> （变量名、控制流结构、错误处理顺序），不受保护的是行为（URL 规则、字段语义、
> 错误码）—— 所以照 [`docs/spec/gallerydl.md`](docs/spec/gallerydl.md) 那种
> **行为规格**来写，才是合法且正确的那条路。

### `repos/nhentai`

[DiamondMiner88/nhentai](https://github.com/DiamondMiner88/nhentai) 的 TypeScript 源码（**MIT**），
同样是**行为参考**。我们的 Kotlin 重写在 [`core/nhentai/`](core/nhentai/)。

**写 nhentai 相关代码时，先读这些位置：**

| 位置 | 内容 |
|---|---|
| `repos/nhentai/src/api.ts` | API 入口：`fetchDoujin`、错误包装 |
| `repos/nhentai/src/apitypes.ts` | 响应字段定义 |
| `repos/nhentai/src/image.ts` | **图片 URL 构造规则**（`media_id` 不是 `gallery_id`） |
| `repos/nhentai/src/constants.ts` | 主机与 API 根常量 |
| `repos/nhentai/src/doujin.ts` | 字段映射与标题三态 |

> 逐功能的来源对照与「未实现列表」见 [`docs/spec/nhentai.md`](docs/spec/nhentai.md) §0。
> 同样的规矩：参考行为，不逐行翻译；必要处注释 `行为依据：repos/nhentai/...`。
> MIT 许可证比 GPL 宽松，但仍**必须**保留版权与许可声明。

---

## 工程约定

### 模块结构

```
app/                 ← 装配：Application、MainActivity、导航、DI
core/*               ← 纯 Kotlin 优先，可单测
feature/*            ← UI 功能，互不依赖
service/             ← 前台服务、WorkManager、BT 进程托管
bt/                  ← Go BT sidecar（独立 module，不在 Gradle 里）
spike/               ← 临时验证模块（当前：sqldelight），不发布
repos/               ← vendored 参考源码，不参与构建
docs/                ← 设计文档
```

依赖方向：`app → feature:* → core:*`，`app → service → core:*`。
**`feature:*` 之间不互相依赖；`core:*` 不依赖 `feature:*`。**

### 一些硬性约束

- `core/model`、`core/common` 是**纯 Kotlin**，不依赖 Android SDK（方便 JVM 单测）。
- 数据库只用 **SQLDelight**，不用 Room（见 ADR-AND-021）。`.sq` 是权威 schema。
- UI 只用 **Compose**，不用 XML 布局。**WebView 只有一个例外**：采集视图
  （`Route.Collect`，见 ADR-AND-019 的 2026-11-30 补记）——它渲染第三方站点、
  用来把内容收进库，**不承担主 UI、不替代 Compose 界面**。
- 哈希用 Kotlin `MessageDigest` 的 SHA-256（ADR-AND-014）。
- 版本集中在 `gradle/libs.versions.toml`，**不要随手升级 AGP / Kotlin / Compose**。

---

## 构建与验证

```bash
./gradlew :app:assembleDebug          # 构建 APK（热缓存下约 5 秒）
./gradlew test                        # 全部 JVM 单测（约 11 秒）
./gradlew :core:gallerydl:test        # 单模块单测
```

产物：`app/build/outputs/apk/debug/app-debug.apk`

改动后至少跑一遍对应的单测；UI 改动用真机验证（见下）。

### 联网测试要单独跑

`DanbooruEndToEndTest` 会**真的访问** danbooru.donmai.us（拉整棵树 + 逐张下载，约 50 秒，
客户端还有 1 秒节流）。它**不在默认 `test` 里** —— 否则每次改代码都多等一分钟，
而且网络一抖整条构建就红。

```bash
./gradlew :core:importer:networkTest                 # 无改动时 Gradle 判 UP-TO-DATE，约 1 秒返回
./gradlew :core:importer:networkTest --rerun-tasks    # 强制重跑
```

`core:gallerydl` 的 `LiveTreeSmokeTest` 同样默认不进 `test`，单独跑：

```bash
./gradlew :core:gallerydl:networkTest
```

它有自己的脏检查：只有 `core:importer` 及其依赖（gallerydl / hashing / database…）改了才会真跑。

### UI 测试

UI 行为规则与现有测试的对应关系见 [`docs/ui-test-map.md`](docs/ui-test-map.md)。

**不要在有真实数据的手机上运行 `./gradlew :app:connectedDebugAndroidTest`**：实测它的清理流程会卸载目标包，连带清空应用私有数据（数据库等）。`adb uninstall`、`pm clear` 同理。

Compose 仪器测试请用安全脚本（只覆盖安装、保留应用数据）：

```powershell
powershell -ExecutionPolicy Bypass -File scripts\run-ui-tests.ps1
# 只跑一个测试类:
powershell -ExecutionPolicy Bypass -File scripts\run-ui-tests.ps1 -TestClass *SearchOverlayTest*
```

脚本用 `adb install -r -t` 覆盖安装 app/test APK 后直接 `am instrument`；检测到 MIUI 的后台启动限制时，会临时把 `MIUIOP(10021)` 设为 `allow` 并在结束后恢复。需要完全隔离时，用模拟器或独立的测试设备。单独跑 `./gradlew test` 是纯 JVM，不接触设备数据。

## 这台机器上的环境

| 项 | 值 |
|---|---|
| Android SDK | `C:\Users\GF\AppData\Local\Android\Sdk`（同样写在 `local.properties` 的 `sdk.dir`） |
| JDK | `C:\Program Files\Eclipse Adoptium\jdk-25.0.3.9-hotspot`（`JAVA_HOME` 已指向它） |
| adb | `<SDK>\platform-tools\adb.exe` —— **不在 PATH 上**，必须用全路径 |
| Gradle | wrapper 固定 9.6.0，分发包与依赖缓存都是热的 |

> [!IMPORTANT]
> **Gradle 必须能写工作区之外的两个目录**：`~/.gradle`（缓存、锁文件、daemon 注册表）
> 和 `~/.android`（调试签名）。
>
> 如果外层给的文件权限只覆盖工作区，构建会直接失败在
> `gradle-9.6.0-bin.zip.lck (Access is denied)` 上 —— 不是代码问题，是沙箱太紧。

### 真机验证闭环

没有 Compose Preview 时，用 adb 走完整闭环；截图可以直接当验收依据：

```powershell
$adb = "$env:LOCALAPPDATA\Android\Sdk\platform-tools\adb.exe"
$pkg = "io.github.universalprogressions.nexus"

& $adb install -r app\build\outputs\apk\debug\app-debug.apk
& $adb shell am force-stop $pkg
& $adb shell am start -n "$pkg/.MainActivity"
& $adb shell screencap -p /sdcard/s.png ; & $adb pull /sdcard/s.png shot.png
& $adb logcat -d | Select-String "FATAL EXCEPTION"     # 确认没崩
```

模拟操作：`adb shell input tap X Y`、`input text "..."`、`input keyevent 4`（返回）。

**控件坐标不要按截图比例估** —— 用 `adb shell uiautomator dump` + `adb pull`
拿实时 bounds，再点。估出来的坐标经常差几十像素，点到别的控件上。

### 两个踩过的坑

- **别用 `Select-Object -First N` 接 Gradle 的输出**。它会提前关闭管道、把 gradle
  进程一起掐掉，结果是「装了个半成品 APK」却以为构建成功。用 `-Last N`。
- 控制台默认代码页是 **936**：`Get-Content` 读 UTF-8 源文件会乱码，
  中文日志同样会糊。读文件加 `-Encoding utf8`。
