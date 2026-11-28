#!/bin/bash
# Production build of the web app into dist/: the ES modules bundled into one minified file, minified CSS,
# plus the HTML, manifest and icons. The production service serves dist/ automatically when it exists.
set -euo pipefail
cd "$(dirname "$0")/.."

ESBUILD="npx --yes esbuild@0.24.2"

rm -rf dist
mkdir -p dist/js dist/css

$ESBUILD frontend/js/main.js --bundle --minify --format=esm --log-level=warning --outfile=dist/js/main.js
$ESBUILD frontend/css/styles.css --minify --log-level=warning --outfile=dist/css/styles.css
cp frontend/index.html frontend/manifest.webmanifest dist/
cp -R frontend/assets dist/assets

echo "Built dist/:"
find dist -type f | sort | while read -r f; do printf '  %-36s %6s bytes\n' "$f" "$(wc -c < "$f" | tr -d ' ')"; done
