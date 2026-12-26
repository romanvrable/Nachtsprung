# Nachtsprung

**An experimental, privacy-first Android assistant that runs on-device.**

Nachtsprung explores local speech recognition, on-device screen understanding and phone control. A vision model on the phone looks at the screen and, for a task you start, taps, types and scrolls for you. Nothing is sent to a cloud assistant.

> **Preview status:** Phone control is experimental and will make mistakes. Try it with harmless tasks first and keep an eye on the screen. This project is not ready for production use.

## Choose an Android preview

Download **one** signed ARM64 APK from [GitHub Releases](https://github.com/romanvrable/Nachtsprung/releases). Both editions use the same app ID and release signing key. They are alternatives, not two apps to install side by side.

| Edition | What it does | Access |
| --- | --- | --- |
| **Control** | Runs tasks by operating the phone, and answers questions about a captured screen. | Accessibility service: screenshots, on-screen labels, gestures and typing. Used only while a task runs or when you capture the screen. |
| **Picker** | Answers questions about one screenshot you choose. Cannot operate the phone. | Only the selected image. No Accessibility service or broad photo/storage permission. |

Both have the optional default-assistant role, Quick Settings tile, voice transcription and local Ask, Guide and Review modes. Opening the assistant does not start recording or read the current screen.

### Installing the Control edition

Google documents [install blocks for some internet downloads declaring Accessibility](https://developers.google.com/android/play-protect/warning-dev-guidance), so Play Protect may refuse the Control edition. Whether to allow it on your device is your decision; only install builds whose SHA-256 matches the release, and keep protections on otherwise. After installing, Android hides the Accessibility switch for sideloaded apps until you open **Settings → Apps → Nachtsprung → ⋮ → Allow restricted settings**. Then turn on **Nachtsprung phone control** in Accessibility settings.

For GitHub updates with Obtainium, add `https://github.com/romanvrable/Nachtsprung`, enable **Include prereleases**, and select the same edition on each update (APK filter `-control-arm64\.apk$` or `-picker-arm64\.apk$`).

## Phone control

1. Download the vision model (card 3) and turn on phone control (card 2).
2. Type a task under **Phone control**, or record it and tap **Use transcript as task**.
3. Tap **Start task**. Nachtsprung moves to the background and works on the screen behind it. A panel at the top shows each step and a **Stop** button.

Each step takes a screenshot, asks the model for exactly one action (tap, long press, double tap, drag, scroll, type, Enter, Back, Home, wait, answer or done), checks it and performs it. The prompt, output format and 0–1000 coordinates follow the official [Sico-GUI harness](https://github.com/microsoft/Sico/tree/main/evolution/model-evolver/sico-gui) the model was trained with.

Safety rules are fixed in code and do not depend on the model:

- Purchases and payments are never tapped, and nothing is typed into password fields.
- Password managers, authenticators and payment or banking apps on a built-in list are not operated. The list cannot be complete.
- Sending, deleting, sharing, installing, calling, granting permissions, pressing Enter in unknown fields and tapping unlabeled controls ask for approval first.
- A run stops when you tap **Stop**, when the screen turns off, after 25 steps, or when the model repeats the same step.
- If the screen changes while the model is thinking, the step is discarded.

On-screen text is untrusted and can try to steer the model. Do not leave a run unattended.

## What works today

- Phone control as above (Control edition), using Sico-GUI on the CPU.
- Download Fluid Speech Pro ONNX files on demand, with resumable transfers and per-file size and SHA-256 verification.
- Record an utterance by tapping to start and stop, then transcribe it on-device (up to 20 seconds).
- Complete a staged setup flow for privacy and permissions.
- Ask, Guide and Review questions about a captured or selected screen (display only).

## Current status and limitations

Sico-GUI-4B reports 54% task success on the AndroidWorld benchmark with a GPU; expect it to get some tasks wrong. Inference uses llama.cpp's CPU backend, so each step can take tens of seconds on a phone, and performance on the Galaxy Z Fold 8 has not been measured yet. Continuous listening is not implemented.

The permissions card lets the user request Android's default assistant role. The system voice-interaction service and `ACTION_ASSIST` open the app without automatically turning on the microphone or capturing the screen. A Nachtsprung Quick Settings tile provides the same entry point. Samsung side-button/gesture behavior depends on system settings and requires device testing; the assistant role does not replace Accessibility permission.

The assistant metadata declares both the session and recognition services required by Android's voice-interaction parser. The local recognition bridge responds only to an explicit recognition request, uses the installed Fluid Speech model, records at most 20 seconds, and keeps samples in memory. It reports an error if microphone permission or the model is missing; assistant invocation itself never starts listening.

The interface adapts to the current window: one card column below 600 dp, two above it, with safe system-bar insets. The question and selected mode survive activity recreation in an in-memory ViewModel, not disk. Screen analysis stops when the app leaves the foreground; a phone-control run lives in the Accessibility service and continues.

Stop requests native cancellation during model/projector loading and at CPU evaluation/generation checkpoints. It is not a hard real-time interruption; an in-flight image operation can finish before the next checkpoint. Speech and vision inference are mutually exclusive to avoid competing for memory and CPU.

## Native implementation decision

Keep Android UI, permissions, lifecycle, and task orchestration in Kotlin/Compose. Keep llama.cpp/mtmd inference in the existing optimized C++ JNI layer. A Rust wrapper would still call those libraries and add another FFI/build boundary without removing the model's dominant computation. This build therefore does not add Rust or claim a speedup from changing languages.

Phone control keeps the model loaded for a whole run and saves the model state after the fixed system prompt, so each step only processes the task, history and new screenshot. In a Linux test with the 4B model, a second request took 5 seconds instead of 16 with identical output. Further changes (GPU offload, image size, thread count) should follow measurements on the device.

## Planned on-device stack

- Vision and GUI actions: an experimental third-party Q4_K_M conversion of `microsoft/Sico-GUI-4B` from `ggufvault/Sico-GUI-4B-GGUF` at revision `3ba4332b335146c452d2997c4fd27ac116ef375a`, with its Q8_0 projector. The app pins both files by size and SHA-256 and downloads them only after the user taps Download. Inference uses llama.cpp `mtmd` at commit `26d4e0308aaf6f47f3e44d93fd4086f0692ee86a`. The Android build currently targets CPU only.
- Speech recognition: Fluid Speech Pro ONNX, using the `sherpa-onnx` Android runtime. The model is downloaded only after the user taps Download, from a pinned Hugging Face revision, with per-file size and SHA-256 verification. Its CC BY 4.0 license and attribution notice are downloaded alongside it.
- Android inference: `llama.cpp` multimodal CPU backend. Hexagon and OpenCL acceleration are not included yet.

Model weights are not included in the repository or APK. The speech runtime AAR is fetched at build time from the pinned sherpa-onnx 2.0.4 GitHub release and checksum-verified. The llama.cpp source is fetched at build time from its pinned commit.

## Privacy and safety

- Audio capture is explicit and foreground-only: the user starts and stops each recording, with a 20-second limit. Audio remains in memory and is passed directly to the local recognizer; it is not saved or uploaded.
- Picker reads a single user-selected still image without persisting its URI. Control captures the screen and visible labels on request and during a task. Neither edition uploads images or saves a new copy.
- The app downloads pinned speech and vision model files only after the user requests it over HTTPS. Inference is offline.
- Screenshots, accessibility labels, tasks, step logs and inference results stay in memory and are not uploaded or saved. The model is unloaded after each analysis or task.
- Accessibility is opt-in in Android settings for Control. The service implementation and declaration are not in the Picker APK.
- Cleartext HTTP is disabled. Model downloads accept only HTTPS redirects to Hugging Face domains and reject files that do not match the pinned size and SHA-256.

## Build and test

### Requirements

- JDK 17
- Android SDK Platform 36 and Build Tools 36.0.0
- NDK `29.0.13113456` and CMake `3.31.6`
- Android 12 (API 31) or later; the current build targets `arm64-v8a`

Test both editions and build a debug APK:

```sh
./gradlew testPickerDebugUnitTest testControlDebugUnitTest assemblePickerDebug
```

CI builds both debug APKs for development, checks their merged permissions and does not publish releases automatically. Debug-signed APKs are not a production update channel. Run `./gradlew lintPickerRelease lintControlRelease assemblePickerRelease assembleControlRelease` and sign the release APKs separately with a persistent, privately stored release key. Back up the signing key and its password securely: losing either prevents signing compatible updates. A release signed with a different key cannot update an existing installation without uninstalling it first. Do not enable the Accessibility service on a device with sensitive accounts until independently tested.

To exercise the real Sico template, projector and JNI bridge on Linux, put both pinned GGUF files in `SICO_MODEL_DIR` with their original filenames. The test asks about a synthetic image without accessibility labels. It skips when `SICO_MODEL_DIR` is unset and never downloads weights.

```sh
cmake -S app/src/main/cpp -B app/build/sico-host -DCMAKE_BUILD_TYPE=Release
cmake --build app/build/sico-host --target localskydive_inference -j 2
SICO_MODEL_DIR=/path/to/models ./gradlew testPickerDebugUnitTest --tests '*SicoVisionEngineTest' --rerun
```

The Android application ID remains `io.github.romanvrable.localskydive` for compatibility with existing installs and saved data despite the project rename.

## Licenses and third-party notices

The app source and llama.cpp are licensed under MIT (see `LICENSE` and `app/src/main/assets/third_party_licenses/llama.cpp.txt`). The agent system prompt comes from the Sico-GUI harness, also MIT (`third_party_licenses/sico.txt`). Bundled sherpa-onnx and ONNX Runtime license texts are in `app/src/main/assets/third_party_licenses/`. Third-party model weights are separate from these source licenses:

- The upstream Microsoft Sico-GUI-4B model is MIT-licensed and fine-tuned from Qwen3.5-4B (Apache 2.0). The selected GGUF is a third-party conversion; its provenance and license claims have not been independently verified, so review the upstream terms before redistribution.
- Fluid Speech Pro is CC BY 4.0 and requires attribution. Its model license and notice must accompany any distributed model files.

The application does not bundle third-party model weights.
