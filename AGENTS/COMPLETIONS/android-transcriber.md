# Completion: Android Transcriber APK (Pixel Transcriber)

Date: 2026-12-24
Status: Built, CI-verified, released. **Not yet tested on a real Pixel 8** (see below).

## Deliverables

- **Repo (new, public, MIT):** https://github.com/ASAYMAN69/pixel-transcriber
- **Release:** https://github.com/ASAYMAN69/pixel-transcriber/releases/tag/v1.0.0
  (tag `v1.0.0`, GitHub Release asset `pixel-transcriber.apk`)
- **Local APK:** `/mnt/ee/aprojects/experiments/android-transcriber/app.apk`
  - Size: **16,117,313 bytes**
  - SHA-256: `9b613eeba542afaf55429500ffe653c17ccbd8a6865a4c76ac3de075ffbdeac8`
  - (This is the v1.0.0 Release asset. The separate `main`-branch CI artifact
    had a different SHA-256 because CI generates a fresh signing keystore per
    run — see Limitations.)
- **Branch/PR history:** initial commit directly to `main` (a brand-new repo
  has no base branch for a first PR); fixes went through PR #1
  (`fix/gradlew-executable`, merged). This completion report landed via
  `feat/completion-report`.

## What the app does

Kotlin + Jetpack Compose, `applicationId com.asayman69.pixeltranscriber`,
minSdk 26, targetSdk/compileSdk 35, arm64-v8a only (Pixel 8 / Tensor G3).

1. SAF picker for `audio/*` + `video/*`; chosen file copied into app cache
   immediately; name/type/size/duration shown when known.
2. MediaExtractor + MediaCodec decode to 16 kHz mono PCM16 WAV, streamed
   chunk-by-chunk to disk (downmix + linear resample). No FFmpeg bundled.
3. On-device sherpa-onnx Whisper transcription in 25-second segments.
4. Result view with Copy / Share / Save .txt; Clear/New between files;
   plain-language errors.
5. Language: Auto-detect (default) / English / Hindi.

## Model (hard requirement: never bundled)

- Choice: **multilingual Whisper base, int8** (`csukuangfj/sherpa-onnx-whisper-base`
  on Hugging Face) via sherpa-onnx v1.12.29 Android arm64 native libraries
  (downloaded at build time by a SHA-256-verified Gradle task; `.so` files are
  gitignored build inputs). Multilingual Whisper is what makes mixed
  Hindi+English audio work.
- Download source (in-app, HTTPS):
  `https://huggingface.co/csukuangfj/sherpa-onnx-whisper-base/resolve/main/<file>`
- Files: `base-encoder.int8.onnx` (29,120,534 B) +
  `base-decoder.int8.onnx` (130,672,026 B) + `base-tokens.txt` (816,730 B)
  = **160,609,290 bytes (~153 MiB)**, stored in app-private
  `files/models/whisper-base-int8/`.
- Integrity: download to `.part`, verify exact size + SHA-256, atomic rename.
  Transcribe stays disabled until a model is present; Delete removes it and
  it can be re-downloaded any time.
- No model file is in the repo (verified before commit) or the APK
  (CI step + local `unzip -l` check: 0 files matching
  `.onnx/.gguf/.pt/.pth/.ckpt`; the only `.bin` is coroutines'
  `DebugProbesKt.bin`, not a model).

## Verification performed

- **CI green** (GitHub Actions, JDK 17): unit tests + signed `assembleRelease`
  + APK-content check + artifact upload.
  - `main` run: https://github.com/ASAYMAN69/pixel-transcriber/actions/runs/51605194724
  - `v1.0.0` tag/release run: https://github.com/ASAYMAN69/pixel-transcriber/actions/runs/51605882751
- **Unit tests (10, JVM):** linear resampler (same-rate, decimation, chunked
  vs single-shot equivalence, empty input), WAV header layout, model spec
  sizes/URLs/language mapping, size formatting.
- **APK inspection (local, on the downloaded release APK):**
  `aapt dump badging` → package `com.asayman69.pixeltranscriber`,
  versionCode 1, versionName 1.0.0, minSdk 26, targetSdk 35,
  `native-code: 'arm64-v8a'`, launchable `MainActivity`,
  permissions INTERNET + ACCESS_NETWORK_STATE only (+library permission).
  Native libs inside: `libonnxruntime.so`, `libsherpa-onnx-{c-api,cxx-api,jni}.so`
  (+ `libandroidx.graphics.path.so`), all under `lib/arm64-v8a/`.
  `apksigner verify` → **Verifies (v2 scheme), 1 signer** (CI-generated
  `CN=Pixel Transcriber, O=ASAYMAN69, C=XX`), so the APK installs with
  `adb install app.apk`.
- **Model bytes verified against the app's pinned constants:** all three
  model files were downloaded from the exact in-app URLs and their SHA-256
  hashes matched the values hardcoded in `ModelManager.kt` (`ModelSpec`):
  encoder `0b8fb1304b6109976038efff5ace81720e00386f3ff6b54ee8c75291ca0a1e11`,
  decoder `9759d217388a01b3a4c7c15533201067b48ae819c4daafc8624e64b9409dc02d`,
  tokens `b34b360dbb493e781e479794586d661700670d65564001f23024971d1f2fa126`.

## What was NOT tested

- **No real Pixel 8 (or any device) test.** On-device transcription, the
  in-app model-download UI flow, file picking, MediaCodec extraction from
  real media files, Copy/Share/Save, and Hindi/English accuracy were **not
  run on hardware**.
- **No emulator test:** the APK is arm64-v8a only and the repo packages no
  emulator image, so there is no emulator smoke launch either.
- The sherpa-onnx JNI glue is the upstream v1.12.29 Kotlin API used
  unmodified, and the native libs/version-match the model format, but the
  first real-device transcription remains the true end-to-end test.

## Known limitations

- Container/codec support = whatever Android MediaCodec on the device can
  decode. No FFmpeg, by design.
- arm64-v8a only; will not install on x86 emulators/older 32-bit devices.
- CI generates a fresh throwaway signing keystore on every run, so each CI
  build is signed with a different key: installing a newer CI build over an
  older one requires uninstalling first (signature mismatch). For a stable
  upgrade path, sign with a persistent keystore via the
  `PIXEL_TRANS_KEYSTORE*` env vars.
- Resampling is linear interpolation without an anti-alias filter (fine for
  speech STT; slight quality loss vs. a proper sinc resampler).
- Whisper base is a size/speed tradeoff: good Hinglish handling for its
  size, but expect errors on noisy audio and mid-sentence code-switching;
  long files are transcribed in 25 s segments (sentence joins are simple).
- Transcripts cannot be edited in-app (Copy/Share/Save only).
