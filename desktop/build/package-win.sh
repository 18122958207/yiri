#!/usr/bin/env bash
# 在 Linux 上交叉打包 Windows x64 绿色版（不依赖 wine：跳过 rcedit，打包后用 resedit 写图标与版本信息）
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
STAGE="/tmp/yiri-stage"
VER="$(node -p "require('$ROOT/package.json').version")"
cd "$ROOT"

rm -rf "$STAGE" dist
mkdir -p "$STAGE/assets"
cp main.js preload.js index.html float.html sync.js diary-crypto.js "$STAGE/"
cp assets/icon.png assets/icon.ico assets/icon-16.png assets/icon-32.png assets/icon-64.png assets/icon-256.png "$STAGE/assets/"

cat > "$STAGE/package.json" <<'PKG'
{
  "name": "yiri-desktop",
  "productName": "一日",
  "version": "__VER__",
  "description": "一日 · 电脑版任务与时间管理",
  "main": "main.js",
  "author": "yiri",
  "license": "MIT"
}
PKG
sed -i "s/__VER__/$VER/g" "$STAGE/package.json"

# 让 electron-packager 在没有 wine 的 Linux 上跳过 rcedit
node - <<'NODE'
const fs = require('fs');
const p = 'node_modules/electron-packager/src/win32.js';
let s = fs.readFileSync(p, 'utf8');
if (!s.includes('Patched for Linux build without wine')) {
  s = s.replace(/needsRcedit \(\) \{[\s\S]*?\n  \}/, `needsRcedit () {\n    // Patched for Linux build without wine; icon and version metadata are written by resedit afterwards.\n    return false\n  }`);
  fs.writeFileSync(p, s);
}
NODE

./node_modules/.bin/electron-packager "$STAGE" 一日 --platform=win32 --arch=x64 --out="$ROOT/dist" --overwrite --asar --electron-version=31.7.7
node build/apply-win-metadata.js
echo "PACK_OK $ROOT/dist/一日-win32-x64"

# NSIS 安装程序（Linux 交叉编译）
NSIS_DIR="${NSIS_DIR:-/tmp/nsis-tools}"
if [ ! -x "$NSIS_DIR/linux/makensis" ]; then
  mkdir -p "$NSIS_DIR"
  if [ ! -f "$NSIS_DIR/nsis.7z" ]; then
    curl -sL "https://github.com/electron-userland/electron-builder-binaries/releases/download/nsis-3.0.4.1/nsis-3.0.4.1.7z" -o "$NSIS_DIR/nsis.7z"
  fi
  if [ -x "$NSIS_DIR/node_modules/7zip-bin/linux/x64/7za" ]; then
    SEVENZA="$NSIS_DIR/node_modules/7zip-bin/linux/x64/7za"
  elif command -v 7za >/dev/null 2>&1; then
    SEVENZA="$(command -v 7za)"
  else
    (cd "$NSIS_DIR" && npm init -y >/dev/null 2>&1 && npm install --silent 7zip-bin >/dev/null 2>&1 && chmod +x node_modules/7zip-bin/linux/x64/7za)
    SEVENZA="$NSIS_DIR/node_modules/7zip-bin/linux/x64/7za"
  fi
  (cd "$NSIS_DIR" && "$SEVENZA" x -y nsis.7z >/dev/null)
fi
"$NSIS_DIR/linux/makensis" -DAPP_VERSION="$VER" -DSOURCE_DIR="$ROOT/dist/一日-win32-x64" -DICON_FILE="$ROOT/assets/icon.ico" -DOUT_FILE="$ROOT/dist/一日安装程序-v$VER-win64.exe" "$ROOT/build/installer.nsi" >/dev/null
echo "SETUP_OK $ROOT/dist/一日安装程序-v$VER-win64.exe"
