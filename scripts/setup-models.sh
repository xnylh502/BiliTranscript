#!/usr/bin/env bash
# 拉取内置模型到 android-app/app/src/main/assets/models/：
#   - SenseVoice Small (model.onnx + tokens.txt, ~239MB)
#   - Silero VAD (vad/silero_vad.onnx)
#   - GT-CRN 人声分离 (separation/gtcrn_simple.onnx)
# 大体积权重未入库；编译出完整可用 App 前需先运行本脚本。
#
# 用法（在仓库根目录）：  bash scripts/setup-models.sh
set -euo pipefail

SV_BASE="https://huggingface.co/csukuangfj/sherpa-onnx-sense-voice-zh-en-ja-ko-yue-2024-07-17/resolve/main"
VAD_URL="https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/silero_vad.onnx"
GTCRN_URL="https://github.com/k2-fsa/sherpa-onnx/releases/download/speech-enhancement-models/gtcrn_simple.onnx"

DEST="$(cd "$(dirname "$0")/.." && pwd)/android-app/app/src/main/assets/models"
mkdir -p "$DEST/vad" "$DEST/separation"

echo "下载 SenseVoice 模型到 $DEST ..."
curl -fSL --retry 3 --retry-delay 2 "$SV_BASE/model.int8.onnx" -o "$DEST/model.onnx"
curl -fSL --retry 3 --retry-delay 2 "$SV_BASE/tokens.txt"      -o "$DEST/tokens.txt"

echo "下载 Silero VAD 模型到 $DEST/vad ..."
curl -fSL --retry 3 --retry-delay 2 "$VAD_URL" -o "$DEST/vad/silero_vad.onnx"

echo "下载 GT-CRN 人声分离模型到 $DEST/separation ..."
curl -fSL --retry 3 --retry-delay 2 "$GTCRN_URL" -o "$DEST/separation/gtcrn_simple.onnx"

ls -lh "$DEST/model.onnx" "$DEST/tokens.txt" "$DEST/vad/silero_vad.onnx" "$DEST/separation/gtcrn_simple.onnx"
echo "完成。现在可以用 Android Studio 打开 android-app 编译，或运行 ./android-app/gradlew assembleDebug"
