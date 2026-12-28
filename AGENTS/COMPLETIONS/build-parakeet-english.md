# Build: English Parakeet TDT 0.6B v2 as primary model (1.5.0)

Task: `/mnt/ee/aprojects/experiments/AGENTS/TASKS/...` (research handoff:
`/tmp/opencode/asr-research/handoff.md`, `report.md`, `completion.md`).
Branch: `feat/parakeet-english` (PR: see `gh pr view feat/parakeet-english`).
Base: `main` (1.3.0 lifecycle + 1.4.0 large-v3 removal working tree).

## What changed

- **Parakeet TDT 0.6B v2 int8 is the primary/default English model.**
  - Official sherpa-onnx release archive
    `sherpa-onnx-nemo-parakeet-tdt-0.6b-v2-int8.tar.bz2`
    (482,423,982 B, SHA-256
    `32138e576b4f074155bb3c51f3a7c242c741948b5fce2c6e670cfbf43ccd4775`)
    is downloaded with the existing `.part`/Range/resume logic, verified by
    archive size + SHA-256, extracted to `filesDir/parakeet-v2-int8/`, and
    **every extracted file** is size + SHA-256 verified:
    `encoder.int8.onnx` (42,502,569), `encoder.int8.weights`
    (609,820,416, ONNX external data — kept beside the graph),
    `decoder.int8.onnx` (7,257,753), `joiner.int8.onnx` (1,739,080),
    `tokens.txt` (9,384), `ort.config` (43,
    `SessionConfig.session.disable_prepacking=1`). Total extracted
    661,329,245 B (~631 MB). The archive is deleted after extraction.
  - `ModelSpec`/catalog: exactly two models — Parakeet (default) and
    Whisper base (English fallback). `requiredDiskBytes` accounts for the
    archive+extracted peak; free-space/delete/re-download use it.
  - Inference: vendored sherpa-onnx 1.12.29 `modelType="nemo_transducer"`,
    `transducer` encoder/decoder/joiner, top-level `tokens.txt`,
    `greedy_search`, 2 threads, CPU, 16 kHz mono. The vendored Kotlin
    binding has no ORT session-options field, so `provider=cpu` is used and
    `ort.config` is stored beside the model; on-device whether the native
    build auto-loads it / peak memory still needs validation.
- **Long files:** `AudioSegmenter.parakeetSegments` splits at pauses into
  15–20 s target chunks (hard max 30 s, min 10 s) using the existing RMS
  frame/silence detector. It never uses fixed windows: long regions are cut
  at their quietest frame (with >=10 s on both sides when possible); a
  region with no usable split stays one chunk <=30 s. Short utterances are
  kept whole. `AudioSegmenter.normalizeGain` boundedly normalizes quiet
  audio toward ~0.05 RMS (max 20x, clamp ±1). Chunks are decoded in order
  and concatenated; cancel is checked between chunks; completed chunks are
  kept as a labeled partial. One recognizer per job, released in `finally`.
- **English-only:** removed Hindi/Bengali/auto from the language enum/UI
  (legacy codes fall back to English); removed large-v3/turbo from the
  catalog; Parakeet is default, Whisper base is the fallback. Model labels
  (size/accuracy/speed/license) and a Parakeet CC-BY-4.0 / sherpa-onnx
  Apache-2.0 attribution note were added. Background services/lifecycle,
  single-job coordinator, cancel/partial, job/transcript persistence, lazy
  load/release, VAD/extraction, SAF picking, download/delete/re-download,
  and diagnostics logging are retained.
- Version 1.5.0 (versionCode 7); README updated; 47 unit tests pass
  (catalog/parakeet archive+file SHAs/totals, English-only mapping,
  Parakeet chunking/normalization, holder lifecycle, job progress, download
  math).

## Evidence (research handoff)

- sherpa-onnx package harness: FLEURS English 6.48% WER, short clips
  <=15 s 6.42% (v3 11.16/11.01, Ultra 8.51/8.56). Open ASR Leaderboard
  v2 mean 6.05. Long-file stress: whole-clip truncation past ~69 s;
  15 s silence chunks 12.71% WER on an artificial stress clip.
- Local smoke (desktop sherpa-onnx 2.0.4, per handoff): `test_wavs/0.wav`
  (7.435 s) produced the documented sentence. The app uses the vendored
  1.12.29 Android binding; device/runtime validation is still required.
- Sizes/SHAs: handoff §3; archive 482,423,982 B, extracted 661,329,245 B.
- No Pixel measurement: RTF/memory numbers are the author's Mac, a slow
  Intel container, and GitHub issue data (v3 #4557). The v2 external-data
  + `disable_prepacking` recipe is based on the v3 #4557 measurements;
  validate on Pixels.

## APK (CI-built) / CI

- Path: `/mnt/ee/aprojects/experiments/android-transcriber/app.apk`
- Version: 1.5.0 (versionCode 7)
- Size: 17,163,315 bytes
- SHA-256: `01285118ef6e16fc5680a1f9f10970522945d4e52b12bf485afd1d46c5fbe07d`
- CI: GitHub Actions run 52342136687 (branch `feat/parakeet-english`) — **passed**;
  PR #6: https://github.com/ASAYMAN69/pixel-transcriber/pull/6
- Verified locally on the downloaded artifact: `aapt` reports versionCode 7 /
  versionName 1.5.0; `apksigner` verifies (APK Signature Scheme v2);
  `lib/arm64-v8a/libonnxruntime.so` and `libsherpa-onnx-jni.so` are present;
  no model/archive file is inside the APK (models download in-app).
- Drive: replaced the previous 1.4.0 `app.apk` at file id
  `11jM59LMs_kqnJHOYxcDLa7QqURd7ofYx` (folder `stt`) with rclone/gdrive.
  Downloading that id and hashing the content returns
  `01285118ef6e16fc5680a1f9f10970522945d4e52b12bf485afd1d46c5fbe07d`,
  matching the local `app.apk` (replacement verified). rclone warned that
  its shared Google Drive client_id is retired during 2026 (non-fatal;
  a custom client_id is recommended for future uploads).

## How to test on a device

1. Install, let Parakeet download (~482 MB archive, ~631 MB extracted; check
   free space/peak), and confirm the per-file verification passes.
2. Transcribe `test_wavs/0.wav`/the documented sentence and short clips;
   check punctuation/casing and that the transcript is real English.
3. Long files (5–120 min): confirm 15–20 s pause chunks (logs), no
   truncation, ordered text, memory/thermal, and cancel/partial.
4. Quiet/noisy/mixed-rate/stereo/multi-speaker/accents; airplane mode;
   30+ min file; delete/re-download; Whisper base fallback.
5. If Parakeet fails or memory is high, fall back to Whisper base; report
   logs (diagnostics are on per job; per-segment detail in debug builds or
   with `-PbengaliDiagnostics`).

## Not tested / risks

- No physical Pixel/emulator run: on-device accuracy/RTF/memory/long-file
  behavior, archive extraction/inference with the app's 1.12.29 binding,
  and `ort.config`/`disable_prepacking` auto-loading are unverified here.
- The vendored 1.12.29 Kotlin binding does not expose ORT session options;
  if it does not auto-load `ort.config`, peak memory may be higher than the
  v3 #4557 external-data numbers. Consider bumping sherpa-onnx / wiring the
  config path after device validation.
- English-only: non-English audio is out of scope; Parakeet will not be
  reliable for it. Long-file chunking is energy-based (not Silero VAD); a
  real VAD/overlap may improve boundary words on noisy/music audio.
- The stress-chunk WER (12.71%) is from the research's artificial clip,
  not this app's files; no WER/RTF comparison vs Whisper was run on-device.
- CI/build is authoritative; the APK/hash/Drive replacement are filled in
  after the run.