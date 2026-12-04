#!/usr/bin/env bash
# Builds argon2.wasm from the reference code in src/ (needs clang and wasm-ld; on Ubuntu: clang lld).
set -euo pipefail
here="$(cd "$(dirname "$0")" && pwd)"
out="${1:-$here/argon2.wasm}"
CC="${CC:-clang}"
"$CC" --target=wasm32 -O3 -nostdlib -nostdlibinc -ffreestanding -mbulk-memory \
  -DARGON2_NO_THREADS -I "$here/shim" -I "$here/src" \
  -Wl,--no-entry -Wl,--export-memory -Wl,-z,stack-size=1048576 -Wl,--initial-memory=2097152 \
  -o "$out" \
  "$here/zen_argon2.c" "$here/src/core.c" "$here/src/ref.c" "$here/src/blake2/blake2b.c"
