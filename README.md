# Pixel Transcriber

On-device speech-to-text for the Google Pixel 8 (Tensor G3). Pick any
audio or video file Android can decode, and the app transcribes it
entirely on the phone — no server, no uploads, no account. This build is
**English-only**: it uses NVIDIA Parakeet TDT 0.6B v2 (default) with an
optional Whisper base fallback. Hindi/Bengali/auto-detect are not offered
in this build.

- **Platform:** Pixel 8 / Tensor G3, **arm64-v8a only**. minSdk 26, targetSdk 35.
- **Stack:** Kotlin + Jetpack Compose. Android MediaExtractor/MediaCodec
  for audio extraction (no FFmpeg bundled), sherpa-onnx (JNI) for
  on-device Whisper/Parakeet inference.
- **License:** MIT (app code). sherpa-onnx itself is Apache-2.0; the
  Parakeet weights are © NVIDIA, CC-BY-4.0; the Whisper model is
  downloaded from Hugging Face under its upstream terms.

## The model is NOT in the APK

By design, **no speech-model file (.onnx/.bin/.gguf/.pt) is inside the
APK or this repo** — the APK is only code + native libraries. On first
use the app downloads the model in-app:

| Model | Files | Total (decimal) | Role |
|---|---|---|---|
| **Parakeet TDT 0.6B v2** (default, English) | archive `sherpa-onnx-nemo-parakeet-tdt-0.6b-v2-int8.tar.bz2` 482,423,982 B → extracted `encoder.int8.onnx` 42,502,569 · `encoder.int8.weights` 609,820,416 · `decoder.int8.onnx` 7,257,753 · `joiner.int8.onnx` 1,739,080 · `tokens.txt` 9,384 · `ort.config` 43 | **661,329,245 B (~631 MB)** extracted (archive + extracted peak ~1.14 GB) | Default English. Strongest English in the sherpa-onnx package harness (6.48% FLEURS / 6.42% short WER), punctuation/casing, 2 threads CPU. Weights CC-BY-4.0 (NVIDIA); export Apache-2.0 (sherpa-onnx). |
| Whisper base (English fallback) | `base-encoder.int8.onnx` 29,120,534 B · `base-decoder.int8.onnx` 130,672,026 B · `base-tokens.txt` 816,730 B | **160,609,290 B (~161 MB)** | Fallback only; weaker; may loop/hallucinate. Apache-2.0. |

Parakeet uses its own 9,384-byte `tokens.txt`; Whisper base uses the
shared 816,730-byte Whisper tokens. Sizes/SHA-256 are pinned in
`ModelSpec`/`ModelManager.kt`. Parakeet is downloaded as the official
tar.bz2 archive (482,423,982 B, SHA-256
`32138e576b4f074155bb3c51f3a7c242c741948b5fce2c6e670cfbf43ccd4775`),
verified with the archive size/SHA-256, extracted into
`files/parakeet-v2-int8/`, and every extracted file (including
`encoder.int8.weights` and `ort.config`) is verified before use; the
archive is then removed. Whisper files download individually to a `.part`
file with HTTP Range resume, are verified with exact size + SHA-256, then
atomically renamed into app-private storage. The Transcribe button stays
disabled until a verified model is present. **Delete model** removes the
model and any archived/partial download; it can be re-downloaded at any
time. A download dialog shows the size (including the Parakeet
archive+extracted peak) and free storage first; not enough free space
disables the Download button.

Why Parakeet: it is English-only and the strongest English model in
the sherpa-onnx package harness (6.48% FLEURS / 6.42% short-clip WER),
with punctuation/casing, a normal encoder/decoder/joiner layout, and a
commercial-friendly license (NVIDIA weights CC-BY-4.0; sherpa-onnx export
Apache-2.0). It is ~631 MB extracted. The app is English-only for now
(Hindi/Bengali/auto-detect removed); Whisper base is the fallback.

## How it works

1. **Pick** — Storage Access Framework picker (`audio/*`, `video/*`).
   The file is immediately copied into app cache (survives permission
   loss); name, type, size and duration are shown when known.
2. **Extract** — MediaExtractor finds the audio track;
   MediaCodec decodes it; samples are downmixed to mono and linearly
   resampled to 16 kHz, streamed chunk-by-chunk to a PCM16 WAV on disk
   (long files never load wholly into RAM).
3. **Transcribe** — Parakeet splits the WAV at pauses into 15–20 s
   target chunks (hard max 30 s, min 10 s, never fixed windows) with a
   lightweight RMS/silence detector and normalizes quiet gain before each
   chunk; Whisper base uses the existing 30 s VAD windows. Chunk texts
   are concatenated in order. Silence/noise never reaches the model,
   which is a classic source of invented/looping text.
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
- Parakeet is **English-only** and does not detect language; non-English
  audio is out of scope for this build. It must be split at pauses into
  15–20 s chunks (hard max 30 s); whole-clip decoding can truncate past
  ~69 s, which is why the chunker exists. Very quiet input is gain
  normalized (bounded). The vendored sherpa-onnx 1.12.29 Kotlin binding
  exposes no ORT session-options field, so the app uses `provider=cpu`
  with `ort.config` (`SessionConfig.session.disable_prepacking=1`) stored
  beside the model; on-device peak memory and whether the native build
  auto-loads it still need validation. No Pixel/emulator measurement was
  made for RTF/memory/accuracy; validate on target devices.
- Whisper *base* is the English fallback: fast and small (~161 MB) but
  weaker, and can loop/hallucinate on noisy audio or long files (30 s
  VAD windows). sherpa-onnx's Whisper backend only supports greedy
  search (no beam search/temperature), so anti-loop work is the stronger
  model + silence windows, not decoder sampling tweaks.
- Editing the transcript in-app is not supported — copy/share/save only.

See `AGENTS/COMPLETIONS/android-transcriber.md` (1.0.0),
`AGENTS/COMPLETIONS/bengali-support.md` (1.2.0),
`AGENTS/COMPLETIONS/background-lifecycle.md` (1.3.0) and
`AGENTS/COMPLETIONS/remove-large-v3.md` (1.4.0) and
`AGENTS/COMPLETIONS/build-parakeet-english.md` (1.5.0) for build reports.
