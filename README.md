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
| 内置能力 | 本地文件导入、系统下载、内部/外部链接浏览 |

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
| `build_target` | **主页来源**：填 HTML 文件路径（如 `todo/sample.html`）或 `http(s)://` 开头的 URL | `todo/sample.html` |
| `assets_dir` | 额外静态资源目录（**仅 HTML 文件模式生效**，URL 模式忽略） | 空 |
| `app_name` | 应用显示名称 | `App` |
| `package_name` | 应用包名 | `com.app.webapp` |
| `version_name` | 版本名 | `1.0.0` |
| `version_code` | 版本号（整数） | `1` |
| `icon_file` | 图标路径（png/jpg） | 空（系统默认图标） |
| `download_mode` | 下载处理方式：`auto` = 壳接管并自动去重；`page` = 页面自管，壳不接管 | `auto` |
| `download_dedupe_ms` | 重复下载去重窗口（毫秒），`0` 关闭 | `1500` |

### 构建目标示例

- **本地 HTML 文件**：`build_target = todo/sample.html`
- **在线网页**：`build_target = https://example.com/app`

构建完成后，在 **Artifacts** 中下载 `apk-<应用名>-<版本>.zip`，解压即得 APK。
或者直接在  **[release](https://github.com/lhj3432/WebToApk/releases)** 下载最新apk文件。


## 页面自带下载逻辑（替换 HTML 后必读）

壳层已统一接管下载，**页面不要再自己落盘一次**，否则同一次点击会存出两份文件。

### 默认行为（`download_mode = auto`）

- `<a download>`、`blob:`、`data:`、`fetch` + `createObjectURL` 等触发统一进壳的 `DownloadListener`，保存到系统「下载」目录。
- 壳按标识去重：同一 `http(s)` 地址、同一份二进制内容，在 `download_dedupe_ms` 窗口内只保存一次。页面自带逻辑与壳被同时触发时，最终也只有一个文件。
- 要自定义文件名，用 `AndroidBridge.setNextFileName('报表.xlsx')` 预设（一次性），或直接 `AndroidBridge.download(url, name, mime)`。
- 远程大文件不要 `fetch` → `saveBase64`（整包 Base64 会让内存翻倍），直接用 `AndroidBridge.startDownload(url, name, mime, headers)`。

### 推荐写法：一份逻辑 + 环境判断

```js
async function saveFile(blob, name) {
  if (window.AndroidBridge) {
    // 壳内：只走桥，不再 createObjectURL + click
    AndroidBridge.saveBase64(await blobToBase64(blob), name, blob.type);
    return;
  }
  // 浏览器内：原生下载兜底
  const a = document.createElement('a');
  a.href = URL.createObjectURL(blob);
  a.download = name;
  a.click();
  URL.revokeObjectURL(a.href);
}
```

### 完全交给页面（`download_mode = page`）

页面用 File System Access API 或自建下载中心自行落盘时，把 `download_mode` 设为 `page`：壳不再注册 `DownloadListener`，`AndroidBridge` 仍可用；此模式下 `blob:` / `data:` 的保存需页面自己处理。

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

- 默认输出 **debug 签名** 的 APK，可直接 `adb install` 或点击安装，无需额外配置。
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
| 通过手机自带的能力下载产生的文件 | `DownloadListener` → `DownloadManager`（http/https）；`blob:` / `data:` 通过 JS 桥 + `MediaStore` 保存到系统「下载」目录 |
| 页面自带下载与壳重复触发 | `auto` 模式按 URL / 内容在去重窗口内只保存一次；页面自行落盘时可切 `page` 模式关闭壳接管 |
| 相机预览 / 扫码 | `WebChromeClient.onPermissionRequest` 代理 `RESOURCE_VIDEO_CAPTURE`，先拿系统 `CAMERA` 运行时权限再授权给页面 |
| 系统相机拍照 | `<input capture>`：`MediaStore` 占位条目 + `ACTION_IMAGE_CAPTURE`，拍照结果直接回填 `<input>` |
| 浏览内部链接指向的网页内容 | `WebViewAssetLoader` 提供 `https://appassets.androidplatform.net/assets/...` 源，`shouldOverrideUrlLoading` 让 http/https 链接留在 WebView 内，非 http scheme 交给系统处理 |

### 下载文件自定义文件名

页面可通过以下方式指定下载文件名（优先级从高到低）：

| 方式 | 用法 | 适用场景 |
| --- | --- | --- |
| 直连下载 | `AndroidBridge.startDownload(url, 'name.ext', 'mime/type', headersJson)` | **远程大文件 / 需登录态**：URL 直接交给 `DownloadManager`，不经过 Base64，内存只占一份；自动带 WebView 会话 Cookie，可补 `{"Authorization":"Bearer ..."}` 等请求头 |
| 主动调用 | `AndroidBridge.download(url, 'name.ext', 'mime/type')` | 已知远程 URL，主动下载 |
| 直接保存 | `AndroidBridge.saveBase64(b64, 'name.ext', 'mime/type')` | 内容在 JS 内生成，最可控 |
| 预设名 | `AndroidBridge.setNextFileName('name.ext')` 后触发任意下载 | `<a download>`、`blob:`、`data:`、普通跳转下载 |

> `startDownload` 只接受 `http(s)`；`blob:` / `data:` 这类只在 JS 内存里存在的地址请用 `saveBase64`。

未指定时回退到原有逻辑：http(s) 从 `Content-Disposition`/URL 推断，`blob:`/`data:` 使用时间戳名 `webapp_<时间戳>.<ext>`。

所有传入的文件名都会经过清洗：移除 `/`、`\` 及 `<>:"|?*`、控制字符，去掉首尾空白与点，长度超过 180 字符时截断并保留扩展名。非法或清洗后为空则回退到默认命名。

## 本地调试

```bash
export ANDROID_HOME=/path/to/android-sdk
export HTML_FILE=todo/sample.html
bash scripts/prepare-assets.sh
cd android && ./gradlew assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
```