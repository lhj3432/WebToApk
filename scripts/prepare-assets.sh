#!/usr/bin/env bash
set -euo pipefail

ROOT="${GITHUB_WORKSPACE:-$(pwd)}"
ASSETS_DIR="$ROOT/android/app/src/main/assets"
RES_DRAWABLE="$ROOT/android/app/src/main/res/drawable"

BUILD_TARGET="${BUILD_TARGET:-index.html}"
EXTRA_ASSETS_DIR="${EXTRA_ASSETS_DIR:-}"
ICON_FILE="${ICON_FILE:-}"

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
  if [[ -f "$ROOT/$BUILD_TARGET" ]]; then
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
    RESULT="all"      # URL 模式拿不到源码，保守全开
    REASON="URL 模式无法扫描页面源码"
  elif [[ ${#DETECTED[@]} -eq 0 ]]; then
    RESULT="none"     # 纯静态页面，只保留浏览能力
    REASON="页面未使用任何可选能力"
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