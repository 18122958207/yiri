#!/usr/bin/env bash
# 在 Linux 上交叉打包 Windows x64 绿色版（不依赖 wine：跳过 rcedit，打包后用 resedit 写图标与版本信息）
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
STAGE="/tmp/yiri-stage"
cd "$ROOT"

rm -rf "$STAGE" dist
mkdir -p "$STAGE/assets"
cp main.js preload.js index.html float.html sync.js "$STAGE/"
cp assets/icon.png assets/icon.ico assets/icon-16.png assets/icon-32.png assets/icon-64.png assets/icon-256.png "$STAGE/assets/"

cat > "$STAGE/package.json" <<'PKG'
{
  "name": "yiri-desktop",
  "productName": "一日",
  "version": "1.5.0",
  "description": "一日 · 电脑版任务与时间管理",
  "main": "main.js",
  "author": "yiri",
  "license": "MIT"
}
PKG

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
cp build/使用说明.txt "dist/一日-win32-x64/使用说明.txt"
echo "PACK_OK $ROOT/dist/一日-win32-x64"
