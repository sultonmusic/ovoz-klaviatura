#!/usr/bin/env bash
# Builds tinyasr (https://github.com/dkaraush/tinyasr, GPL-3.0-or-later) for
# Android arm64 and stages the static library, header and the model packs:
# uz (O'zbek), tg (Tojik), en-ru-uk (Rus/Ingliz) and the Silero VAD.
set -euo pipefail

REV="fcb04d3b46fde69a6f73461a75567f94d613f0f9"
PACKS="uz tg en-ru-uk"

# On Windows (Git Bash) use a D:/... path: native git does not understand /d/...
root="$(cd "$(dirname "$0")/.." && (pwd -W 2>/dev/null || pwd))"
src="$root/third_party/tinyasr"
out="$root/app/src/main/cpp/prebuilt/arm64-v8a"
assets="$root/app/src/main/assets/models"

if [ ! -d "$src/.git" ]; then
    rm -rf "$src"
    git clone -q --filter=blob:none --no-checkout https://github.com/dkaraush/tinyasr.git "$src"
fi
sparse="/Cargo.toml
/src/
/include/
/models/silero_vad.onnx.gz"
for p in $PACKS; do sparse="$sparse
/models/$p.tzf.gz"; done
git -C "$src" sparse-checkout set --no-cone $sparse
git -C "$src" checkout -q --detach "$REV"

if [ "${1:-}" = "--fetch-only" ]; then
    echo "tinyasr $REV fetched"
    exit 0
fi

rustup target add aarch64-linux-android
cargo build --manifest-path "$src/Cargo.toml" --release --features c-api --target aarch64-linux-android

mkdir -p "$out" "$assets"
cp "$src/target/aarch64-linux-android/release/libtinyasr.a" "$out/libtinyasr.a"
for p in $PACKS; do gzip -dc "$src/models/$p.tzf.gz" > "$assets/$p.tzf"; done
gzip -dc "$src/models/silero_vad.onnx.gz" > "$assets/silero_vad.onnx"

echo "tinyasr $REV ready"
ls -la "$out" "$assets"
