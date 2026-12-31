# JS 桥：@JavascriptInterface 方法被 R8 视为入口，显式保留避免被裁剪/重命名
-keepclassmembers class * {
    @android.webkit.JavascriptInterface <methods>;
}

# 壳内类仅由本应用与 Manifest 引用，保留类名便于崩溃栈定位
-keepnames class com.example.webappshell.** { *; }

# 可选依赖缺失时的告警抑制
-dontwarn androidx.webkit.**
