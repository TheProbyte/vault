#!/usr/bin/env bash
# Builds Vault for Zen into zen/build/: the extension's folder (ext/) and vault-zen.zip, the file
# Mozilla signs. Needs clang and wasm-ld (Argon2), node and zip. The fonts, logos and suffix list are
# the phone's own (app/src/main/assets), so both read sites and draw tiles the same way.
#   VERSION=0.1.7 UPDATE_URL=https://… zen/build.sh
set -euo pipefail
here="$(cd "$(dirname "$0")" && pwd)"
root="$(dirname "$here")"
assets="$root/app/src/main/assets"
out="$here/build"
ext="$out/ext"
rm -rf "$ext"
mkdir -p "$ext/fonts" "$ext/logos"
cp -R "$here/src/." "$ext/"
"$here/argon2/build.sh" "$ext/argon2.wasm"
cp "$here/argon2/LICENSE" "$ext/ARGON2-LICENSE.txt"
cp "$assets/psl.txt" "$ext/"
cp "$assets/fonts/Fraunces.ttf" "$assets/fonts/Outfit.ttf" "$assets/fonts/SpaceMono.ttf" "$assets/fonts/OFL-LICENSES.txt" "$ext/fonts/"
cp "$assets/logos/index.tsv" "$assets/logos/paths.tsv" "$assets/logos/LOGOS.txt" "$ext/logos/"
node "$here/tools/manifest.mjs" "$ext/manifest.json" "${VERSION:-0.1.0}" "${UPDATE_URL:-}"
rm -f "$out/vault-zen.zip"
(cd "$ext" && zip -q -X -r "$out/vault-zen.zip" .)
echo "Built $(node -p "require('$ext/manifest.json').version") into $out"
