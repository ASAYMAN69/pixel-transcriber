# Completion: Stronger on-device Whisper model (v1.1.0)

Date: 2026-12-24
Status: Code complete, unit-tested, CI-built, locally inference-tested on CPU.
**Not tested on a real Pixel 8** (see "Not tested" below).

> Historical 1.1.0 report. The optional `whisper-large-v3` catalog entry was
> removed from the app in 1.4.0 (see `remove-large-v3.md`); this report
> describes the catalog as it existed then.

## Model chosen and why

Default: **Whisper large-v3-turbo (multilingual, int8)**
(`csukuangfj/sherpa-onnx-whisper-turbo`). It is multilingual (mixed
Hindi + English / Hinglish works), much stronger than Whisper base, and
a pruned 4-decoder-layer large-v3 that is ~4x faster than large-v3.
int8 keeps it ~1.04 GB on disk.

Optional choices in the app:
- **Whisper large-v3 (multilingual, int8)** — max accuracy, ~1.78 GB,
  slower.
- **Whisper base (multilingual, int8)** — fast/low-storage fallback only,
  NOT default; it is the model most prone to loops/hallucinations.

Distil models were not used (distil-large-v3 is English-only and would
break Hinglish), per the task.

Note on sizes: the task text estimated the turbo int8 model at ~1.67 GB.
The actual HF files sum to **1,036,613,791 bytes (~1.04 GB decimal /
961 MiB)**; the ~1.67 GB figure appears to be a mix-up (it is closer to
large-v3's binary size). The app and this report use the verified HF
sizes. Base is 160,609,290 B (~161 MB decimal / 153 MiB), not ~147 MB.

## Model files, sizes, SHA-256 (verified 2026-12-24)

The three Whisper repos share one byte-identical `tokens.txt` (same
Whisper tokenizer): SHA-256
`b34b360dbb493e781e479794586d661700670d65564001f23024971d1f2fa126`,
816,730 bytes.

### Default — whisper-turbo (total 1,036,613,791 B)

| File | Size (B) | SHA-256 |
|---|---:|---|
| `turbo-encoder.int8.onnx` | 674,716,297 | `b02dcdf54f348741e93fe732b67d933c8dcb6735655f710640143081db38878b` |
| `turbo-decoder.int8.onnx` | 361,080,764 | `20accd02388482eb3a46bd615631adfdc85e1eb2c7db9ea3f02a40ffe6b81547` |
| `turbo-tokens.txt` | 816,730 | `b34b360dbb493e781e479794586d661700670d65564001f23024971d1f2fa126` |

All three were downloaded from the HF URLs and hashed locally; the
encoder and decoder match the task's values exactly.

### Optional max accuracy — whisper-large-v3 (total 1,775,753,918 B)

| File | Size (B) | SHA-256 |
|---|---:|---|
| `large-v3-encoder.int8.onnx` | 766,671,985 | `d531cf17248acc43e8c09b472a0877055e770877857a5332fc1304b36534ec85` |
| `large-v3-decoder.int8.onnx` | 1,008,265,203 | `ebc6bfd88e162a46cb3edee8a7e727e1dcbc65cabecb19e2573695e4d495e1af` |
| `large-v3-tokens.txt` | 816,730 | `b34b360dbb493e781e479794586d661700670d65564001f23024971d1f2fa126` |

Sizes/hashes were taken from the Hugging Face API tree (LFS oid) and the
tokens file was downloaded and hashed. large-v3 was not downloaded/inferenced
locally (to save ~1.8 GB); the catalog pins the upstream values.

### Fast fallback — whisper-base (total 160,609,290 B)

| File | Size (B) | SHA-256 |
|---|---:|---|
| `base-encoder.int8.onnx` | 29,120,534 | `0b8fb1304b6109976038efff5ace81720e00386f3ff6b54ee8c75291ca0a1e11` |
| `base-decoder.int8.onnx` | 130,672,026 | `9759d217388a01b3a4c7c15533201067b48ae819c4daafc8624e64b9409dc02d` |
| `base-tokens.txt` | 816,730 | `b34b360dbb493e781e479794586d661700670d65564001f23024971d1f2fa126` |

All three were downloaded and hashed locally; they match the values
already pinned by the previous version.

## Code changes

- `ModelManager.kt`
  - Catalogue of the three models with exact file names, sizes, SHA-256,
    repos, per-model storage dirs, and default (turbo).
  - Streaming download with 256 KiB buffers (never loads a 1 GB file into
    RAM), HTTP `Range` resume from `.part`, atomic `.part` -> final rename,
    size + SHA-256 verification while streaming, up to 2 attempts per file
    (corrupt complete files are re-fetched from byte 0), clear
    resume/retry errors, free-space reporting (`StatFs`), and delete of
    the model dir including partials.
  - `formatSize` uses decimal units (1 KB = 1000 B) and `Locale.ROOT`.
- `AudioSegmenter.kt` (new, pure Kotlin/JVM-testable)
  - 30 ms frames / 10 ms hop, speech threshold -60 dBFS, merges pauses
    <= 0.7 s, drops blips < 0.3 s, splits regions > 30 s at the quietest
    frame with >= 10 s on each side, and provides a 30 s fallback window
    splitter. This is the VAD/segmentation step; sherpa-onnx's Whisper
    API itself has no VAD option.
- `Transcriber.kt`
  - Uses the selected model's encoder/decoder/tokens (picked by role, not
    hard-coded names).
  - Two passes over the WAV: measure frame energy, then decode only the
    speech-bearing ranges (<= 30 s each). Silence/noise never reaches the
    model; long files are split at quiet points.
  - Verifies the model's SHA-256 before decoding (the UI does one pass
    and shows progress, then passes `verifyIntegrity = false`).
  - Decoding: `greedy_search` only. sherpa-onnx's Whisper implementation
    supports only greedy search (verified in v1.12.29 and current master);
    beam search, temperature and condition-on-previous-logs are not
    exposed for Whisper, so setting another value would exit the process.
    The anti-loop work is the stronger model + VAD segmentation + 30 s
    native windows, not decoder sampling hacks.
- `MainActivity.kt`
  - Model picker (radio rows) for turbo / large-v3 / base, with size,
    installed status, per-model description and a "default" badge;
    selection persisted in SharedPreferences (default turbo).
  - Download confirmation dialog showing size and free storage (disabled
    if there is not enough space), live byte progress
    (`downloaded / total · current file`), delete, and "Download again"
    when a previous SHA check failed.
  - Transcription does one SHA-256 pass with an honest status label,
    then transcribes; corrupt models surface a "re-download" path.
  - Version 1.1.0 (`versionCode` 2) in `app/build.gradle.kts`.
- Tests
  - `ModelSpecTest`: default is turbo, all three totals, file-name/hash
    format, per-repo URLs, shared tokens hash, language mapping, WAV
    header, decimal size formatting.
  - `AudioSegmenterTest` (new): frame constants, digital-silence RMS,
    tone/silence detection, one speech segment for 20 s silence + 5 s
    tone, short-pause merging, long-gap splitting, 36 s region split at
    the quiet point with 10 s minimum chunks, fallback windows, short
    files.
  - Existing resampler/WAV tests unchanged and still passing.
- `README.md`: new model table (sizes/roles), VAD segmentation,
  greedy-only limitation, updated build/version notes.

## Before/after test (real inference, local CPU)

Runtime: sherpa-onnx v1.12.29 Linux x86-64 shared build, int8 models,
4 threads. Same model files the app downloads (all SHA-256 verified).
Audio: public sherpa-onnx test WAVs with known transcripts (`0.wav`,
`1.wav`, `test_wavs/trans.txt`), plus a generated 25 s file of 20 s of
digital silence + the first 5 s of `0.wav`.

| Input | Model | Output |
|---|---|---|
| 20 s silence + 5 s speech (25 s) | base | `[BLANK_AUDIO]` (missed the speech) |
| 20 s silence + 5 s speech (25 s) | turbo | `you` (partial/hallucinated) |
| Speech only (first 5 s) | base | `After early nightfall, the yellow lamps would light up here and there, the squalid qu-` (cut off by the 5 s clip) |
| Speech only (first 5 s) | turbo | `after early nightfall the yellow lamps would light up here and there the squalid corp` (cut off by the 5 s clip) |
| `0.wav` (13 s clean, known text) | turbo | `after early nightfall the yellow lamps would light up here and there the squalid quarter of the brothels` (clean) |
| `1.wav` first 30 s (known text) | turbo | `god as a direct consequence ... for ever ... a blessed soul in heaven` (matches the known transcript, including `for ever`; base had `forever`) |

Interpretation: without segmentation, 20 s of silence in front of the
speech made either model output a placeholder/one word instead of the
speech. The new `AudioSegmenter` isolates the speech range (the unit test
checks exactly this 20 s silence + 5 s speech case) and the app decodes
only that range, which yields clean text. The 5 s clip ends mid-word
("qu-"/"corp"), so its truncated endings are the clip, not the model.

The clean 13 s/30 s samples show both models are usable on clean speech;
turbo is at least as accurate and handles the "for ever" spacing the
base model got wrong. Turbo is slower on CPU (25 s for 13 s audio vs
base's ~4 s); the app targets a phone CPU path with 4 threads, and
large-v3 is slower still.

## APK (CI-built)

- Path: `/mnt/ee/aprojects/experiments/android-transcriber/app.apk`
- Version: 1.1.0 (versionCode 2), package `com.asayman69.pixeltranscriber`,
  minSdk 26, targetSdk 35, arm64-v8a only.
- Size: **16,130,249 bytes** (~15.4 MiB / 16.1 MB decimal).
- SHA-256: **`a7b685272ff477de57296d981277797edf17b6f70549b31b545e661ef92a2cbb`**
- Built by GitHub Actions run **51633921454** (PR #3, commit `ba8af16`),
  success in 2m56s. The push run (51633886809) also succeeded.
- Signature: CI-generated throwaway keystore; `apksigner verify` says
  **Verifies** (v2 scheme; v1/v3 false). Signer cert SHA-256:
  `966aea01e107c9eb5895dae672eaaa0ff2ac133f9247634628c31f56ad71c237`.
- APK content checks: no `.onnx/.gguf/.pt/.pth/.ckpt` files inside;
  arm64 libs present (`libonnxruntime.so`, `libsherpa-onnx-{jni,c-api,cxx-api}.so`,
  `libandroidx.graphics.path.so`); `aapt dump badging` confirms the
  package/version/ABI above.

## Branch / PR / CI

- Branch: `feat/stronger-whisper-model` (commit `ba8af16`,
  "Upgrade default Whisper model to large-v3-turbo with VAD segmentation").
- PR: https://github.com/ASAYMAN69/pixel-transcriber/pull/3
- CI (workflow "Build APK"):
  - push run: https://github.com/ASAYMAN69/pixel-transcriber/actions/runs/51633886809 — success
  - PR run (APK source): https://github.com/ASAYMAN69/pixel-transcriber/actions/runs/51633921454 — success (2m56s)
- This completion file was added in a documentation-only commit on the
  same branch (app code unchanged). A rebuild from it would use a fresh
  CI signing key, so the delivered `app.apk` above is the artifact from
  the code-commit run 51633921454; the app code is identical.

## Test status

- **Unit tests: 23/23 pass** (AudioSegmenterTest 10, ModelSpecTest 9,
  LinearResamplerTest 4), 0 failures/errors, via
  `:app:testDebugUnitTest` locally and in CI.
- **Local CPU inference:** before/after as tabled above (base vs turbo,
  clean and silence-heavy inputs); all turbo model files SHA-256
  verified against the pinned values.
- **APK content/signature:** `aapt dump badging`, `apksigner verify -v`,
  and `unzip -l` as described above (green).
- **Build:** local `./gradlew :app:assembleRelease` (JDK 17 + local SDK)
  exit 0; CI ran unit tests + `assembleRelease` + the APK content check
  green.
- The sherpa-onnx Android native libs are the official v1.12.29 arm64
  build, downloaded and SHA-256 verified by the Gradle task.

## Not tested / risks

- No real Pixel 8 (or any Android device/emulator) test: on-device
  transcription, the in-app download UI (first-run ~1.04 GB over mobile
  Wi-Fi/data), file picking, MediaCodec extraction from real media,
  Copy/Share/Save, and long-file memory/thermal behavior were not run
  on hardware. The APK is arm64-v8a only; there is no x86_64 emulator
  image.
- The Linux inference used the same sherpa-onnx version and int8 model
  files, which strongly indicates model/API compatibility, but the
  Android JNI path remains the true end-to-end test.
- Large-v3 was not downloaded or run locally (~1.78 GB); its catalog
  entries are HF-verified but un-inferenced here.
- Storage/first-run time: ~1.04 GB default (or ~1.78 GB for large-v3)
  plus temporary extraction; the app warns/disables download when free
  space is insufficient. On slow mobile connections the first run takes
  a while; resume is implemented.
- Turbo is substantially heavier than base on CPU. On a phone it should
  be much faster than the CPU Linux timing, but long files and low-end
  devices may be slow; base remains available as the fast fallback.
- No beam search/temperature/VAD option exists in sherpa-onnx's Whisper
  API; segmentation is the app's own energy-based VAD. Very quiet speech
  below ~-60 dBFS could be treated as silence (rare for phone audio).
- The CI-generated signing key changes per run; use a persistent keystore
  secret (or uninstall) for in-place upgrades. The delivered APK is
  signed with the run 51633921454 key.