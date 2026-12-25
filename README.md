# 文案绫波

> Formerly BiliTranscript. Turn what is **spoken** in Bilibili / Douyin / Xiaohongshu / Kuaishou videos — or local audio/video files — into text using **on-device AI**, fully offline, nothing sent to the cloud.

Paste a link (or pick a local media file) → fetch official subtitles or decode audio → optional vocal enhancement & VAD segmentation → recognize speech locally → copy / share / export TXT, SRT, or Markdown.

![license](https://img.shields.io/badge/license-MIT-blue) ![platform](https://img.shields.io/badge/platform-Android%207.0%2B-green) ![engine](https://img.shields.io/badge/ASR-sherpa--onnx%202.0.4-orange) ![version](https://img.shields.io/badge/version-v3.1.0-D97757)

> Note: the app UI is in Chinese for Chinese video platforms. This README is in English for international readers.

---

## ✨ What's New in v3.1.0

- **Fixed Cohere Transcribe 2 Nano / tar.bz2 extraction appearing stuck at 99%**
  - `COHERE_2_NANO` (~910 MB) and `FIRERED_ASR2_CTC` (~740 MB) now download **uncompressed direct files first** (`hf-mirror.com` / `huggingface.co`), skipping multi-minute pure-Java bzip2 decompression and cutting peak disk usage in half.
  - Fast-fail probing (6–10 s) automatically falls back to `gh-proxy.com` / GitHub `.tar.bz2` bundles when direct mirrors are unreachable.
  - Archive extraction now reports **real monotonic compressed-byte progress (0%→99%)**, extracted MB, speed, and ETA; supports multi-stream bzip2 (`decompressConcatenated = true`), 256 KB buffered I/O, immediate cancellation, disk-space pre-checks, exact chunk/file size validation, corrupt archive auto-cleanup, Zip Slip hardening, and inline failure reasons.
  - Upgrades from v3.0.0 with an intact local `.tar.bz2` reuse it with the new live progress bar and clean up stale leftovers automatically.
- **Overhauled Floating Ball & Overlay Panels**
  - Unified with the main app's **Light / Dark / OLED** theme palettes and the new native `WaveSparkView` 8-ray logo (zero `WindowManager` IPC during animation).
  - **Floating ball**: safe-area edge clamping (status bar / cutout / navigation bar), persisted position, idle dimming, rotation handling, and `isRunning` state synced across the drawer, settings, and `+` menu as an ON/OFF toggle.
  - **Input panel**: active model badge, clipboard supported-link quick-extract banner, paste/clear pills, inline error bar, outside-touch dismissal, and quick buttons to open the main app or close the ball.
  - **Progress monitor**: live `WaveSparkView`, phase label, elapsed timer, rounded progress bar, and inline **Cancel** button (plus notification actions: expand/view result, cancel, close).
  - **Result workbench**: video title, platform badge, word count/duration/model/elapsed metadata, **plain text / timeline** toggle, copy feedback, system share, **inline TXT / SRT / MD export bar** (no overlay `PopupMenu` crashes), `autoCopy` support, and programmatically capped `ScrollView` height.

---

## ✨ Features

- 🎙️ **Offline ASR (`sherpa-onnx 2.0.4`, ORT 1.32 + ARM KleidiAI)** — selectable CPU / XNNPACK / NNAPI providers with safe fallback to CPU and bundled SenseVoice.
- 🧩 **In-app Model Store** — models stay outside the APK in private app storage; download (direct-first with mirror failover & resumable `.part` chunks), import `.zip` / `.tar.bz2`, cancel anytime, or delete.
- 🔗 **Multi-platform & local files** — Bilibili (BV/AV/`b23.tv`), Douyin, Xiaohongshu, Kuaishou, plus local audio/video (`MP3` / `M4A` / `WAV` / `MP4` / `MOV`, etc.).
- 🪄 **Subtitle-first + GT-CRN enhancement + Silero VAD** — grabs official/AI subtitles first; otherwise runs optional vocal denoising and VAD segmentation to suppress BGM hallucinations and produce sentence timestamps.
- 🗂️ **History & Search** — Room v2 persistence with timeline segments, favorites, keyword search, and one-tap re-extraction with the current model.
- 🫧 **Modern Floating Ball** — theme-adaptive background extraction with live cancel, clipboard quick-extract, timeline preview, and TXT/SRT/MD export.
- 💾 **Exports & Cloud Option** — copy, share, export TXT / SRT / Markdown; optional OpenAI-compatible cloud ASR endpoint.
- 🔄 **In-app Updates** — silent GitHub Releases check with SHA-256 verification and `FileProvider` install.
- 🎨 **Agent-style UI** — Light / Dark / OLED themes, full-screen drawer, bottom floating composer, WaveSpark animation.

## 📸 Screenshots

| Extract | Model Store |
|---------|-------------|
| ![Extract screen](docs/screenshots/home.png) | ![Model store screen](docs/screenshots/model-store.png) |

| History | Settings |
|---------|----------|
| ![History screen](docs/screenshots/history.png) | ![Settings screen](docs/screenshots/settings.png) |

---

## 🧱 Tech Stack

| Component | Purpose |
|-----------|---------|
| Kotlin + Jetpack Compose (Material 3) | Main UI |
| Native Views + `WaveSparkView` | Theme-adaptive overlay floating ball & panels |
| [sherpa-onnx](https://github.com/k2-fsa/sherpa-onnx) `2.0.4-cohere2-static` | Local ASR (ORT 1.32 + ARM KleidiAI) |
| Room v2 | Persistent history, timelines & logs |
| OkHttp 4.12 + kotlinx.serialization | Multi-platform API access & parallel Range downloads |
| Apache Commons Compress 1.27.1 | Streaming `.tar.bz2` extraction (fallback & local import) |
| Android MediaCodec | Audio decoding (to 16 kHz mono PCM) |
| ViewModel + StateFlow | Unidirectional state management |

**Architecture:** link/file input → subtitle-first check (Bilibili) → audio download/decode → optional GT-CRN vocal enhancement → Silero VAD segmentation → local/cloud ASR, all shared through `TranscriptionPipeline` by both the main screen and `FloatingBallService`.

---

## 🚀 Quick Start (Android)

### Prerequisites
- Android Studio (with Android SDK `compileSdk 36`)
- JDK 21
- Android 7.0+ (`minSdk 24`) device

### 1. Fetch bundled models (required)
```powershell
# Windows
powershell -ExecutionPolicy Bypass -File scripts\setup-models.ps1
```
```bash
# macOS / Linux
bash scripts/setup-models.sh
```
This downloads SenseVoice Small, Silero VAD, and GT-CRN into `android-app/app/src/main/assets/models/`. The `sherpa-onnx-2.0.4-cohere2-static.aar` is already committed under `android-app/app/libs/`.

### 2. Test & build
```bash
cd android-app
./gradlew testDebugUnitTest assembleDebug
# install onto a connected device
./gradlew installDebug
```
The debug APK is written to `android-app/app/build/outputs/apk/debug/app-debug.apk`.

---

## 🧩 Available Models

| Tier | Model | Download Size | Notes |
|------|-------|---------------|-------|
| bundled | **SenseVoice-Small** | ~230 MB (in APK) | Very fast; zh/en/ja/ko/yue; built-in fallback |
| mid (recommended) | **Cohere Transcribe 2 Nano** (450M int8) | ~910 MB direct / 492 MB `.tar.bz2` fallback | 14 languages + `auto` + native Clean / Verbatim mode |
| light | **Fun-ASR-Nano** (2025-12) | ~252 MB | Dual ModelScope mirrors; strong on far-field/noise/accents |
| mid | **FireRedASR2 CTC** (2026-02 int8) | ~740 MB direct / 496 MB `.tar.bz2` fallback | Mandarin + 20+ dialects + singing/BGM robustness |
| mid | **Paraformer trilingual** (zh/en/yue) | ~1 GB `.tar.bz2` (~245 MB installed) | Industrial zh accuracy with punctuation; live extraction progress |
| heavy | **Qwen3-ASR 0.6B** (2026-03 int8) | ~941 MB | LLM-based ASR; 52 languages + 22 dialects |

<details>
<summary>Developers: push a model to the device via adb</summary>

```bash
# Example: funasr-nano (run-as works for debug builds)
adb push model.int8.onnx /data/local/tmp/
adb push tokens.txt      /data/local/tmp/
adb shell run-as com.example.bilitranscript mkdir -p files/models/funasr-nano
adb shell run-as com.example.bilitranscript cp /data/local/tmp/model.int8.onnx files/models/funasr-nano/
adb shell run-as com.example.bilitranscript cp /data/local/tmp/tokens.txt      files/models/funasr-nano/
```
</details>

---

## 🖥️ Python Desktop Prototype

The repo root retains an earlier Flask web prototype (`app.py` / `audio_extractor.py`). See [docs/python-desktop.md](docs/python-desktop.md). Active development lives in `android-app/`.

## 🗺️ Roadmap

- [x] GT-CRN vocal enhancement integrated on-device
- [x] Silero VAD segmentation with sentence timestamps & SRT/MD export across all engines
- [x] Multi-platform support (Bilibili / Douyin / Xiaohongshu / Kuaishou / local media)
- [x] Direct-first model downloads with resumable Range chunks & real extraction progress
- [x] Theme-adaptive floating ball with inline cancel, timeline view & multi-format export
- [ ] Optional on-device / API LLM post-processing (summary / translation / polishing)
- [ ] Speaker diarization

## ⚠️ Disclaimer

For personal study and research only. Respect platform Terms of Service and applicable laws. Recognition results are AI-generated and may contain errors.

## 📄 License

[MIT](LICENSE)
