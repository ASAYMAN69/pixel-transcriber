# Pixel Transcriber

On-device speech-to-text for the Google Pixel 8 (Tensor G3). Pick any
audio or video file Android can decode, and the app transcribes it
entirely on the phone — no server, no uploads, no account. Mixed
Hindi + English (Hinglish) audio works, because the engine is a
multilingual Whisper model.

- **Platform:** Pixel 8 / Tensor G3, **arm64-v8a only**. minSdk 26, targetSdk 35.
- **Stack:** Kotlin + Jetpack Compose. Android MediaExtractor/MediaCodec
  for audio extraction (no FFmpeg bundled), sherpa-onnx (JNI) for
  on-device Whisper inference.
- **License:** MIT (app code). sherpa-onnx itself is Apache-2.0; the
  Whisper model is downloaded from Hugging Face under its upstream terms.

## The model is NOT in the APK

By design, **no speech-model file (.onnx/.bin/.gguf/.pt) is inside the
APK or this repo** — the APK is only code + native libraries. On first
use the app downloads the model in-app:

| File | Size | Source |
|---|---|---|
| `base-encoder.int8.onnx` | 29,120,534 bytes | Hugging Face `csukuangfj/sherpa-onnx-whisper-base` |
| `base-decoder.int8.onnx` | 130,672,026 bytes | same repo |
| `base-tokens.txt` | 816,730 bytes | same repo |
| **Total** | **160,609,290 bytes (~153 MiB)** | |

Downloads go to a `.part` temp file, are verified by exact size and
SHA-256, then atomically renamed into app-private storage
(`files/models/whisper-base-int8/`). The Transcribe button stays
disabled until a verified model is present. **Delete model** in the app
removes it; it can be re-downloaded at any time.

Why this model: multilingual Whisper *base* (int8-quantized) is the
smallest Whisper size that handles Hindi + English mixtures reliably
on a phone-class CPU. The language can be auto-detected, or forced to
English or Hindi in the app.

## How it works

1. **Pick** — Storage Access Framework picker (`audio/*`, `video/*`).
   The file is immediately copied into app cache (survives permission
   loss); name, type, size and duration are shown when known.
2. **Extract** — MediaExtractor finds the audio track;
   MediaCodec decodes it; samples are downmixed to mono and linearly
   resampled to 16 kHz, streamed chunk-by-chunk to a PCM16 WAV on disk
   (long files never load wholly into RAM).
3. **Transcribe** — the WAV is fed to sherpa-onnx Whisper in
   25-second segments; segment texts are joined.
4. **Result** — view, **Copy**, **Share**, or **Save .txt**.

Container/codec support is exactly what Android's MediaCodec supports
on the device (e.g. MP3, AAC/M4A, WAV, OGG, MP4/MOV video with AAC,
WebM/Opus, and similar). Anything Android cannot decode shows a plain
error instead of crashing.

## Build

CI (GitHub Actions, `.github/workflows/build.yml`) builds the release
APK: JDK 17, unit tests, `assembleRelease`, an APK-content check
(arm64 libs present, no model files), the APK as a workflow artifact,
and a GitHub Release on `v*` tags.

Locally:

```sh
./gradlew :app:testDebugUnitTest :app:assembleRelease
```

The Gradle `preBuild` step downloads the official sherpa-onnx
`v1.12.29` Android tarball, verifies its SHA-256
(`e153eae6c6695df0ceb38e97a0b74ad02cbd532306cf77874c29370f6f5c54fe`),
and copies only the `arm64-v8a` `.so` files into
`app/src/main/jniLibs/` (gitignored — a build input, never committed).
Release signing reads `PIXEL_TRANS_KEYSTORE`,
`PIXEL_TRANS_KEYSTORE_PASSWORD`, `PIXEL_TRANS_KEY_ALIAS` and
`PIXEL_TRANS_KEY_PASSWORD` env vars; without them, `assembleRelease`
falls back to the debug signing config so the APK still installs.

Install the CI-built APK with:

```sh
adb install pixel-transcriber.apk
```

## Limitations

- arm64-v8a only (Pixel 8 class devices); no x86_64 emulator image is
  packaged, so there is no emulator build of this APK.
- Formats/codecs are limited by Android MediaCodec on the device.
- Whisper *base* is a tradeoff: fast on Tensor G3 and good for
  Hinglish, but expect occasional errors on noisy audio, heavy code-
  switching mid-sentence, or very long files (transcribed in segments).
- Editing the transcript in-app is not supported — copy/share/save only.

See `AGENTS/COMPLETIONS/android-transcriber.md` for the build report
(APK size/SHA-256, what was tested, what was not).
