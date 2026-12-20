#!/usr/bin/env bash
# Fetch the offline Persian digit Vosk model used by the Sender.
#
# The model zip (~30 MB) is intentionally NOT in this repository: GitHub's
# web upload rejects files over 25 MB. CI runs this script automatically;
# for a local build, run it once before Gradle:
#   bash android/tools/fetch_vosk_model.sh
# The file is downloaded first from this repo's own GitHub Release
# (assets-v1), falling back to the pinned upstream EZcall commit, and its
# SHA-256 is verified; a mismatch aborts loudly and leaves no bad file.
set -eu

MODEL_NAME="vosk-fa-digits-0.42-v1.zip"
MODEL_URLS=(
  "https://github.com/D1visionBell/SBridge/releases/download/assets-v1/vosk-fa-digits-0.42-v1.zip"
  "https://raw.githubusercontent.com/ehsatn/EZcall/f638d59192403a720fb11c8abbd45ff243d1cb0a/android/app/src/main/assets/vosk-fa-digits-0.42-v1.zip"
)
MODEL_SHA256="ee738296a864ad93f231782f94927b71a280024542d6d040f038fac1c52adac9"

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
DEST_DIR="$SCRIPT_DIR/../app/src/main/assets"
DEST="$DEST_DIR/$MODEL_NAME"

sha256_of() {
  if command -v sha256sum >/dev/null 2>&1; then
    sha256sum "$1" | awk '{print $1}'
  else
    shasum -a 256 "$1" | awk '{print $1}'
  fi
}

if [ -f "$DEST" ] && [ "$(sha256_of "$DEST")" = "$MODEL_SHA256" ]; then
  echo "Vosk model already present and verified: $DEST"
  exit 0
fi

mkdir -p "$DEST_DIR"
tmp="$DEST.download"
trap 'rm -f "$tmp"' EXIT
downloaded=0
for url in "${MODEL_URLS[@]}"; do
  echo "Downloading Vosk model from $url ..."
  if curl -fL --retry 2 --retry-delay 2 -o "$tmp" "$url"; then downloaded=1; break; fi
  echo "Download failed from $url; trying next source." >&2
done
if [ "$downloaded" != 1 ]; then echo "::error::Vosk model download failed from all sources." >&2; exit 1; fi

actual="$(sha256_of "$tmp")"
if [ "$actual" != "$MODEL_SHA256" ]; then
  echo "::error::Vosk model SHA-256 mismatch!" >&2
  echo "  expected: $MODEL_SHA256" >&2
  echo "  actual:   $actual" >&2
  echo "Refusing to use the downloaded file." >&2
  exit 1
fi

mv "$tmp" "$DEST"
trap - EXIT
echo "Vosk model downloaded and verified (SHA-256 $MODEL_SHA256): $DEST"
