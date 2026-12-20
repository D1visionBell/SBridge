#!/usr/bin/env bash
set -euo pipefail

cd -- "$(dirname -- "$0")/.."

tools="$HOME/.local/opt"
swift="$HOME/.local/share/swiftly/toolchains/6.4.3/usr/bin"
export PATH="$PWD/xtool-wsl:$tools/sweetpad-cli-0.1.36:$swift:/usr/local/bin:/usr/bin:/bin"
export LD_LIBRARY_PATH="$tools/sbridge-xtool-deps/lib"
export SBRIDGE_XCODE_REFERENCE="${SBRIDGE_XCODE_REFERENCE:-$PWD/../../test-artifacts/xtool-wsl/xcode-reference/sbridge-0.1.38-135-unsigned.ipa}"

exec "$tools/sbridge-xtool/xtool" dev build --scheme sbridge --configuration release --ipa "$@"
