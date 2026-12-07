# AttoVoca عربي — Arabic TTS for Android

Native Android app for the [Attoworks Attovoca](https://huggingface.co/oddadmix/atto-voca-arabic) 0.14 M fine-tuned Arabic (MSA) Tiny-Voca TTS: **8 voices** (assistant / news / story / promo × female / male), 24 kHz audio, fully on-device.

Same pipeline as the [web app](https://github.com/MahmoudMabrok/atto-voca-tts-web):

```
text → numbers as words → sentence split
     → [CATT v2 diacritization (ONNX) → MSA phonemes + stress]
     → ≤500-token chunking → TTS ONNX → 0.12 s gaps → 0.9 peak-norm → PCM16 WAV
```

The Kotlin phonemizer and CATT ports were verified **identical to the Python originals** on a 30-sentence battery (`:core:test`, see below).

## Features
- 8 voices with sample previews, speed (0.5–2×), pitch (±5 semitones), intonation-range controls
- Compare mode: synthesizes all 8 voices at once, plus sequential playthrough
- Result card with seek bar, diacritized text display, and WAV save (SAF)
- **Download on first launch**: the CATT diacritizer (~82 MB) is fetched from the
  official [catt v2 release](https://github.com/abjadai/catt/releases/tag/v2) the first
  time you open the app (resumable, cached). The ~3.8 MB TTS model ships in the APK.

## Build

Requirements: Android SDK (35), JDK 17+ (build uses 17 bytecode via Kotlin 2.1.21 / AGP 8.9.3).

```bash
./gradlew :app:assembleRelease     # unsigned APK in app/build/outputs/apk/release/
./gradlew :core:test               # frontend/CATT parity test (needs CATT weights, see below)
```

Sign for distribution:

```bash
apksigner sign --ks your.keystore --out app-release.apk app-release-unsigned.apk
```

## Parity test

`core/src/test/.../ParityTest.kt` replays 30 Arabic sentences through the Kotlin
frontend+CATT and diff-checks ids/stress/diacritization against `ref_frontend.json`
(generated from the live Python stack — Python is ground truth). It also compares the
49-symbol vocabulary with the trained model.

Set `CATT_DIR` to a folder containing `encoder.onnx` / `decoder.onnx`
(e.g. `catt_tashkeel/onnx_models/ed_model`):

```bash
CATT_DIR=$PWD/.../ed_model ./gradlew :core:test
```

Without the weights the test is skipped gracefully.

## APK size

The universal APK bundles onnxruntime native libs for arm64-v8a, armeabi-v7a and x86_64
plus the 3.8 MB TTS model and voice samples: **~74 MB compressed** (~60 MiB
per-ABI if you strip ABIs via an `abiSplit` build). The CATT diacritizer is not in the
APK — it is downloaded (~82 MB) on first launch.

| component | size |
|---|---|
| TTS model (`model.onnx` + `model.json`) | 3.8 MB (in APK) |
| Voice sample previews (40 WAV) | 12 MB (in APK) |
| onnxruntime .so ×3 ABIs | ~50 MB (in APK) |
| CATT diacritizer | ~82 MB (first-launch download) |

## Structure
- `core/` — pure-JVM Kotlin: phonemizer (`ArFrontend`), CATT ONNX inference
  (`catt/`), TTS engine (`TtsEngine`/`TtsModel`), number expansion. Parity-verified.
- `app/` — Android UI: asset bootstrap + CATT auto-download, voice grid, seekable
  static-mode `AudioTrack` playback, compare mode, SAF WAV export.
