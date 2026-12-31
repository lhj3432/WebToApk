#!/usr/bin/env bash
set -euo pipefail

ROOT="${GITHUB_WORKSPACE:-$(pwd)}"
ASSETS_DIR="$ROOT/android/app/src/main/assets"
RES_DRAWABLE="$ROOT/android/app/src/main/res/drawable"

BUILD_TARGET="${BUILD_TARGET:-}"
if [[ -z "$BUILD_TARGET" ]]; then
  echo "::error::build_target 不能为空，请填写 HTML 文件路径（如 todo/我的页面.html）或 http(s) URL"
  exit 1
fi
EXTRA_ASSETS_DIR="${EXTRA_ASSETS_DIR:-}"
ICON_FILE="${ICON_FILE:-}"

echo "::notice::打包目标=$BUILD_TARGET｜应用名=${APP_NAME:-App}｜版本=${VERSION_NAME:-1.0.0}(${VERSION_CODE:-1})"
if [[ "$BUILD_TARGET" == "todo/sample.html" ]]; then
  echo "::warning::当前打包的是仓库示例页 todo/sample.html；如果你要打自己的页面，请在 build_target 里填它的路径"
fi

rm -rf "$ASSETS_DIR"
mkdir -p "$ASSETS_DIR"

# ---------- 判定模式：URL 或 HTML 文件 ----------
if [[ "$BUILD_TARGET" =~ ^https?:// ]]; then
  echo "::notice::URL 模式：$BUILD_TARGET"
  if [[ -n "$EXTRA_ASSETS_DIR" ]]; then
    echo "::warning::URL 模式下 assets_dir 将被忽略"
  fi
  # Java 侧读取此文件决定初始 URL
  printf '%s' "$BUILD_TARGET" > "$ASSETS_DIR/start_url.txt"

  # 抓一份首页源码，用于推测需要哪些能力；失败只是无法推断，不影响打包
  CRAWL_DIR=$(mktemp -d)
  CRAWL_HTML="$CRAWL_DIR/index.html"
  if curl -fsSL --max-time 15 --max-filesize 5000000 \
       -A "WebToApk-CI/1.0 (+https://github.com/lhj3432/WebToApk)" \
       "$BUILD_TARGET" -o "$CRAWL_HTML" 2>/dev/null && [[ -s "$CRAWL_HTML" ]]; then
    SIZE=$(wc -c < "$CRAWL_HTML")
    if [[ $SIZE -lt 1024 ]]; then HUMAN="${SIZE} B"; else HUMAN="$(( SIZE / 1024 )) KB"; fi
    echo "::notice::已抓取页面源码用于推断功能开关（$HUMAN）"
    # 同源外链脚本最多抓 3 个，超时/失败都不影响结果
    i=0
    while IFS= read -r src; do
      [[ $i -ge 3 ]] && break
      abs=$(python3 -c 'import sys,urllib.parse;print(urllib.parse.urljoin(sys.argv[1],sys.argv[2]))' "$BUILD_TARGET" "$src" 2>/dev/null || true)
      [[ -z "$abs" ]] && continue
      curl -fsSL --max-time 8 --max-filesize 5000000 "$abs" -o "$CRAWL_DIR/js_$i" 2>/dev/null || continue
      i=$((i+1))
    done < <(grep -oE '<script[^>]*src="[^"]+"' "$CRAWL_HTML" 2>/dev/null | sed -E 's/.*src="([^"]+)"/\1/' | head -6)
    [[ $i -gt 0 ]] && echo "::notice::另抓取 $i 个外链脚本参与推断"
  else
    echo "::warning::无法抓取页面源码，功能开关回退 all"
    rm -rf "$CRAWL_DIR"
    CRAWL_DIR=""
  fi
else
  echo "::notice::HTML 文件模式：$BUILD_TARGET"
  if [[ ! -f "$ROOT/$BUILD_TARGET" ]]; then
    echo "::error::找不到 HTML 文件: $BUILD_TARGET"
    exit 1
  fi
  cp "$ROOT/$BUILD_TARGET" "$ASSETS_DIR/index.html"

  if [[ -n "$EXTRA_ASSETS_DIR" ]]; then
    if [[ ! -d "$ROOT/$EXTRA_ASSETS_DIR" ]]; then
      echo "::error::找不到资源目录: $EXTRA_ASSETS_DIR"
      exit 1
    fi
    cp -R "$ROOT/$EXTRA_ASSETS_DIR"/. "$ASSETS_DIR"/
    cp "$ROOT/$BUILD_TARGET" "$ASSETS_DIR/index.html"
  fi
fi

# ---------- 图标（可选） ----------
if [[ -n "$ICON_FILE" ]]; then
  if [[ ! -f "$ROOT/$ICON_FILE" ]]; then
    echo "::error::找不到图标文件: $ICON_FILE"
    exit 1
  fi
  EXT="${ICON_FILE##*.}"
  EXT="${EXT,,}"
  mkdir -p "$RES_DRAWABLE"
  cp "$ROOT/$ICON_FILE" "$RES_DRAWABLE/app_icon.$EXT"
  echo "APP_ICON_REF=@drawable/app_icon" >> "$GITHUB_ENV"
  echo "使用自定义图标: $ICON_FILE"
else
  echo "APP_ICON_REF=@android:drawable/sym_def_app_icon" >> "$GITHUB_ENV"
  echo "未提供图标，使用系统默认图标"
fi

# ---------- 功能开关自动推断（FEATURES=auto 时扫描页面特征） ----------
FEATURES_INPUT="${FEATURES:-auto}"
if [[ "${FEATURES_INPUT,,}" == "auto" ]]; then
  SCAN_PATHS=()
  IS_URL=0
  if [[ "$BUILD_TARGET" =~ ^https?:// ]]; then
    IS_URL=1
    if [[ -n "${CRAWL_DIR:-}" ]]; then
      while IFS= read -r f; do SCAN_PATHS+=("$f"); done \
        < <(find "$CRAWL_DIR" -type f | head -10)
    fi
  elif [[ -f "$ROOT/$BUILD_TARGET" ]]; then
    SCAN_PATHS+=("$ROOT/$BUILD_TARGET")
  fi
  if [[ -n "$EXTRA_ASSETS_DIR" && -d "$ROOT/$EXTRA_ASSETS_DIR" ]]; then
    while IFS= read -r f; do SCAN_PATHS+=("$f"); done \
      < <(find "$ROOT/$EXTRA_ASSETS_DIR" -maxdepth 2 -name "*.html" | head -20)
  fi

  DETECTED=()
  if [[ ${#SCAN_PATHS[@]} -gt 0 ]]; then
    hit() { grep -qiE "$1" "${SCAN_PATHS[@]}" 2>/dev/null; }
    hit 'getUserMedia|mediaDevices|MediaStreamTrack'          && DETECTED+=(camera)
    hit 'type\s*=\s*["'"'"']?file|showOpenFilePicker'         && DETECTED+=(files)
    hit 'saveBase64|startDownload|AndroidBridge\.download|setNextFileName' && DETECTED+=(download)
    hit 'tel:|mailto:|weixin://|alipay:|intent://|market://'   && DETECTED+=(links)
  fi
  # 壳接管下载（auto 模式）必须有下载能力，否则监听器无从落盘
  if [[ "${DOWNLOAD_MODE:-page}" == "auto" ]] && [[ ! " ${DETECTED[*]} " =~ " download " ]]; then
    DETECTED+=(download)
  fi

  if [[ ${#SCAN_PATHS[@]} -eq 0 ]]; then
    RESULT="all"      # 拿不到源码，保守全开
    REASON="URL 模式未能抓取源码"
  elif [[ ${#DETECTED[@]} -eq 0 ]]; then
    # 本地页面全无命中 → 纯静态页，只保留浏览；线上页面可能由 JS 动态调用，保持全开
    if [[ $IS_URL -eq 1 ]]; then
      RESULT="all"
      REASON="线上页面未发现特征，保守全开"
    else
      RESULT="none"
      REASON="页面未使用任何可选能力"
    fi
  else
    RESULT=$(printf '%s\n' "${DETECTED[@]}" | sort -u | paste -sd, -)
    REASON="按页面特征推断"
  fi
  echo "::notice::功能开关=$RESULT（$REASON）"
  if [[ -n "${GITHUB_ENV:-}" ]]; then
    echo "FEATURES=$RESULT" >> "$GITHUB_ENV"
  fi
fi

echo "assets 目录内容："
ls -la "$ASSETS_DIR"