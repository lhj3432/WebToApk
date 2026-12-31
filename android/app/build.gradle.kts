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

// ---------- 功能开关：-Pfeatures=camera,download,files,links | all | none ----------
val knownFeatures = listOf("camera", "download", "files", "links")
val enabledFeatures: Set<String> = run {
    val items = prop("features", "all").lowercase()
        .split(',', '+', ' ').map { it.trim() }.filter { it.isNotEmpty() }
    when {
        // auto：由 scripts/prepare-assets.sh 扫描页面后回填；万一没回填则保守全开
        items.isEmpty() || items.contains("all") || items.contains("auto") -> knownFeatures.toSet()
        items.contains("none") -> emptySet()
        else -> {
            val unknown = items - knownFeatures.toSet()
            if (unknown.isNotEmpty()) logger.warn("忽略未知功能开关 $unknown，可选：$knownFeatures")
            items.toSet()
        }
    }
}
fun feature(name: String) = enabledFeatures.contains(name)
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
        buildConfigField("boolean", "FEATURE_CAMERA", "${feature("camera")}")
        buildConfigField("boolean", "FEATURE_DOWNLOAD", "${feature("download")}")
        buildConfigField("boolean", "FEATURE_FILES", "${feature("files")}")
        buildConfigField("boolean", "FEATURE_LINKS", "${feature("links")}")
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
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.getByName("debug")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    packaging {
        resources.excludes += setOf(
            "META-INF/*.kotlin_module",
            "META-INF/LICENSE*",
            "META-INF/*.version",
            // Kotlin 反射元数据：本项目不用 kotlin-reflect，纯壳无需随包分发
            "kotlin/**"
        )
    }

    lint {
        abortOnError = false
    }
}

dependencies {
    implementation("androidx.webkit:webkit:1.18.0")
}

// 相机权限与 uses-feature 放在 src/camera/AndroidManifest.xml，仅在开启 camera 时参与合并
androidComponents {
    onVariants { variant ->
        if (feature("camera")) {
            variant.sources.manifests?.addStaticManifestFile("src/camera/AndroidManifest.xml")
        }
    }
}
