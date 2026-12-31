# HTML → APK 打包模板

把仓库中的任意 HTML文件(支持静态资源)/URL地址 打包成 **可安装的 Android 测试 APK**（armv7 / arm64 通用）。

## 推荐开源签名工具 - [篱签](https://github.com/jasper2580/liqian)

## 特性

| 项目 | 说明 |
| --- | --- |
| 应用名 | 可指定，默认 `App` |
| 包名 | 可指定，默认 `com.app.webapp` |
| 版本 | 可指定，默认 `1.0.0` / `versionCode = 1` |
| 图标 | 默认使用系统图标，可上传 png/jpg 自定义 |
| 签名 | 默认不配置正式签名，使用 debug keystore（可直接安装测试） |
| 架构 | 纯 WebView 壳无原生库，单个 APK 同时支持 armv7 与 arm64 |
| SDK | `compileSdk` / `targetSdk` = **37**（Android 17，平台 `android-37.0`），`minSdk` = 29（Android 10） |
| 内置能力 | 本地文件导入、页面保存落盘原语（`saveBase64` / `startDownload`）、内部/外部链接浏览、相机权限代理与拍照回填 |

## 构建环境（API 37 必需）

| 组件 | 版本 |
| --- | --- |
| AGP | 9.5.3（支持 API 37 的最低版本为 9.1.1） |
| Gradle | 9.9.4（wrapper 已内置，用 `./gradlew`） |
| JDK | 17 |
| SDK Platform | `platforms;android-37.0` |
| Build Tools | `37.0.0` |

> API 37 只发布次版本平台（`android-37.0` / `37.1` / `37.2`），不存在 `android-37`。
> 因此 `build.gradle.kts` 中除 `compileSdk = 37` 外必须设置 `compileSdkMinor = 0`，否则报
> `Failed to find target with hash string 'android-37'`。
>
> `minSdk = 29`：`blob:` / `data:` 保存统一走 `MediaStore.Downloads`，不再需要
> `WRITE_EXTERNAL_STORAGE` 与旧版外部存储分支（该权限在 Android 11+ 已失效）。

## 使用方式

进入仓库 **Actions → Build APK → Run workflow**，填写参数后运行。

| 参数 | 说明 | 默认值 |
| --- | --- | --- |
| `build_target` | **必填**：主页来源，填 HTML 文件路径（如 `todo/我的页面.html`）或 `http(s)://` 开头的 URL | 无（不填无法运行） |
| `assets_dir` | 额外静态资源目录（**仅 HTML 文件模式生效**，URL 模式忽略） | 空 |
| `app_name` | 应用显示名称 | `App` |
| `package_name` | 应用包名 | `com.app.webapp` |
| `version_name` | 版本名 | `1.0.0` |
| `version_code` | 版本号（整数） | `1` |
| `icon_file` | 图标路径（png/jpg） | 空（系统默认图标） |
| `features` | 可选能力：`auto` 按 HTML 自动推断、`all` 全开、`none` 仅浏览、或逗号列表 `camera,download,files,links` | `auto` |
| `download_mode` | 下载处理方式：`page` = 页面自管（默认，壳不接管）；`auto` = 壳接管并自动去重（兼容老页面） | `page` |
| `download_dedupe_ms` | 重复下载去重窗口（毫秒），`0` 关闭，**仅 `auto` 模式生效** | `1500` |

### 构建目标示例

- **本地 HTML 文件**：`build_target = todo/sample.html`
- **在线网页**：`build_target = https://example.com/app`

构建完成后，在 **Artifacts** 中下载 `apk-<应用名>-<版本>.zip`，解压即得 APK。
或者直接在  **[release](https://github.com/lhj3432/WebToApk/releases)** 下载最新apk文件。


## 功能开关与包体

壳只保留“通用适配”，能力按需装配：打包时用 `features` 选择，关掉的能力**连同代码、权限声明一起不进包**。

### 自动推断（默认 `features=auto`）

`scripts/prepare-assets.sh` 打包前扫一遍 HTML（含 `assets_dir` 里的 `.html`，最多 20 个），命中特征就开对应能力，不用手填：

| 页面里出现 | 开启 |
| --- | --- |
| `getUserMedia` / `mediaDevices` / `MediaStreamTrack` | `camera` |
| `type="file"` / `showOpenFilePicker` | `files` |
| `saveBase64` / `startDownload` / `AndroidBridge.download` / `setNextFileName` | `download` |
| `tel:` / `mailto:` / `weixin://` / `alipay:` / `intent://` / `market://` | `links` |

- 一个都没命中 → `none`（纯静态页，权限只剩 `INTERNET`）
- `build_target` 是 URL 时，打包前用 `curl` 抓首页源码（15s 超时、5MB 上限）和最多 3 个同源外链脚本一起推断；**抓不到、或抓到了但没有任何命中，一律回退 `all`**（线上页面可能是动态调用，不敢贸然关）
- `download_mode=auto`（壳接管下载）时强制带 `download`，否则监听器无处落盘
- 想强制全开或精确控制，直接传 `all` / `none` / `camera,files`

CI 日志里会打印一行 `::notice::功能开关=...（按页面特征推断）`，一眼能看出这份包带了什么。

| 开关 | 包含能力 | 关闭后 |
| --- | --- | --- |
| `camera` | `getUserMedia` 权限代理、`<input capture>` 唤起系统相机 | 清单里不再有 `CAMERA` 权限与相机 `uses-feature`；`getUserMedia` 直接被拒 |
| `download` | `saveBase64` / `startDownload` / `download` 桥、`auto` 模式的 `DownloadListener` | 桥调用提示“未启用下载能力”，页面无法落盘 |
| `files` | `<input type="file">` 的 SAF 选择器 | 文件选择器不弹出 |
| `links` | 非 http(s) 链接（`tel:`、`mailto:`、`weixin://` 等）交给系统 | 一律留在 WebView 内 |

```bash
./gradlew assembleRelease -Pfeatures=auto              # 按页面推断（脚本回填后的值）
./gradlew assembleRelease -Pfeatures=download,files    # 只保留下载与文件导入
./gradlew assembleRelease -Pfeatures=none              # 纯浏览，权限只剩 INTERNET
```

本地想复现 CI 的推断结果：

```bash
GITHUB_ENV=/tmp/env BUILD_TARGET=todo/sample.html bash scripts/prepare-assets.sh
grep FEATURES /tmp/env        # → FEATURES=camera,download,files
cd android && ./gradlew assembleRelease -Pfeatures=$(grep FEATURES /tmp/env | cut -d= -f2)
```

### 包体实测（同一份 83 KB 的 HTML）

| 构建方式 | APK |
| --- | --- |
| `assembleDebug`（未压缩，历史默认） | 3.47 MB |
| `assembleRelease`（R8 + 资源压缩） | 126 KB |
| `assembleRelease` + 排除 Kotlin 反射元数据 | **112 KB** |

体积几乎全部由构建方式决定（debug 会带上未裁剪的 Kotlin/AndroidX），开关本身在 R8 后只剩约 4 KB 差异：`features=all` 126.5 KB、`none` 122.8 KB。所以**默认构建已切到 release**，`features` 用来裁权限与行为，不是裁体积的主力。

## 下载 / 保存

**分工原则：保存什么、什么时候保存由页面决定；壳只提供两个“落盘原语”，默认不接管任何点击。**

默认 `download_mode = page`：壳不注册 `DownloadListener`，`<a download>`、`blob:`、`data:` 在 WebView 里不会自己出文件，页面不调用桥就不会有任何落盘。这样换 HTML 时不会出现“页面存一份、壳又存一份”。

### 页面侧统一入口（推荐写法）

一份逻辑同时适配 APK 与浏览器：

```js
async function saveFile(blob, name) {
  const buf = new Uint8Array(await blob.arrayBuffer());
  if (window.AndroidBridge) {
    let bin = '';
    buf.forEach(b => { bin += String.fromCharCode(b); });   // btoa 只吃 Latin-1，需先转二进制串
    AndroidBridge.saveBase64(btoa(bin), name, blob.type);   // 内容已在 JS 内 → 落盘
    return;
  }
  const a = document.createElement('a');                    // 浏览器内降级
  a.href = URL.createObjectURL(blob);
  a.download = name;
  a.click();
  URL.revokeObjectURL(a.href);
}
```

### 桥 API（通用原语）

| 场景 | 用法 |
| --- | --- |
| 内容已在 JS 内（文本 / Blob / DataURL / canvas 导出） | `AndroidBridge.saveBase64(b64, 'name.ext', 'mime')` |
| 远程文件，尤其**大文件或需登录态** | `AndroidBridge.startDownload(url, 'name.ext', 'mime', headersJson)` |
| 远程文件的简写 | `AndroidBridge.download(url, 'name.ext', 'mime')`，等价 `startDownload(url, name, mime, null)` |

- `startDownload` / `download` 只接受 `http(s)`；`blob:`、`data:` 这类只存在于 JS 内存的地址，请先自行转 Base64 再 `saveBase64`。
- 桥调用**不做去重**：同一份内容连点两次就是两个文件，防抖由页面自己控制。
- 文件名会统一清洗：去掉 `/ \ <>:"|?*` 与控制字符、首尾空白与点，超过 180 字符截断并保留扩展名；留空按 MIME 生成 `webapp_<时间戳>.<ext>`。
- 落盘位置：系统「下载」目录（`MediaStore.Downloads`），无需存储权限。

### 老页面兜底：`download_mode = auto`

换上的 HTML 仍大量使用 `<a download>` / `blob:` / `data:` 且不想改代码时，把 `download_mode` 设为 `auto`：壳注册 `DownloadListener` 接管这些点击，并按「URL / 内容 + `download_dedupe_ms` 窗口」去重，避免页面逻辑与壳各存一份。此模式下可用 `AndroidBridge.setNextFileName('name.ext')` 预设下一次下载的文件名（一次性）。

## 相机 / 扫码

**分工原则：相机、扫码等能力全部由 HTML 页面实现，壳只做通用适配**（申请系统权限、把权限结果透传给页面、回填拍照结果），不内置任何解码器或相机 UI。换 HTML 时只需页面自己实现功能，壳无需改动。

壳负责的三件事：

| 页面写法 | 壳的行为 |
| --- | --- |
| `getUserMedia({ video: ... })` | 代理成系统「相机」运行时权限，授予 `RESOURCE_VIDEO_CAPTURE`；拒绝或非视频资源一律 `deny()` |
| `<input type="file" accept="image/*" capture="environment">` | 直接唤起系统相机，拍完回填该 `<input>`（落盘 `Pictures/WebApp/`），无相机应用时回退文件选择器 |
| `<input type="file">`（无 capture） | 走 SAF 文件选择器 |

### 页面内扫码

`html5-qrcode`、`jsQR`、`ZXing-js` 都基于 `getUserMedia`，在 WebView 里默认被直接拒绝，现在由壳代理成系统权限。页面侧接法（以 html5-qrcode 为例）：

```js
new Html5Qrcode('reader').start(
  { facingMode: 'environment' },                       // 后置摄像头
  { fps: 10, qrbox: 250 },
  (text) => { console.log('扫码结果', text); },         // 命中即用
  () => {}                                            // 单帧未识别，忽略
);
```

- 首次调用弹系统「相机」授权框；拒绝后页面收到 `NotAllowedError`，再次触发会重新询问。
- 页面必须处于安全上下文：内置页面由 `https://appassets.androidplatform.net` 提供，天然满足；`file://` 打开不满足，`getUserMedia` 直接不可用。
- 只放行视频采集，麦克风等其它资源一律拒绝（语音输入等场景请自行在页面侧做降级）。

### 系统相机拍照

```html
<input type="file" accept="image/*" capture="environment" />
```

带 `capture` 时壳唤起系统相机，取消拍照不会留下空图。

### 为什么壳不内置原生扫码

曾实测接入 ML Kit `barcode-scanning` + CameraX：APK 从 3.5 MB 涨到 **10.9 MB**（裁剪到 armv7/arm64 并开 R8 后仍是三倍），解码器 so 与模型资源无法靠代码优化消除。对“换 HTML 就能出包”的模板来说，这部分体积只有少数页面用得上，因此收回为页面侧能力。

### 已知边界

- 无摄像头设备仍可安装（`uses-feature` 均声明为非必需），此时 `getUserMedia` 会失败、`capture` 回退为文件选择器。
- 页面用 `file://` 打开时无安全上下文，扫码类库不可用；请使用仓库默认的 `appassets.androidplatform.net` 内置页面。

## 关于签名

- 默认输出 **`release` 构建（R8 + 资源压缩）+ debug keystore 签名** 的 APK，可直接 `adb install` 或点击安装，无需额外配置。
- 如果你需要 **正式签名**，在 `android/app/build.gradle.kts` 的 `release` 中增加：

  ```kotlin
  signingConfigs {
      create("release") {
          storeFile = file(System.getenv("KEYSTORE_PATH") ?: "release.jks")
          storePassword = System.getenv("KEYSTORE_PASSWORD")
          keyAlias = System.getenv("KEY_ALIAS")
          keyPassword = System.getenv("KEY_PASSWORD")
      }
  }
  buildTypes { getByName("release") { signingConfig = signingConfigs.getByName("release") } }
  ```

  并在工作流中把 keystore 从 Secrets 还原，改为执行 `gradle assembleRelease`。
  不配置时 `assembleRelease` 会产出 `app-release-unsigned.apk`（需自行签名后才能安装）。

## 内置能力对应实现

| 需求 | 实现 |
| --- | --- |
| 导入手机本地共享目录中的文件 | `WebChromeClient.onShowFileChooser` → SAF 文件选择器；页面中 `<input type="file">` 直接可用 |
| 把页面产生的文件保存到手机 | 页面显式调用桥：`saveBase64`（内存数据）→ `MediaStore.Downloads`；`startDownload`（远程 URL）→ 系统 `DownloadManager` |
| 老页面 `<a download>` 点击无效 | 默认 `page` 不接管；切 `download_mode = auto` 由壳接管，并按 URL / 内容去重避免双份 |
| 相机预览 / 扫码 | `WebChromeClient.onPermissionRequest` 代理 `RESOURCE_VIDEO_CAPTURE`，先拿系统 `CAMERA` 运行时权限再授权给页面 |
| 系统相机拍照 | `<input capture>`：`MediaStore` 占位条目 + `ACTION_IMAGE_CAPTURE`，拍照结果直接回填 `<input>` |
| 浏览内部链接指向的网页内容 | `WebViewAssetLoader` 提供 `https://appassets.androidplatform.net/assets/...` 源，`shouldOverrideUrlLoading` 让 http/https 链接留在 WebView 内，非 http scheme 交给系统处理 |

### 下载文件自定义文件名

默认 `page` 模式下，页面通过桥调用时直接传文件名；`auto` 模式下还可用“预设名”配合浏览器式下载：

| 方式 | 用法 | 适用场景 |
| --- | --- | --- |
| 直连下载 | `AndroidBridge.startDownload(url, 'name.ext', 'mime/type', headersJson)` | **远程大文件 / 需登录态**：URL 直接交给 `DownloadManager`，不经过 Base64，内存只占一份；自动带 WebView 会话 Cookie，可补 `{"Authorization":"Bearer ..."}` 等请求头 |
| 主动调用 | `AndroidBridge.download(url, 'name.ext', 'mime/type')` | 已知远程 URL，主动下载 |
| 直接保存 | `AndroidBridge.saveBase64(b64, 'name.ext', 'mime/type')` | 内容在 JS 内生成，最可控 |
| 预设名 | `AndroidBridge.setNextFileName('name.ext')` 后触发任意下载 | 仅 `download_mode = auto`：页面沿用 `<a download>` 等浏览器写法时命名 |

> `startDownload` 只接受 `http(s)`；`blob:` / `data:` 这类只在 JS 内存里存在的地址请用 `saveBase64`。

未指定时回退到原有逻辑：http(s) 从 `Content-Disposition`/URL 推断，`blob:`/`data:` 使用时间戳名 `webapp_<时间戳>.<ext>`。

所有传入的文件名都会经过清洗：移除 `/`、`\` 及 `<>:"|?*`、控制字符，去掉首尾空白与点，长度超过 180 字符时截断并保留扩展名。非法或清洗后为空则回退到默认命名。

## 常见问题

**装了新包，页面还是旧的？**

内置页面由 `https://appassets.androidplatform.net/assets/index.html` 提供，WebView 会按启发式规则缓存它，URL 不变的话换了 HTML 也不会失效。壳现在启动时计算内置 `index.html` 的指纹（长度 + 全量哈希），与上次记录不一致就 `clearCache(true)`，同时在内置页面模式下禁用缓存读取（`LOAD_NO_CACHE`），正常升级即可看到新页面。

- URL 模式（`start_url.txt`）不动缓存策略，尊重站点的 `Cache-Control`，刷新逻辑交给页面
- 仍不生效时，可在系统设置里清应用数据（会一起清掉 `localStorage`，先备份）

**手动触发后，打出来的还是示例页？**

`build_target` 已改为必填（没有默认值），不填无法运行。构建日志开头会打印 `::notice::打包目标=...｜应用名=...｜版本=...`，若填的是 `todo/sample.html` 还会额外给一条 `::warning::`，先看这一行就能确认打的是不是你要的页面。

## 本地调试

```bash
export ANDROID_HOME=/path/to/android-sdk
export HTML_FILE=todo/sample.html
bash scripts/prepare-assets.sh
cd android && ./gradlew assembleRelease            # 与 CI 一致，体积最小
# 需要断点调试时：./gradlew assembleDebug（未压缩，体积大）
adb install -r app/build/outputs/apk/release/app-release.apk
```