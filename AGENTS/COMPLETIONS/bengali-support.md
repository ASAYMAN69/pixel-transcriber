# Completion: Bengali language support (v1.2.0)

Date: 2026-12-24
Status: Code complete, unit-tested, CI-built, APK delivered.
**Not tested on a real device/emulator** (see "Not tested").

## Enum change

`TranscriptionLanguage` in `Transcriber.kt` now has four entries:

```
AUTO("Auto-detect", ""),
ENGLISH("English", "en"),
HINDI("Hindi", "hi"),
BENGALI("Bengali", "bn"),
```

- `BENGALI` uses Whisper's language code `bn`.
- `AUTO` remains the default (empty code = auto-detect).
- English (`en`) and Hindi (`hi`) are unchanged.
- The UI picker iterates `TranscriptionLanguage.entries`, so Bengali appears
  automatically. The non-wrapping `Row` was replaced by a wrapping
  `FlowRow` (with 8 dp spacing) so four chips fit narrow screens; the
  helper text now says "Auto-detect works for mixed Hindi, English and
  Bengali audio." Choosing Bengali passes `"bn"` into the existing
  sherpa-onnx Whisper config via `whisperCode`.

The default model, download flow, SHA-256 verification, delete/re-download,
VAD segmentation and the other languages were not changed.

## Test results

- Local `:app:testDebugUnitTest`: **BUILD SUCCESSFUL — 27/27 tests, 0
  failures** (AudioSegmenterTest 10, ModelSpecTest 9,
  LinearResamplerTest 4, new TranscriptionLanguageTest 4).
- New tests assert: Bengali display name/code `bn`, AUTO maps to `""`,
  English/Hindi codes preserved, and the picker order/codes are
  `["", "en", "hi", "bn"]`.
- CI run **51638339591** (PR #4) succeeded in 2m14s: unit tests +
  `assembleRelease` + APK content check (arm64 libs, no model files).

## Version

1.2.0 (versionCode 3) in `app/build.gradle.kts`.

## PR / CI

- Branch: `feat/bengali-language`, commit `9111807`.
- PR: https://github.com/ASAYMAN69/pixel-transcriber/pull/4
- CI (workflow "Build APK"): PR run 51638339591 — success (2m14s); the
  push run 51638301388 also completed for the same commit.

## APK

- Path: `/mnt/ee/aprojects/experiments/android-transcriber/app.apk`
  (at the time of this report; a later background-lifecycle release may
  replace it with a newer build that also includes Bengali).
- Version: 1.2.0 (versionCode 3), package `com.asayman69.pixeltranscriber`,
  minSdk 26, targetSdk 35, arm64-v8a.
- Size: **16,130,745 bytes**.
- SHA-256: **`88228ffd3f5c59c94e80efe22e48e1a79b84c8ea020eb4afb4c484d181065320`**
- Built by CI run 51638339591. `apksigner verify` passes (v2 scheme);
  `aapt dump badging` confirms versionCode 3 / versionName 1.2.0 /
  arm64-v8a; `unzip -l` shows no `.onnx/.gguf/.pt/.pth/.ckpt` model
  files and the expected sherpa-onnx/onnxruntime libs.

## Not tested / risks

- No physical Pixel 8 or emulator test: on-device Bengali transcription,
  the four-chip wrapping layout on a real screen, and the download UI
  were not executed on hardware. The language mapping is the same existing
  Whisper path; the only new UI risk is the FlowRow wrapping (compile/unit
  tested, not visually verified).
- The model is multilingual and already supports Bengali; no model swap
  was needed. First-run download/storage behavior is unchanged.
- Foreground/background behavior was not part of this task; the next
  lifecycle release adds it (and will produce a newer APK).