# 拉取内置模型到 android-app\app\src\main\assets\models\：
#   - SenseVoice Small (model.onnx + tokens.txt, ~239MB)
#   - Silero VAD (vad\silero_vad.onnx)
#   - GT-CRN 人声分离 (separation\gtcrn_simple.onnx)
# 大体积权重未入库；编译出完整可用 App 前需先运行本脚本。
#
# 用法（在仓库根目录）：  powershell -ExecutionPolicy Bypass -File scripts\setup-models.ps1

$ErrorActionPreference = "Stop"
$svBase = "https://huggingface.co/csukuangfj/sherpa-onnx-sense-voice-zh-en-ja-ko-yue-2024-07-17/resolve/main"
$vadUrl = "https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/silero_vad.onnx"
$gtcrnUrl = "https://github.com/k2-fsa/sherpa-onnx/releases/download/speech-enhancement-models/gtcrn_simple.onnx"

$dest = Join-Path $PSScriptRoot "..\android-app\app\src\main\assets\models"
New-Item -ItemType Directory -Force $dest, (Join-Path $dest "vad"), (Join-Path $dest "separation") | Out-Null

Write-Host "下载 SenseVoice 模型到 $dest ..."
Invoke-WebRequest "$svBase/model.int8.onnx" -OutFile (Join-Path $dest "model.onnx")
Invoke-WebRequest "$svBase/tokens.txt"      -OutFile (Join-Path $dest "tokens.txt")

Write-Host "下载 Silero VAD 模型到 $dest\vad ..."
Invoke-WebRequest $vadUrl -OutFile (Join-Path $dest "vad\silero_vad.onnx")

Write-Host "下载 GT-CRN 人声分离模型到 $dest\separation ..."
Invoke-WebRequest $gtcrnUrl -OutFile (Join-Path $dest "separation\gtcrn_simple.onnx")

Write-Host "完成。现在可以用 Android Studio 打开 android-app 编译，或运行 .\android-app\gradlew assembleDebug"
