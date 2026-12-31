package com.example.webappshell;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.DownloadManager;
import android.content.ActivityNotFoundException;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.SystemClock;
import android.provider.MediaStore;
import android.util.Base64;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.webkit.CookieManager;
import android.webkit.DownloadListener;
import android.webkit.JavascriptInterface;
import android.webkit.MimeTypeMap;
import android.webkit.PermissionRequest;
import android.webkit.RenderProcessGoneDetail;
import android.webkit.URLUtil;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;
import android.widget.Toast;

import androidx.webkit.WebViewAssetLoader;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

public class MainActivity extends Activity {

    private static final int REQ_FILE_CHOOSER      = 1001;
    private static final int REQ_CAPTURE           = 1002;
    private static final int REQ_CAMERA_PERMISSION = 1003;

    /** 通过 WebViewAssetLoader 把 assets 暴露为 https 源，避免 file:// 的 CORS 限制 */
    private static final String ASSET_DOMAIN = "appassets.androidplatform.net";
    /** 文件模式下的默认首页 */
    private static final String DEFAULT_START_URL =
            "https://" + ASSET_DOMAIN + "/assets/index.html";

    /** 记录上次加载的内置页面指纹，换 HTML 重新打包后据此丢弃 WebView 旧缓存 */
    private static final String PREFS_SHELL   = "shell_state";
    private static final String KEY_PAGE_FP   = "page_fingerprint";

    private FrameLayout rootView;
    private WebView webView;
    private WebViewAssetLoader assetLoader;
    private ValueCallback<Uri[]> filePathCallback;

    /** 由 JS 桥 setNextFileName() 预设，下一次下载触发后即清空（一次性） */
    private volatile String pendingFileName = null;

    // 编译期功能开关：由 -Pfeatures 决定，关闭的能力在 R8 后连代码一起消失
    private static final boolean F_CAMERA   = BuildConfig.FEATURE_CAMERA;
    private static final boolean F_DOWNLOAD = BuildConfig.FEATURE_DOWNLOAD;
    private static final boolean F_FILES    = BuildConfig.FEATURE_FILES;
    private static final boolean F_LINKS    = BuildConfig.FEATURE_LINKS;

    /** auto：壳接管下载并按内容/地址去重；page：完全交给页面，壳不接管 */
    private static final boolean TAKE_OVER_DOWNLOAD =
            !"page".equalsIgnoreCase(BuildConfig.DOWNLOAD_MODE);
    /** 重复下载去重窗口（毫秒），0 关闭 */
    private static final long DEDUPE_MS = BuildConfig.DOWNLOAD_DEDUPE_MS;

    /** 最近一次放行的下载标识与时间，用于压掉页面自带逻辑重复触发的同一份下载 */
    private String lastSavedKey;
    private long lastSavedAt;

    /** 系统相机拍照的落盘位置（MediaStore 占位条目） */
    private Uri pendingCaptureUri;
    /** 等待相机权限结果的页面权限请求（getUserMedia） */
    private PermissionRequest pendingWebPermission;

    @SuppressLint({"SetJavaScriptEnabled", "AddJavascriptInterface"})
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        assetLoader = new WebViewAssetLoader.Builder()
                .addPathHandler("/assets/", new WebViewAssetLoader.AssetsPathHandler(this))
                .build();

        // 容器承载 WebView，渲染进程被回收时可整块替换
        rootView = new FrameLayout(this);
        setContentView(rootView, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        applySystemBarInsets(rootView);

        webView = newWebView();
        attachWebView();

        if (savedInstanceState != null) {
            webView.restoreState(savedInstanceState);
        } else {
            webView.loadUrl(resolveStartUrl());
        }
    }

    /** 创建 WebView 并完成全部配置；首屏与渲染进程重建共用这一份实现 */
    @SuppressLint({"SetJavaScriptEnabled", "AddJavascriptInterface"})
    private WebView newWebView() {
        WebView view = new WebView(this);

        // ---------- WebSettings ----------
        WebSettings s = view.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setDatabaseEnabled(true);
        s.setAllowFileAccess(true);
        s.setAllowContentAccess(true);
        s.setLoadWithOverviewMode(true);
        s.setUseWideViewPort(true);
        s.setSupportZoom(false);
        s.setBuiltInZoomControls(false);
        s.setMediaPlaybackRequiresUserGesture(false);
        s.setJavaScriptCanOpenWindowsAutomatically(true);
        s.setSupportMultipleWindows(false);
        s.setMixedContentMode(WebSettings.MIXED_CONTENT_ALWAYS_ALLOW);
        s.setCacheMode(WebSettings.LOAD_DEFAULT);

        CookieManager.getInstance().setAcceptCookie(true);
        CookieManager.getInstance().setAcceptThirdPartyCookies(view, true);

        // ---------- JS 桥：下载 / 自定义文件名 ----------
        view.addJavascriptInterface(new Bridge(), "AndroidBridge");

        // ---------- 内部页面加载 ----------
        view.setWebViewClient(new WebViewClient() {
            @Override
            public WebResourceResponse shouldInterceptRequest(WebView v, WebResourceRequest request) {
                return assetLoader.shouldInterceptRequest(request.getUrl());
            }

            @Override
            public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest request) {
                return handleUrl(request.getUrl());
            }

            @Override
            public boolean onRenderProcessGone(WebView v, RenderProcessGoneDetail detail) {
                return recoverWebView(detail.didCrash());
            }
        });

        // ---------- 导入手机本地文件 / 拍照（<input type="file">） ----------
        view.setWebChromeClient(new WebChromeClient() {
            @Override
            public boolean onShowFileChooser(WebView v,
                                             ValueCallback<Uri[]> callback,
                                             FileChooserParams params) {
                if (!F_FILES) return false;
                if (filePathCallback != null) {
                    filePathCallback.onReceiveValue(null);
                }
                filePathCallback = callback;
                // capture 属性（如 accept="image/*" capture="environment"）直接唤起系统相机
                if (params.isCaptureEnabled() && startCameraCapture()) {
                    return true;
                }
                try {
                    startActivityForResult(params.createIntent(), REQ_FILE_CHOOSER);
                } catch (ActivityNotFoundException e) {
                    filePathCallback = null;
                    toast("设备上没有可用的文件选择器");
                    return false;
                }
                return true;
            }

            /** 页面调用 getUserMedia（扫码、拍照预览）时，WebView 默认拒绝，需代理为系统权限 */
            @Override
            public void onPermissionRequest(PermissionRequest request) {
                handleWebPermissionRequest(request);
            }

            @Override
            public void onPermissionRequestCanceled(PermissionRequest request) {
                if (pendingWebPermission == request) {
                    pendingWebPermission = null;
                }
            }
        });

        // ---------- 下载产生的文件（page 模式不接管，交给页面自己处理） ----------
        if (TAKE_OVER_DOWNLOAD && F_DOWNLOAD) {
            view.setDownloadListener(new DownloadListener() {
                @Override
                public void onDownloadStart(String url, String userAgent, String contentDisposition,
                                            String mimeType, long contentLength) {
                    // 优先消费预设文件名（一次性）
                    String custom = pendingFileName;
                    pendingFileName = null;
                    handleDownload(url, userAgent, contentDisposition, mimeType, custom);
                }
            });
        }

        resetCachedPageIfChanged(view);
        return view;
    }

    private void attachWebView() {
        rootView.addView(webView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
    }

    /**
     * 渲染进程崩溃或被系统回收：销毁旧 WebView 并重建，避免整个应用被系统杀掉。
     * 返回 true 表示已自行处理。
     */
    private boolean recoverWebView(boolean didCrash) {
        toast(didCrash ? "页面渲染异常，已重新加载" : "渲染进程被系统回收，已重新加载");
        if (webView != null) {
            rootView.removeView(webView);
            webView.destroy();
        }
        webView = newWebView();
        attachWebView();
        webView.loadUrl(resolveStartUrl());
        return true;
    }

    // ==================== 相机 / 扫码 ====================

    /**
     * WebView 的摄像头请求：只放行视频采集（扫码需要），其余资源一律拒绝。
     * 授予前必须让应用自身拿到 CAMERA 运行时权限，否则 Chromium 侧仍会失败。
     */
    private void handleWebPermissionRequest(PermissionRequest request) {
        if (!F_CAMERA) {
            request.deny();
            return;
        }
        boolean wantsCamera = false;
        for (String r : request.getResources()) {
            if (PermissionRequest.RESOURCE_VIDEO_CAPTURE.equals(r)) wantsCamera = true;
        }
        if (!wantsCamera) {
            request.deny();
            return;
        }
        if (checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
            request.grant(new String[]{PermissionRequest.RESOURCE_VIDEO_CAPTURE});
            return;
        }
        pendingWebPermission = request;
        requestPermissions(new String[]{Manifest.permission.CAMERA}, REQ_CAMERA_PERMISSION);
    }

    /** 用系统相机拍照并把结果直接回填给页面的 <input>，省掉选择器这一步 */
    private boolean startCameraCapture() {
        if (!F_CAMERA) return false;
        ContentValues values = new ContentValues();
        values.put(MediaStore.Images.Media.DISPLAY_NAME,
                "capture_" + System.currentTimeMillis() + ".jpg");
        values.put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg");
        values.put(MediaStore.Images.Media.RELATIVE_PATH,
                Environment.DIRECTORY_PICTURES + "/WebApp");
        values.put(MediaStore.Images.Media.IS_PENDING, 1);

        try {
            pendingCaptureUri = getContentResolver()
                    .insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values);
            if (pendingCaptureUri == null) return false;

            Intent intent = new Intent(MediaStore.ACTION_IMAGE_CAPTURE);
            intent.putExtra(MediaStore.EXTRA_OUTPUT, pendingCaptureUri);
            intent.addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                    | Intent.FLAG_GRANT_READ_URI_PERMISSION);
            startActivityForResult(intent, REQ_CAPTURE);
            return true;
        } catch (ActivityNotFoundException e) {
            discardCapture();  // 没有相机，回退到选择器
            return false;
        }
    }

    /** 拍照取消或失败时删掉占位条目，避免「相册里多一张空图」 */
    private void discardCapture() {
        if (pendingCaptureUri != null) {
            getContentResolver().delete(pendingCaptureUri, null, null);
            pendingCaptureUri = null;
        }
    }

    private void deliverCapture(Uri uri) {
        if (filePathCallback != null) {
            filePathCallback.onReceiveValue(uri == null ? null : new Uri[]{uri});
            filePathCallback = null;
        }
        pendingCaptureUri = null;
    }

    // ==================== 系统栏安全区 ====================

    /**
     * targetSdk ≥ 35 起系统强制边到边显示，按状态栏/导航栏/刘海高度给 WebView 留出安全区，
     * 避免页面顶部被状态栏遮挡、底部按钮压在导航条下。
     */
    private void applySystemBarInsets(View root) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return;
        root.setOnApplyWindowInsetsListener((v, insets) -> {
            android.graphics.Insets bars = insets.getInsets(
                    WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom);
            return insets;
        });
    }

    // ==================== 内置页面缓存 ====================

    /**
     * WebView 会把 appassets 的响应按启发式规则缓存，同一 URL 换了 HTML 也不会失效，
     * 表现为「装了新包还是旧页面」。这里按内置页面指纹判断，变了就清缓存，并禁用缓存读取。
     */
    private void resetCachedPageIfChanged(WebView view) {
        if (!DEFAULT_START_URL.equals(resolveStartUrl())) return; // URL 模式不动缓存
        view.getSettings().setCacheMode(WebSettings.LOAD_NO_CACHE);

        String fp = assetFingerprint();
        if (fp == null) return;
        SharedPreferences sp = getSharedPreferences(PREFS_SHELL, MODE_PRIVATE);
        if (!fp.equals(sp.getString(KEY_PAGE_FP, null))) {
            view.clearCache(true);
            sp.edit().putString(KEY_PAGE_FP, fp).apply();
        }
    }

    /** 内置 index.html 的轻量指纹：长度 + 全量哈希，页面只有几十 KB，开销可忽略 */
    private String assetFingerprint() {
        try (InputStream is = getAssets().open("index.html")) {
            byte[] buf = new byte[8192];
            long size = 0;
            int hash = 1;
            int n;
            while ((n = is.read(buf)) > 0) {
                size += n;
                for (int i = 0; i < n; i++) hash = 31 * hash + buf[i];
            }
            return size + "-" + hash;
        } catch (IOException e) {
            return null;
        }
    }

    // ==================== 起始 URL 解析 ====================

    /**
     * 优先读取 assets/start_url.txt（URL 模式，内容为 http(s) 地址）；
     * 若不存在则回退到内置 index.html（文件模式）。
     */
    private String resolveStartUrl() {
        try (InputStream is = getAssets().open("start_url.txt")) {
            byte[] buf = new byte[8192];
            int len = 0;
            int n;
            while ((n = is.read(buf, len, buf.length - len)) > 0) {
                len += n;
                if (len == buf.length) break; // 防御：URL 不可能这么长
            }
            if (len > 0) {
                String url = new String(buf, 0, len, StandardCharsets.UTF_8).trim();
                if (url.startsWith("http://") || url.startsWith("https://")) {
                    return url;
                }
            }
        } catch (Exception ignored) {
            // start_url.txt 不存在 → 文件模式
        }
        return DEFAULT_START_URL;
    }

    // ==================== 链接处理 ====================

    private boolean handleUrl(Uri uri) {
        String scheme = uri.getScheme();
        if (scheme == null) return false;
        if ("http".equals(scheme) || "https".equals(scheme)) {
            return false; // 内部/外部 http(s) 链接都留在 WebView 内浏览
        }
        if (!F_LINKS) return true; // 未启用外链支持：留在 WebView 内，不唤起其它应用
        try {
            startActivity(new Intent(Intent.ACTION_VIEW, uri));
        } catch (ActivityNotFoundException e) {
            toast("无法打开链接: " + uri);
        }
        return true;
    }

    // ==================== 下载分发 ====================

    /**
     * 仅 auto 模式需要：页面自带的浏览器式下载与壳的 DownloadListener 会针对同一次点击各触发一次，
     * 这里按标识 + 时间窗只放行第一次。page 模式下页面显式调用桥，重复即用户本意，一律放行。
     */
    private boolean isRepeated(String key) {
        if (!TAKE_OVER_DOWNLOAD || DEDUPE_MS <= 0) return false;
        long now = SystemClock.elapsedRealtime();
        boolean repeated = key.equals(lastSavedKey) && now - lastSavedAt < DEDUPE_MS;
        if (!repeated) {
            lastSavedKey = key;
            lastSavedAt = now;
        }
        return repeated;
    }

    /** 内容标识：长度 + 抽样哈希，避免对大文件做全量摘要 */
    private static String contentKey(byte[] data) {
        int hash = 1;
        int step = Math.max(1, data.length / 64);
        for (int i = 0; i < data.length; i += step) {
            hash = 31 * hash + data[i];
        }
        return "c:" + data.length + ":" + hash;
    }

    /** 下载能力被裁剪时的统一拦截，避免每个桥方法各写一遍 */
    private boolean downloadDisabled() {
        if (F_DOWNLOAD) return false;
        toast("当前安装包未启用下载能力");
        return true;
    }

    private void handleDownload(String url, String userAgent, String contentDisposition,
                                String mimeType, String customFileName) {
        if (url == null || downloadDisabled()) return;

        if (url.startsWith("blob:")) {
            fetchBlobViaJs(url, mimeType, customFileName);
            return;
        }
        if (url.startsWith("data:")) {
            saveDataUrl(url, customFileName);
            return;
        }
        downloadWithDownloadManager(url, userAgent, contentDisposition, mimeType, customFileName, null);
    }

    private void downloadWithDownloadManager(String url, String userAgent,
                                             String contentDisposition, String mimeType,
                                             String customFileName,
                                             Map<String, String> extraHeaders) {
        if (isRepeated("u:" + url)) return;
        String fileName = sanitizeFileName(customFileName);
        if (fileName == null) {
            fileName = sanitizeFileName(URLUtil.guessFileName(url, contentDisposition, mimeType));
        }
        if (fileName == null) {
            fileName = buildFileName(mimeType);
        }

        try {
            DownloadManager.Request req = new DownloadManager.Request(Uri.parse(url));
            if (mimeType != null && !mimeType.isEmpty()) req.setMimeType(mimeType);
            if (userAgent != null) req.addRequestHeader("User-Agent", userAgent);
            boolean cookieGiven = false;
            if (extraHeaders != null) {
                for (Map.Entry<String, String> h : extraHeaders.entrySet()) {
                    req.addRequestHeader(h.getKey(), h.getValue());
                    if ("cookie".equalsIgnoreCase(h.getKey())) cookieGiven = true;
                }
            }
            // DownloadManager 独立于 WebView，默认补上当前会话 Cookie，登录态下载才不会 401
            if (!cookieGiven) {
                String cookie = CookieManager.getInstance().getCookie(url);
                if (cookie != null && !cookie.isEmpty()) req.addRequestHeader("Cookie", cookie);
            }
            req.setNotificationVisibility(
                    DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED);
            req.setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, fileName);
            req.setTitle(fileName);
            req.setDescription("正在下载…");

            DownloadManager dm = (DownloadManager) getSystemService(Context.DOWNLOAD_SERVICE);
            if (dm == null) throw new IllegalStateException("DownloadManager 不可用");
            dm.enqueue(req);
            toast("已开始下载: " + fileName);
        } catch (Exception e) {
            // 兜底：交给系统浏览器下载
            try {
                startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url)));
            } catch (ActivityNotFoundException ex) {
                toast("下载失败: " + e.getMessage());
            }
        }
    }

    private void fetchBlobViaJs(String blobUrl, String mimeType, String customFileName) {
        String mime = (mimeType == null || mimeType.isEmpty()) ? "" : mimeType;
        String fname = (customFileName == null) ? "" : customFileName;
        String js = "(function(){"
                + "var x=new XMLHttpRequest();"
                + "x.open('GET'," + jsString(blobUrl) + ",true);"
                + "x.responseType='blob';"
                + "x.onload=function(){"
                + "  var fr=new FileReader();"
                + "  fr.onloadend=function(){"
                + "    var s=fr.result;var i=s.indexOf(',');"
                + "    AndroidBridge.onBlobReady(s.substring(i+1),"
                +                    jsString(mime) + "," + jsString(fname) + ");"
                + "  };"
                + "  fr.readAsDataURL(x.response);"
                + "};"
                + "x.onerror=function(){AndroidBridge.onBlobError('读取 blob 失败');};"
                + "x.send();"
                + "})();";
        webView.evaluateJavascript(js, null);
    }

    private void saveDataUrl(String dataUrl, String customFileName) {
        int comma = dataUrl.indexOf(',');
        if (comma < 0) { toast("无效的 data URL"); return; }
        String meta    = dataUrl.substring(5, comma);
        String payload = dataUrl.substring(comma + 1);
        String mime = meta.contains(";") ? meta.substring(0, meta.indexOf(';')) : meta;

        try {
            if (meta.contains(";base64")) {
                saveBytes(Base64.decode(payload, Base64.DEFAULT), mime, customFileName);
            } else {
                byte[] bytes = URLDecoder.decode(payload, "UTF-8")
                        .getBytes(StandardCharsets.UTF_8);
                saveBytes(bytes, mime, customFileName);
            }
        } catch (Exception e) {
            toast("数据解码失败: " + e.getMessage());
        }
    }

    // ==================== 保存到下载目录 ====================

    private void saveBytes(byte[] data, String mime, String customFileName) {
        if (isRepeated(contentKey(data))) return;
        String name = sanitizeFileName(customFileName);
        if (name == null) name = buildFileName(mime);
        // minSdk 29 起 MediaStore 全版本可用，无需再走外部存储写权限分支
        saveViaMediaStore(data, name, mime);
    }

    private void saveViaMediaStore(byte[] data, String name, String mime) {
        ContentValues values = new ContentValues();
        values.put(MediaStore.Downloads.DISPLAY_NAME, name);
        values.put(MediaStore.Downloads.MIME_TYPE,
                (mime == null || mime.isEmpty()) ? "application/octet-stream" : mime);
        values.put(MediaStore.Downloads.IS_PENDING, 1);

        try {
            Uri item = getContentResolver()
                    .insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values);
            if (item == null) throw new IllegalStateException("无法创建文件条目");
            try (OutputStream os = getContentResolver().openOutputStream(item)) {
                if (os == null) throw new IllegalStateException("无法打开输出流");
                os.write(data);
            }
            values.clear();
            values.put(MediaStore.Downloads.IS_PENDING, 0);
            getContentResolver().update(item, values, null, null);
            toast("已保存到「下载」目录: " + name);
        } catch (Exception e) {
            toast("保存失败: " + e.getMessage());
        }
    }

    private String buildFileName(String mime) {
        String ext = MimeTypeMap.getSingleton().getExtensionFromMimeType(mime);
        if (ext == null || ext.isEmpty()) ext = "bin";
        String stamp = new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(new Date());
        return "webapp_" + stamp + "." + ext;
    }

    /** 解析调用方请求头：只保留合法名称与不含换行的值，避免请求头注入 */
    private Map<String, String> parseHeaders(String json) {
        if (json == null || json.trim().isEmpty()) return null;
        try {
            JSONObject obj = new JSONObject(json);
            Map<String, String> headers = new LinkedHashMap<>();
            for (Iterator<String> it = obj.keys(); it.hasNext(); ) {
                String name = it.next();
                String value = obj.optString(name, "");
                if (name.matches("[A-Za-z0-9-]{1,64}") && !value.matches(".*[\\r\\n].*")) {
                    headers.put(name, value);
                }
            }
            return headers.isEmpty() ? null : headers;
        } catch (JSONException e) {
            toast("headers 需为 JSON 对象");
            return null;
        }
    }

    /**
     * 清洗文件名：去除路径分隔符/非法字符/首尾空白与前导点，限制长度。
     * 空或非法 → 返回 null 让调用方回退到默认命名。
     */
    private static String sanitizeFileName(String name) {
        if (name == null) return null;
        name = name.trim();
        if (name.isEmpty()) return null;

        name = name.replace('\\', '_').replace('/', '_');
        name = name.replaceAll("[<>:\"|?*\\x00-\\x1F]", "_");

        while (name.startsWith(".") || name.startsWith(" ")) {
            name = name.substring(1);
        }
        while (name.endsWith(" ") || name.endsWith(".")) {
            if (name.isEmpty()) break;
            name = name.substring(0, name.length() - 1);
        }
        if (name.isEmpty()) return null;

        if (name.length() > 180) {
            int dot = name.lastIndexOf('.');
            String ext = (dot > 0) ? name.substring(dot) : "";
            if (ext.length() > 20) ext = "";
            name = name.substring(0, 180 - ext.length()) + ext;
        }
        return name;
    }

    // ==================== JS 桥 ====================

    private class Bridge {

        /**
         * 预设下一次下载的文件名（一次性）。
         * 适用于 <a download>、blob:、data:、普通 http(s) 等任意触发路径。
         */
        @JavascriptInterface
        public void setNextFileName(String fileName) {
            if (downloadDisabled()) return;
            if (!TAKE_OVER_DOWNLOAD) {
                // page 模式壳不接管下载，预设在下次 auto 构建里才有意义
                toast("page 模式不接管下载，请在调用时直接传文件名");
                return;
            }
            pendingFileName = fileName;
        }

        /**
         * startDownload 的三参简写：不带自定义请求头。
         * @param url      下载地址，仅 http(s)
         * @param fileName 期望的文件名，可传 null/"" 走默认推断
         * @param mimeType MIME 类型，可传 null/"" 由服务端决定
         */
        @JavascriptInterface
        public void download(String url, String fileName, String mimeType) {
            if (downloadDisabled()) return;
            startDownload(url, fileName, mimeType, null);
        }

        /**
         * 大文件 / 受保护资源：把 URL 直接交给系统 DownloadManager，不经过 Base64。
         * 会带上 WebView 当前会话的 Cookie，也可自行补请求头。
         * @param url         仅支持 http(s)
         * @param fileName    期望的文件名，可传 null/"" 走默认推断
         * @param mimeType    MIME 类型，可传 null/"" 由服务端决定
         * @param headersJson 请求头 JSON，如 {"Authorization":"Bearer ..."}，可传 null
         */
        @JavascriptInterface
        public void startDownload(String url, String fileName, String mimeType, String headersJson) {
            if (url == null || url.isEmpty() || downloadDisabled()) return;
            if (!url.startsWith("http://") && !url.startsWith("https://")) {
                toast("startDownload 仅支持 http(s)，内存数据请用 saveBase64");
                return;
            }
            final String fname = (fileName == null || fileName.trim().isEmpty()) ? null : fileName;
            final String mime  = (mimeType == null || mimeType.trim().isEmpty()) ? null : mimeType;
            final Map<String, String> headers = parseHeaders(headersJson);
            runOnUiThread(() -> downloadWithDownloadManager(url, null, null, mime, fname, headers));
        }

        /**
         * 直接保存 Base64 数据为文件（绕过 URL 下载流程）。
         * @param base64   不含 data: 前缀的纯 Base64 内容
         * @param fileName 期望的文件名，可传 null/"" 走时间戳默认名
         * @param mime     MIME 类型，用于推断扩展名
         */
        @JavascriptInterface
        public void saveBase64(String base64, String fileName, String mime) {
            if (base64 == null || downloadDisabled()) return;
            final String fname = (fileName == null || fileName.trim().isEmpty()) ? null : fileName;
            final String fmime = (mime == null || mime.trim().isEmpty()) ? null : mime;
            runOnUiThread(() -> {
                try {
                    saveBytes(Base64.decode(base64, Base64.DEFAULT), fmime, fname);
                } catch (IllegalArgumentException e) {
                    toast("数据解码失败");
                }
            });
        }

        // ---- blob: 下载回调（内部使用） ----

        @JavascriptInterface
        public void onBlobReady(String base64, String mime, String fileName) {
            final String fname = (fileName == null || fileName.isEmpty()) ? null : fileName;
            runOnUiThread(() -> {
                try {
                    saveBytes(Base64.decode(base64, Base64.DEFAULT), mime, fname);
                } catch (IllegalArgumentException e) {
                    toast("数据解码失败");
                }
            });
        }

        @JavascriptInterface
        public void onBlobError(String message) {
            runOnUiThread(() -> toast("下载失败: " + message));
        }
    }

    // ==================== 生命周期 / 工具 ====================

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        if (requestCode == REQ_CAPTURE) {
            if (resultCode == Activity.RESULT_OK && pendingCaptureUri != null) {
                ContentValues done = new ContentValues();
                done.put(MediaStore.Images.Media.IS_PENDING, 0);
                getContentResolver().update(pendingCaptureUri, done, null, null);
                deliverCapture(pendingCaptureUri);
            } else {
                discardCapture();
                deliverCapture(null);
            }
            return;
        }
        if (requestCode == REQ_FILE_CHOOSER) {
            if (filePathCallback != null) {
                Uri[] result = null;
                if (resultCode == Activity.RESULT_OK) {
                    result = WebChromeClient.FileChooserParams
                            .parseResult(resultCode, data);
                }
                filePathCallback.onReceiveValue(result);
                filePathCallback = null;
            }
            return;
        }
        super.onActivityResult(requestCode, resultCode, data);
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions,
                                           int[] grantResults) {
        if (requestCode == REQ_CAMERA_PERMISSION) {
            boolean granted = grantResults.length > 0
                    && grantResults[0] == PackageManager.PERMISSION_GRANTED;
            if (pendingWebPermission != null) {
                if (granted) {
                    pendingWebPermission.grant(new String[]{PermissionRequest.RESOURCE_VIDEO_CAPTURE});
                } else {
                    pendingWebPermission.deny();
                }
                pendingWebPermission = null;
            }
            if (!granted) toast("未授予相机权限，扫码/拍照不可用");
            return;
        }
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
    }

    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        if (keyCode == KeyEvent.KEYCODE_BACK && webView != null && webView.canGoBack()) {
            webView.goBack();
            return true;
        }
        return super.onKeyDown(keyCode, event);
    }

    @Override
    protected void onSaveInstanceState(Bundle outState) {
        super.onSaveInstanceState(outState);
        if (webView != null) webView.saveState(outState);
    }

    @Override
    protected void onPause() {
        if (webView != null) webView.onPause();
        super.onPause();
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (webView != null) webView.onResume();
    }

    @Override
    protected void onDestroy() {
        if (webView != null) {
            webView.stopLoading();
            webView.loadUrl("about:blank");
            webView.clearHistory();
            webView.removeAllViews();
            webView.destroy();
            webView = null;
        }
        super.onDestroy();
    }

    private void toast(String msg) {
        runOnUiThread(() ->
                Toast.makeText(MainActivity.this, msg, Toast.LENGTH_SHORT).show());
    }

    private static String jsString(String s) {
        StringBuilder sb = new StringBuilder("'");
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '\\': sb.append("\\\\"); break;
                case '\'': sb.append("\\'");  break;
                case '\n': sb.append("\\n");  break;
                case '\r': sb.append("\\r");  break;
                case '\u2028': sb.append("\\u2028"); break;
                case '\u2029': sb.append("\\u2029"); break;
                default: sb.append(c);
            }
        }
        return sb.append("'").toString();
    }
}