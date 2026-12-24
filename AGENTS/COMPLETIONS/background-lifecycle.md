# Background/foreground lifecycle (1.3.0)

Task: `/mnt/ee/aprojects/experiments/AGENTS/TASKS/android-background-lifecycle.md`
Branch: `feat/background-lifecycle` (PR #5: https://github.com/ASAYMAN69/pixel-transcriber/pull/5 )
Base: `feat/bengali-language` (includes the 1.2.0 Bengali commit `9111807`)

## What changed

### Model lifecycle (lazy load + offload)
- New `ModelHolder<T>`: lazily creates one resource on first `getOrCreate`,
  returns the cached instance afterwards, and `release()` clears it (safe to
  call twice). It is intentionally **not** a singleton.
- `Transcriber` takes an optional external holder. The foreground service
  creates one holder per job and passes it in; `Transcriber` loads the
  `OfflineRecognizer` only when there are speech ranges to decode, and the
  service releases the holder in a `finally` block on finish, cancel,
  failure, or service destruction. When `Transcriber` creates its own holder
  (simple callers), it releases it in its own `finally`.
- No recognizer is created at app start, in `Application`, or while idle.
  There is no resident model cache and therefore **no idle timeout**: the
  model is unloaded as soon as the job ends. If a caller keeps a holder
  alive, it must release it after its own idle window (documented in
  `ModelHolder.kt`).
- One recognizer per job (not per 30 s segment); `numThreads=4` is reused.

### Detached download (`DownloadService`)
- Foreground service (`dataSync`) with a progress notification and a
  "Another job is running" busy state. The actual download still goes
  through `ModelManager.download`, so the existing `.part` + HTTP Range
  resume, exact-size and SHA-256 verification, and atomic rename are
  unchanged (not weakened).
- Progress is persisted in `DownloadRepository` (SharedPreferences) and the
  partial bytes remain in the `.part` file. After process death,
  `START_STICKY`/on-reopen resumes from the `.part` and re-verifies before
  use. A failed download leaves the `.part` for a retry and posts an error
  notification.
- Single job: a download cannot start while a transcription runs and vice
  versa (`JobCoordinator`, process-wide; the UI also blocks the action and
  shows a message). Model deletion is blocked while any job/download runs.

### Detached transcription (`TranscriptionService`)
- Foreground service (`dataSync`) with a notification showing the file name,
  extraction/loading/transcribing stage, segment progress, and a **Cancel**
  action. A partial wake lock is held for the job (10-minute timeout) to
  keep the CPU running; it is released in `finally`.
- Extracts to a job WAV, verifies the model SHA-256 once, loads the model
  lazily, transcribes VAD 30 s windows, and checks cancel between segments
  (and before model load). The in-progress 30 s native decode cannot be
  preempted; cancellation stops promptly after it and releases the stream
  and recognizer in `finally`.
- Persists the job (`filesDir/jobs/<id>/job.json` via `JobStore`) with id,
  input name/path, model, language, status/phase, timestamps, progress,
  result path/text, partial flag and error; writes transcripts to
  `filesDir/transcripts/<id>.txt` (or `.partial.txt`). On reopen the UI
  shows running/finished/canceled/failed jobs and the transcript.
- Completion/failure/cancellation posts a notification. The UI also shows
  progress, a Cancel button, and the result (copy/share/save) when the app
  is open or reopened. Starting a job while another runs shows a clear
  message instead of running two jobs.
- Cancellation policy: **completed segments are kept** and the job is marked
  CANCELED/partial (the UI labels it "Partial (canceled)"). Nothing is
  silently discarded.
- Process death: `START_STICKY` restarts the service. A download resumes
  from `.part`; a transcription **restarts from the beginning** (no
  per-segment checkpoint). A stale RUNNING record left by a force-stop is
  detected by the UI (freshness heartbeat + no in-process active job) and
  offers a "Restart job" action. The job record has a 5 s heartbeat so a
  live job is not mistaken for a stale one.

### UI/permissions/manifest
- `MainActivity` now starts services instead of doing work in
  `rememberCoroutineScope`; it observes `JobRepository`/`DownloadRepository`
  for progress/results, offers Cancel, blocks model deletion during active
  work, and handles file-copy state separately.
- `POST_NOTIFICATIONS` is requested on Android 13+; if denied, the app
  continues with in-app progress/results and shows an explanatory note that
  background notifications will not appear. Foreground-service notifications
  are still posted by the system for the running service.
- Manifest declares both services with
  `android:foregroundServiceType="dataSync"` (the correct type for long
  downloads/processing on targetSdk 35) and the
  `FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_DATA_SYNC`, `WAKE_LOCK` and
  `POST_NOTIFICATIONS` permissions. Services are `exported="false"`; the
  notification content intent opens the exported launcher activity.
- Version bumped to 1.3.0 (versionCode 4). README documents the behavior.

## Tests

- `ModelHolderTest` (3): lazy creation, caching, idempotent release, fresh
  holder after release.
- `JobRecordTest` (6): progress fraction/clamping, `isRunning`,
  `copyWith` field preservation/defaults.
- `DownloadStateTest` (4): fraction math, zero/unknown total, clamping,
  error state.
- Existing tests (AudioSegmenter 10, ModelSpec 9, LinearResampler 4,
  TranscriptionLanguage 4) still pass.
- Total: 40 unit tests, 0 failures (`:app:testDebugUnitTest`). CI runs the
  same task and passed.

## APK (CI-built, delivered to `app.apk`)

- Path: `/mnt/ee/aprojects/experiments/android-transcriber/app.apk`
- Version: 1.3.0 (versionCode 4)
- Size: 16,158,785 bytes
- SHA-256: `fd95431a99f08b26900d7fe0a74e4b7df93a236423499fa732a3b89f06fea623`
- Built by GitHub Actions (workflow "Build APK") for PR #5:
  - run 51643169445 (push) — passed
  - run 51643205679 (PR) — passed
- Verified locally on the downloaded artifact: `aapt` reports versionCode 4 /
  versionName 1.3.0; `apksigner` verifies (APK Signature Scheme v2);
  `lib/arm64-v8a/libonnxruntime.so` and `libsherpa-onnx-jni.so` are present;
  no `.onnx`/`.gguf`/`.pt`/`.pth`/`.ckpt` model file is inside the APK.

## How to test on a device (suggested)

1. Install the APK, download the default turbo model, then background the app
   or lock the screen. Confirm the download notification keeps advancing and
   that reopening the app shows the same progress; after completion, the
   model is usable and the notification says it is ready.
2. Transcribe a long file (several minutes). Close the app or lock the
   screen. Confirm the transcription notification/progress continues, then
   reopen the app: the job shows FINISHED and the transcript is available
   (Copy/Share/Save .txt). If it was killed and restarted, the transcription
   restarts from the beginning (expected) and still completes.
3. Press Cancel (UI button or notification action) mid-job. Confirm the job
   becomes CANCELED (partial if any segments finished, clearly labeled), the
   partial transcript is visible/savable, and the model is released (job
   ends; no resident recognizer).
4. Force-stop the app mid-job and reopen: a "Previous job interrupted" card
   offers Restart. For a download, reopening/resuming should continue from
   the `.part` file and re-verify.
5. Deny notification permission (Android 13+): the app still transcribes and
   shows progress/results in-app, with a note that background notifications
   are off.

## Not tested / risks (no device or emulator was available)

- **No runtime/device verification was performed.** Everything above is
  code review plus unit tests and a CI-built APK; the behaviors in "How to
  test" still need a real Pixel/device run.
- Force-stop: `START_STICKY` does not restart after an explicit force-stop;
  the stale-RUNNING card + Restart is the recovery path. A process kill
  (not force-stop) may auto-restart the service and, for transcription,
  restart from the beginning.
- OEM battery managers / aggressive app killers can stop a foreground
  service or the process; the persisted state remains, but timely resume
  is not guaranteed. Test on the target device's battery settings.
- Android 14+ foreground-service rules: starting a `dataSync` FGS from the
  background is restricted. Jobs are started from the foreground activity
  (or resume via START_STICKY while the system considers the app
  eligible); notification Cancel while the service is running operates on
  the existing instance. A rare background-start rejection could leave a
  persisted RUNNING job until the user reopens/restarts it.
- `dataSync` is a broad type; it is appropriate for large model downloads
  and long CPU transcription, but OEMs/Android may still impose usage
  expectations. The task guidance asked for the correct type per target SDK;
  `dataSync` is used for both services.
- Cancellation during audio extraction cannot preempt `MediaCodec`
  extraction (no cancel hook in `AudioExtractor`), so Cancel may take until
  extraction finishes before marking CANCELED. Transcription cancellation
  is checked between 30 s segments.
- A transcription is not resumed mid-job after process death (restarts from
  the beginning). Downloads resume from `.part`.
- Stale-job detection relies on the 5 s heartbeat and the in-process
  active-job flag; a job that is alive but momentarily not heartbeating
  (e.g. very slow model load on a weak device) could briefly be considered
  stale if no heartbeat occurred for >15 s. The Restart action would
  re-run the job; the coordinator prevents concurrent heavy jobs.
- Notification permission denial on Android 13+ is handled in-app; the
  system FGS notification may still be visible in the foreground-service
  task manager depending on OEM/version.
- No automated UI/instrumented tests were added; the 40 JVM unit tests
  cover holder lifecycle, job progress/state copying, and download math
  only. The services themselves are Android-bound and were not unit-tested.

## Prior builds

- 1.2.0 Bengali APK (superseded by this 1.3.0 build): 16,130,745 bytes,
  SHA-256 `88228ffd3f5c59c94e80efe22e48e1a79b84c8ea020eb4afb4c484d181065320`
  (see `AGENTS/COMPLETIONS/bengali-support.md`).
- 1.1.0 turbo APK: `a7b68527…2cbb`, 16,130,249 bytes (see
  `AGENTS/COMPLETIONS/android-transcriber.md`).