#!/usr/bin/env bash
# Download the engine toolchain and source into vendor/ (gitignored). Run once.
#
#   wasi-sdk 34  (clang for wasm32-wasi; about 600 MB download, 1.5 GB extracted): the engine
#   Emscripten SDK 7.0.1  (about 700 MB download): the browser client
#   Yamagi Quake II (GPL), pinned release tag, and its mission packs' and CTF's game code (GPL):
#   The Reckoning (xatrix), Ground Zero (rogue), ThreeWave CTF (ctf)
#
# Usage: scripts/get-toolchain.sh            (Windows: run from Git Bash)
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
VENDOR="$ROOT/vendor"
WASI_SDK_VERSION=34
YQ2_REPO=https://github.com/yquake2/yquake2.git
YQ2_TAG=QUAKE2_8_70
YQ2_COMMIT=76e81f9f3fc3ed859006d81904bfeb6cb33fb525
# The game modules: folder, repository, tag, commit
GAMES=(
  "xatrix https://github.com/yquake2/xatrix.git XATRIX_2_17 d368a5ebd8faf154e2403436ecf3a87c28f7ace3"
  "rogue https://github.com/yquake2/rogue.git ROGUE_2_16 9ebe99cc16219f7652f98c153c66d0f94d8b1483"
  "ctf https://github.com/yquake2/ctf.git CTF_1_13 a0d8b16730769464ec121de628304db0073886c0"
)
EMSDK_REPO=https://github.com/emscripten-core/emsdk.git
EMSCRIPTEN_VERSION=7.0.1

case "$(uname -s)" in
  MINGW*|MSYS*|CYGWIN*) os=windows ;;
  Linux) os=linux ;;
  Darwin) os=macos ;;
  *) echo "Unsupported OS: $(uname -s)" >&2; exit 1 ;;
esac
case "$(uname -m)" in
  x86_64|amd64) arch=x86_64 ;;
  aarch64|arm64) arch=arm64 ;;
  *) echo "Unsupported CPU: $(uname -m)" >&2; exit 1 ;;
esac

mkdir -p "$VENDOR"
name="wasi-sdk-$WASI_SDK_VERSION.0-$arch-$os"
if [ -d "$VENDOR/$name" ]; then
  echo "wasi-sdk: $VENDOR/$name already present"
else
  url="https://github.com/WebAssembly/wasi-sdk/releases/download/wasi-sdk-$WASI_SDK_VERSION/$name.tar.gz"
  echo "wasi-sdk: downloading $url"
  curl -fL --progress-bar -o "$VENDOR/$name.tar.gz" "$url"
  tar -xzf "$VENDOR/$name.tar.gz" -C "$VENDOR"
  rm -f "$VENDOR/$name.tar.gz"
fi

# A source tree at its pinned commit: folder, repository, tag, commit
source_at() {
  local dir="$VENDOR/$1"
  if [ -d "$dir/.git" ]; then
    git -C "$dir" cat-file -e "$4^{commit}" 2>/dev/null || git -C "$dir" fetch -q --tags origin
  else
    echo "$1: cloning $2"
    git clone -q "$2" "$dir"
  fi
  git -C "$dir" -c advice.detachedHead=false checkout -q "$4"
  echo "$1 at $3 ($(git -C "$dir" rev-parse --short HEAD))"
}

source_at yquake2-src "$YQ2_REPO" "$YQ2_TAG" "$YQ2_COMMIT"
for g in "${GAMES[@]}"; do
  # shellcheck disable=SC2086
  set -- $g
  source_at "$1-src" "$2" "$3" "$4"
done

if [ -d "$VENDOR/emsdk/.git" ]; then
  echo "Emscripten SDK: $VENDOR/emsdk already present"
else
  echo "Emscripten SDK: cloning $EMSDK_REPO"
  git clone -q "$EMSDK_REPO" "$VENDOR/emsdk"
fi
(cd "$VENDOR/emsdk" && ./emsdk install "$EMSCRIPTEN_VERSION" > /dev/null && ./emsdk activate "$EMSCRIPTEN_VERSION" > /dev/null)
echo "Emscripten SDK $EMSCRIPTEN_VERSION active in $VENDOR/emsdk"
