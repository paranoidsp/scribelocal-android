# ScribeLocal

**100% offline, on-device Android meeting recorder & transcriber with speaker diarization.**

Built for long in-person meetings (1–3+ hours). No cloud uploads, no accounts, no subscriptions—audio and transcripts stay strictly on your phone.

## Install via Obtainium

1. Open **Obtainium** on Android and tap **Add App**.
2. Paste this repository URL:
   ```
   https://github.com/paranoidsp/scribelocal-android
   ```
3. Tap **Add** and install the signed release APK.

## Features

- **Reliable Background Recording**: Uses an Android Foreground Service (`FOREGROUND_SERVICE_MICROPHONE`) with a persistent ongoing notification banner (Pause / Resume / Stop), partial wake lock, and periodic WAV header flushing so multi-hour meetings are never lost.
- **Runtime Model Downloads**: Browse, download, switch, and delete models directly inside the app from official `sherpa-onnx` GitHub Releases:
  - **English (Primary, Highest Accuracy)**: NVIDIA Parakeet TDT 0.6B v2 (INT8, CC-BY-4.0), Moonshine Base EN (INT8, MIT)
  - **Multilingual & Indian Languages (English, Hindi, Telugu, Sanskrit)**: OpenAI Whisper Large-v3 Turbo (INT8, MIT), Whisper Small (INT8, MIT), Whisper Base (INT8, MIT), plus NVIDIA Parakeet TDT 0.6B v3 (25 European languages, CC-BY-4.0)
- **Speaker Diarization**: Automatically separates voices (`Speaker 1`, `Speaker 2`, …) on-device using **Pyannote Segmentation 3.0** (MIT) + **3D-Speaker ERes2Net** (Apache 2.0), with tap-to-rename speakers across the whole meeting.
- **Silero VAD**: Skips silence and segments long meetings into memory-safe chunks.
- **Local Storage & Export**: Room SQLite database + local WAV files, built-in audio player with tap-to-seek timestamps, re-transcription with any installed model/language, and Markdown/text export.

## Build from Source

1. Download the `sherpa-onnx` Android AAR into `app/libs/sherpa-onnx-2.0.4.aar`:
   ```bash
   mkdir -p app/libs
   curl -fSL -o app/libs/sherpa-onnx-2.0.4.aar \
     https://github.com/k2-fsa/sherpa-onnx/releases/download/v2.0.4/sherpa-onnx-static-link-onnxruntime-2.0.4.aar
   ```
2. Build debug or signed release APK:
   ```bash
   ./gradlew assembleDebug
   # or with keystore.properties configured:
   ./gradlew assembleRelease
   ```

## Licenses

App source code is licensed under the **MIT License**.
Runtime engine and downloadable models carry their respective permissive open-source licenses (`sherpa-onnx` Apache 2.0, NVIDIA Parakeet CC-BY-4.0, OpenAI Whisper MIT, Moonshine MIT, Silero VAD MIT, Pyannote Segmentation 3.0 MIT, 3D-Speaker Apache 2.0).
