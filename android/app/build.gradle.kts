plugins {
    id("com.android.application")
}

fun prop(name: String, fallback: String): String =
    (project.findProperty(name) as String?)?.takeIf { it.isNotBlank() } ?: fallback

val appId        = prop("appId", "com.example.webapp")
val appLabel     = prop("appLabel", "WebApp")
val versionNameV = prop("versionName", "1.0.0")
val versionCodeV = prop("versionCode", "1").toIntOrNull() ?: 1
val appIconRef   = prop("appIcon", "@android:drawable/sym_def_app_icon")
// 下载处理模式：auto = 壳接管并去重；page = 完全交给页面，壳不接管
val downloadMode = prop("downloadMode", "page").lowercase()
val dedupeMs     = prop("downloadDedupeMs", "1500").toLongOrNull() ?: 1500L

android {
    namespace = "com.example.webappshell"
    compileSdk = 37
    // API 37 只发布了 37.0 / 37.1 / 37.2 等次版本平台，必须显式指定次版本
    compileSdkMinor = 0

    defaultConfig {
        applicationId = appId
        minSdk = 29
        targetSdk = 37
        versionCode = versionCodeV
        versionName = versionNameV

        manifestPlaceholders["appLabel"] = appLabel
        manifestPlaceholders["appIcon"]  = appIconRef

        buildConfigField("String", "DOWNLOAD_MODE", "\"$downloadMode\"")
        buildConfigField("long", "DOWNLOAD_DEDUPE_MS", "${dedupeMs}L")
    }

    buildFeatures {
        buildConfig = true
    }

    buildTypes {
        getByName("debug") {
            isMinifyEnabled = false
            isDebuggable = true
            // 使用默认 debug keystore 自动签名，产物可直接安装
        }
        getByName("release") {
            isMinifyEnabled = false
            isShrinkResources = false
            // 不配置 signingConfig，产物为 app-release-unsigned.apk
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    packaging {
        resources.excludes += setOf("META-INF/*.kotlin_module", "META-INF/LICENSE*")
    }

    lint {
        abortOnError = false
    }
}

dependencies {
    implementation("androidx.webkit:webkit:1.18.0")
}