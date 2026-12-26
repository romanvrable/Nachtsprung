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

### First run

The app guides you through setup; every step can be skipped and **Run setup again** brings it back.

1. **What it does** and what it can read.
2. **Turn on phone control** (Control only). If Android blocks the switch, try it once, then tap **Open App info → ⋮ → Allow restricted settings** and return. Setup moves on by itself once the switch is on.
3. **Download** the screen-reading model (about 3.3 GB). The download runs as a foreground service with a notification, so folding the phone or switching apps does not cancel it. It shows size, percentage and time left, says exactly how much storage is missing, warns on metered networks, pauses rather than moving to mobile data unasked, and resumes where it stopped.
4. **Optional extras:** voice typing (about 0.8 GB), Nachtsprung as default assistant, and the Quick Settings tile.
5. **A harmless first task** is put in the task box. Nothing runs until you tap **Start**.

## Phone control

1. Say what you want: type it, tap the mic, or tap an example (examples only fill the box). The assistant gesture and Quick Settings tile open this box over the app you are in.
2. Tap **Start**. Nachtsprung works on the screen behind it. Its cursor stays on screen with a thought bubble showing what it is doing: the model's reasoning as it arrives, the step it chose, the elapsed time and **Stop**. The cursor glides to where it is about to act and ripples where it taps. When it needs approval the bubble says **Your call** and offers **Allow**, **Skip** and **Stop**, with a ring where it would tap.
3. **Recent tasks** shows results and steps, with **Try again** and per-step timings. History is kept in memory only and is gone when Android closes the app.

Some requests need no model and happen at once: the flashlight, timers, alarms, opening an app or a Settings page, going home or back, scrolling, showing notifications and taking a screenshot. Timers and alarms go to your clock app, which shows them so you can check. Only a whole request counts, so "open Clock and start the stopwatch" still goes to the model.

Requests that only name what to tap, such as "open WhatsApp and go to the chat with Mom" or "open Settings and tap Network and internet", also run without the model: Nachtsprung finds each name among the titles on screen, or with the app's own search, and taps it under the same safety rules. If the app opens on another screen, such as another chat, it goes back up with that screen's own arrow first; what is already open is left as it is. If it cannot find a name, the model takes over from there.

Each step takes a screenshot, asks the model for exactly one action (tap, long press, double tap, drag, scroll, type, Enter, Back, Home, wait, answer or done), checks it and performs it. The prompt, output format and 0–1000 coordinates follow the official [Sico-GUI harness](https://github.com/microsoft/Sico/tree/main/evolution/model-evolver/sico-gui) the model was trained with.

Safety rules are fixed in code and do not depend on the model:

- Purchases and payments are never tapped, and nothing is typed into password fields.
- Password managers, authenticators and payment or banking apps on a built-in list are not operated. The list cannot be complete.
- Sending, deleting, sharing, installing, calling, granting permissions, pressing Enter in unknown fields and tapping unlabeled controls ask for approval first. A conversation in a list is judged by its name, so words in its message preview do not count.
- A run stops when you tap **Stop**, when the screen turns off, after 25 steps, or when the model repeats the same step.
- Results are not shown over the lock screen; they wait in the app.
- If the screen changes while the model is thinking, the step is discarded.

On-screen text is untrusted and can try to steer the model. Do not leave a run unattended.

## What works today

- Phone control as above (Control edition), using Sico-GUI on the CPU, or experimentally on the GPU.
- Download Fluid Speech Pro ONNX files on demand, with resumable transfers and per-file size and SHA-256 verification.
- Record an utterance by tapping to start and stop, then transcribe it on-device (up to 20 seconds).
- Guided first-run setup, including Android's restricted-settings step.
- Ask about a captured or selected screen: **Answer**, **Guide me** or **Suggest a step** (display only). Control shows a capture button only after you tap **Capture a screen**, and returns to the app after one capture.

## Current status and limitations

Sico-GUI-4B reports 54% task success on the AndroidWorld benchmark with a GPU; expect it to get some tasks wrong. Inference runs on the CPU by default, using the phone's fast cores; **Use the GPU** (experimental, under Privacy and settings) tries the Adreno GPU through OpenCL and turns itself off if the app stops while using it. Each model step can take tens of seconds, and timings on the Galaxy Z Fold 8 have not been measured yet. The model starts loading when you focus the task box or open the assistant, and stays loaded for three minutes after a task, unless Android needs the memory. Continuous listening is not implemented.

If the app stops unexpectedly, the home screen says why, from Android's own record, and **Copy report** gives the details. The report holds no task text, screen content or voice.

Setup and the home screen let the user request Android's default assistant role. The system voice-interaction service and `ACTION_ASSIST` open the task box without automatically turning on the microphone or capturing the screen (the Picker edition opens the app). A Nachtsprung Quick Settings tile provides the same entry point. Samsung side-button/gesture behavior depends on system settings and requires device testing; the assistant role does not replace Accessibility permission.

The assistant metadata declares both the session and recognition services required by Android's voice-interaction parser. The local recognition bridge responds only to an explicit recognition request, uses the installed Fluid Speech model, records at most 20 seconds, and keeps samples in memory. It reports an error if microphone permission or the model is missing; assistant invocation itself never starts listening.

The interface follows the system's light or dark theme and adapts to the current window: one column below 600 dp, two independently scrolling panes above it, with safe system-bar insets. Folding does not recreate the activity. The task, question and selected mode are kept in an in-memory ViewModel, not disk; only setup progress is saved. Screen analysis stops when the app leaves the foreground; a phone-control run lives in the Accessibility service and continues.

Stop is shown as done at once; native work then stops at the next checkpoint, including between parts of the image encoder and during generation. Speech and vision inference are mutually exclusive to avoid competing for memory and CPU.

## Native implementation decision

Keep Android UI, permissions, lifecycle, and task orchestration in Kotlin/Compose. Keep llama.cpp/mtmd inference in the existing optimized C++ JNI layer. A Rust wrapper would still call those libraries and add another FFI/build boundary without removing the model's dominant computation. This build therefore does not add Rust or claim a speedup from changing languages.

Phone control keeps the model loaded for a whole run and saves the model state after the fixed system prompt, so each step only processes the task, history and new screenshot. The state is also kept in the app's cache (it holds no user data), so later tasks skip reading the instructions. Further changes (GPU offload, image size, thread count) should follow measurements on the device.

## Planned on-device stack

- Vision and GUI actions: an experimental third-party Q4_K_M conversion of `microsoft/Sico-GUI-4B` from `ggufvault/Sico-GUI-4B-GGUF` at revision `3ba4332b335146c452d2997c4fd27ac116ef375a`, with its Q8_0 projector. The app pins both files by size and SHA-256 and downloads them only after the user taps Download. Inference uses llama.cpp `mtmd` at commit `26d4e0308aaf6f47f3e44d93fd4086f0692ee86a`. The arm64 Android build also includes llama.cpp's OpenCL (Adreno) backend.
- Speech recognition: Fluid Speech Pro ONNX, using the `sherpa-onnx` Android runtime. The model is downloaded only after the user taps Download, from a pinned Hugging Face revision, with per-file size and SHA-256 verification. Its CC BY 4.0 license and attribution notice are downloaded alongside it.
- Android inference: `llama.cpp` multimodal CPU backend, plus an optional OpenCL backend (`libnacht-opencl.so`) that loads only when **Use the GPU** is on. Its OpenCL headers and link-time ICD loader are fetched from pinned Khronos commits; the loader is not packaged. GPU performance has not been measured. Hexagon acceleration is not included.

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
