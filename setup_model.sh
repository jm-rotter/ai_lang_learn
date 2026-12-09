#!/usr/bin/env bash
# Download a small on-device model and push it to the phone, then verify the app builds.
#
#   ./setup_model.sh                 # Qwen2.5-1.5B-Instruct (~1.6 GB, no login needed)  [default]
#   MODEL=gemma3-1b HF_TOKEN=hf_xxx ./setup_model.sh   # Gemma 3 1B int4 (~0.6 GB; gated: accept the license on Hugging Face first)
#   MODEL=qwen3.5-0.8b ./setup_model.sh                # Qwen3.5 0.8B int8 (~1 GB, no login needed)
#   SKIP_BUILD=1 ./setup_model.sh    # don't run ./gradlew assembleDebug at the end
#   DRY_RUN=1 ./setup_model.sh       # show what would happen, download/push nothing
#
# Models are .litertlm files (LiteRT-LM format). llama.cpp .gguf files are NOT supported by this app.
# Run Kaiwa once first (so Android creates its folder), connect the phone with USB debugging on.
set -euo pipefail
cd "$(dirname "$0")"

MODEL="${MODEL:-qwen2.5-1.5b}"
PKG="app.kaiwa"
DEST="/sdcard/Android/data/$PKG/files"
HF="https://huggingface.co"

case "$MODEL" in
  qwen2.5-1.5b) REPO="litert-community/Qwen2.5-1.5B-Instruct"; FILE="Qwen2.5-1.5B-Instruct_multi-prefill-seq_q8_ekv4096.litertlm" ;;
  gemma3-1b)    REPO="litert-community/Gemma3-1B-IT";          FILE="gemma3-1b-it-int4.litertlm" ;;
  qwen3.5-0.8b) REPO="litert-community/Qwen3.5-0.8B";          FILE="Qwen3.5-0.8B_int8.litertlm" ;;
  *) echo "Unknown MODEL '$MODEL' (qwen2.5-1.5b | gemma3-1b | qwen3.5-0.8b)" >&2; exit 2 ;;
esac

ADB="${ADB:-$(command -v adb || echo "$HOME/Android/Sdk/platform-tools/adb")}"
URL="$HF/$REPO/resolve/main/$FILE"
mkdir -p models
OUT="models/$FILE"
AUTH=()
[ -n "${HF_TOKEN:-}" ] && AUTH=(-H "Authorization: Bearer $HF_TOKEN")

echo "Model:  $MODEL  ($FILE)"
echo "Source: $URL"
echo "Phone:  $DEST/"
if [ -n "${DRY_RUN:-}" ]; then echo "(dry run: nothing downloaded or pushed)"; exit 0; fi

# 1. download (resumable)
if command -v curl >/dev/null; then
  curl -fL -C - --retry 3 "${AUTH[@]}" -o "$OUT" "$URL" \
    || { echo "Download failed. For gated models set HF_TOKEN after accepting the license at $HF/$REPO" >&2; exit 1; }
elif command -v huggingface-cli >/dev/null; then
  huggingface-cli download "$REPO" "$FILE" --local-dir models
else
  echo "Need curl or huggingface-cli." >&2; exit 1
fi
ls -lh "$OUT"

# 2. push (replacing any older model so the app can't pick the wrong one)
"$ADB" get-state >/dev/null 2>&1 || { echo "No phone found: connect it with USB debugging on ('$ADB devices')." >&2; exit 1; }
"$ADB" shell "mkdir -p '$DEST' && rm -f '$DEST'/*.litertlm '$DEST'/*.part"
"$ADB" push "$OUT" "$DEST/$FILE"
"$ADB" shell "ls -l '$DEST'"
echo "Pushed. Open Kaiwa; Settings shows the detected model."

# 3. verify the project builds
if [ -z "${SKIP_BUILD:-}" ]; then ./gradlew assembleDebug; echo "Debug APK: app/build/outputs/apk/debug/app-debug.apk"; fi
