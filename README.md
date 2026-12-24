# Pixel Transcriber

On-device speech-to-text for the Google Pixel 8 (Tensor G3). Pick any
audio or video file Android can decode, and the app transcribes it
entirely on the phone — no server, no uploads, no account. Mixed
Hindi + English (Hinglish) and Bengali audio work, because the engine
is a multilingual Whisper model.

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

| Model | Files | Total (decimal) | Role |
|---|---|---|---|
| **Whisper large-v3-turbo** (default) | `turbo-encoder.int8.onnx` 674,716,297 B · `turbo-decoder.int8.onnx` 361,080,764 B · `turbo-tokens.txt` 816,730 B | **1,036,613,791 B (~1.04 GB)** | Default. Multilingual, much stronger than base, ~4x faster than large-v3 |
| Whisper large-v3 (optional "max accuracy") | `large-v3-encoder.int8.onnx` 766,671,985 B · `large-v3-decoder.int8.onnx` 1,008,265,203 B · `large-v3-tokens.txt` 816,730 B | **1,775,753,918 B (~1.78 GB)** | Highest accuracy, slower |
| Whisper base (optional fast fallback) | `base-encoder.int8.onnx` 29,120,534 B · `base-decoder.int8.onnx` 130,672,026 B · `base-tokens.txt` 816,730 B | **160,609,290 B (~161 MB)** | Weakest; may loop/hallucinate |

The tokens file is byte-identical across the three Whisper repos (same
tokenizer). Sizes/SHA-256 are pinned in `ModelSpec`/`ModelManager.kt`;
downloads stream to a `.part` file with HTTP Range resume, are verified
with exact size + SHA-256, then atomically renamed into app-private
storage (`files/models/<model>/`). The Transcribe button stays disabled
until a verified model is present. **Delete model** removes it (and any
partial download); it can be re-downloaded at any time. A download
dialog shows the size and free storage first; not enough free space
disables the Download button.

Why turbo: it is multilingual (so mixed Hindi + English / Hinglish and
Bengali work) and far stronger than base, while staying much faster
than large-v3 on a phone-class CPU. The language can be auto-detected,
or forced to English, Hindi or Bengali in the app.

## How it works

1. **Pick** — Storage Access Framework picker (`audio/*`, `video/*`).
   The file is immediately copied into app cache (survives permission
   loss); name, type, size and duration are shown when known.
2. **Extract** — MediaExtractor finds the audio track;
   MediaCodec decodes it; samples are downmixed to mono and linearly
   resampled to 16 kHz, streamed chunk-by-chunk to a PCM16 WAV on disk
   (long files never load wholly into RAM).
3. **Transcribe** — an energy-based VAD splits the WAV into
   speech-bearing windows of at most 30 seconds (the model's native
   length); silence/noise never reaches the model, which is a classic
   source of invented/looping text. Segment texts are joined.
4. **Result** — view, **Copy**, **Share**, or **Save .txt**.

Container/codec support is exactly what Android's MediaCodec supports
on the device (e.g. MP3, AAC/M4A, WAV, OGG, MP4/MOV video with AAC,
WebM/Opus, and similar). Anything Android cannot decode shows a plain
error instead of crashing.

## Background processing (1.3.0)

Downloads and transcriptions run in foreground services with a
notification (progress plus a Cancel action), so they continue when the
app is closed or the screen turns off. The Whisper recognizer is created
lazily when a job actually starts and released in a `finally` block when
the job finishes, is canceled, or the service stops. There is no resident
model cache and therefore no idle timeout. Job state and transcripts are
stored in app-private storage (`filesDir/jobs/...`,
`filesDir/transcripts/...`) so running/finished/canceled jobs are visible
when the app is reopened. Only one heavy job runs at a time (download XOR
transcription). Downloads resume from the `.part` file after process death;
a transcription restarts from the beginning after a process kill (no
per-segment checkpoint). Cancel keeps completed segments and labels them
partial.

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
  Hinglish/Bengali, but expect occasional errors on noisy audio, heavy
  code-switching mid-sentence, or very long files (transcribed in 30 s
  windows with silence skipped). The default turbo model is much
  stronger; large-v3 is available as an optional "max accuracy"
  choice. sherpa-onnx's Whisper backend only supports greedy search
  (no beam search / temperature / condition-on-previous-logs), so the
  anti-loop work is the stronger model + 30 s windows + silence
  skipping, not decoder sampling tweaks.
- Editing the transcript in-app is not supported — copy/share/save only.

See `AGENTS/COMPLETIONS/android-transcriber.md` (1.0.0),
`AGENTS/COMPLETIONS/bengali-support.md` (1.2.0) and
`AGENTS/COMPLETIONS/background-lifecycle.md` (1.3.0) for build reports.
