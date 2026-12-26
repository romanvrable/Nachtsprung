# Nachtsprung

**An experimental, privacy-first Android assistant designed to run on-device.**

Nachtsprung is a prototype exploring local speech recognition and on-device screen understanding. Its goal is to keep perception and decision-making on the phone rather than relying on a cloud assistant.

> **Preview status:** Speech transcription and screen understanding are available. Automated actions are not implemented. This project is not ready for production use.

## Choose an Android preview

Download **one** signed ARM64 APK from [GitHub Releases](https://github.com/romanvrable/Nachtsprung/releases). Both editions use the same app ID and release signing key. They are alternatives, not two apps to install side by side.

| Edition | Screen input | Access |
| --- | --- | --- |
| **Picker** (recommended) | Take a screenshot, open Nachtsprung, then tap **Choose screenshot** under **Screen understanding**. | Only the selected image. No Accessibility service, floating button, UI labels, or broad photo/storage permission. |
| **Overlay** | Enable the optional Accessibility service, then tap the floating capture button on the target screen. | Can capture the screen and read visible UI labels. Does not request gesture injection. |

Both have the optional default-assistant role, Quick Settings tile, voice transcription and local Ask, Guide and Review modes. Opening the assistant does not start recording or read the current screen. The picker uses Android's system photo picker or document selector. Clearing the in-memory preview does not delete a screenshot from your gallery.

Google documents [install blocks for some internet downloads declaring Accessibility](https://developers.google.com/android/play-protect/warning-dev-guidance). Keep Play Protect enabled. Picker is a lower-permission alternative, not a guarantee that a device will approve installation. For GitHub updates with Obtainium, add `https://github.com/romanvrable/Nachtsprung`, enable **Include prereleases**, and select the same edition on each update (APK filter `-picker-arm64\.apk$` or `-overlay-arm64\.apk$`).

## What works today

- Download Fluid Speech Pro ONNX files on demand, with resumable transfers and per-file size and SHA-256 verification.
- Record an utterance by tapping to start and stop, then transcribe it on-device (up to 20 seconds).
- Complete a staged setup flow for privacy and permissions.
- Select a screenshot, or capture a screen on demand with the separate Overlay edition.
- Apply and unit-test an initial safety policy for payment-related actions.

## Current status and limitations

The app supports explicit, resumable downloads of Fluid Speech Pro ONNX and tap-to-record, on-device transcription (up to 20 seconds per utterance). Screenshots are scaled to at most 1280 pixels on the longest edge and kept in memory. Only the Overlay edition collects a bounded visible-label tree.

The app can run an explicitly requested Sico-GUI inference on a captured screen. Ask and Guide modes request an answer or manual instructions; Review requests one proposed action. All results are display-only: nothing is executed. Inference currently uses llama.cpp's CPU backend; Galaxy Z Fold 8 performance and compatibility have not yet been verified. Automated phone actions and continuous listening are not implemented.

The permissions card lets the user request Android's default assistant role. The system voice-interaction service and `ACTION_ASSIST` open the app without automatically turning on the microphone or capturing the screen. A Nachtsprung Quick Settings tile provides the same entry point. Samsung side-button/gesture behavior depends on system settings and requires device testing; the assistant role does not replace Accessibility permission.

The assistant metadata declares both the session and recognition services required by Android's voice-interaction parser. The local recognition bridge responds only to an explicit recognition request, uses the installed Fluid Speech model, records at most 20 seconds, and keeps samples in memory. It reports an error if microphone permission or the model is missing; assistant invocation itself never starts listening.

The interface adapts to the current window: one card column below 600 dp, two above it, with safe system-bar insets. The question and selected mode survive activity recreation in an in-memory ViewModel, not disk. Analysis stops when the app leaves the foreground, including during a Fold/display transition; capture again if the target window changes.

Stop analysis requests native cancellation during model/projector loading and at CPU evaluation/generation checkpoints. It is not a hard real-time interruption; an in-flight image operation can finish before the next checkpoint. The model is released before another analysis starts, and speech and vision inference are mutually exclusive to avoid competing for memory and CPU. Preparation, model load/wait, and inference/release durations are displayed after each successful analysis; they are local timings, not benchmark claims.

## Native implementation decision

Keep Android UI, permissions, lifecycle, and task orchestration in Kotlin/Compose. Keep llama.cpp/mtmd inference in the existing optimized C++ JNI layer. A Rust wrapper would still call those libraries and add another FFI/build boundary without removing the model's dominant computation. This build therefore does not add Rust or claim a speedup from changing languages.

The efficiency changes are bounded accessibility-tree traversal, hardware-bitmap cleanup, rejection of stale/overlapping captures, request-scoped native cancellation, serialized model lifetimes, and reuse of the generation token buffer. Model residency, GPU offload, batch size, and CPU thread-count changes should follow measured memory/thermal/latency results on the device. Rust remains an option for an independently measured shared processing bottleneck, not the UI or a rewrite of inference.

The payment-action policy is an initial safeguard, not an enabled payment feature.

## Planned on-device stack

- Vision and GUI action proposals: an experimental third-party Q4_K_M conversion of `microsoft/Sico-GUI-4B` from `ggufvault/Sico-GUI-4B-GGUF` at revision `3ba4332b335146c452d2997c4fd27ac116ef375a`, with its Q8_0 projector. The app pins both files by size and SHA-256 and downloads them only after the user taps Download. Inference uses llama.cpp `mtmd` at commit `26d4e0308aaf6f47f3e44d93fd4086f0692ee86a`; its response is displayed as a proposal and is not executed. The Android build currently targets CPU only.
- Speech recognition: Fluid Speech Pro ONNX, using the `sherpa-onnx` Android runtime. The model is downloaded only after the user taps Download, from a pinned Hugging Face revision, with per-file size and SHA-256 verification. Its CC BY 4.0 license and attribution notice are downloaded alongside it.
- Android inference: `llama.cpp` multimodal CPU backend. Hexagon and OpenCL acceleration are not included yet.

Model weights are not included in the repository or APK. The speech runtime AAR is fetched at build time from the pinned sherpa-onnx 2.0.4 GitHub release and checksum-verified. The llama.cpp source is fetched at build time from its pinned commit.

## Privacy and safety

- Audio capture is explicit and foreground-only: the user starts and stops each recording, with a 20-second limit. Audio remains in memory and is passed directly to the local recognizer; it is not saved or uploaded.
- Picker reads a single user-selected still image without persisting its URI. Overlay captures the screen and visible labels on request. Neither edition uploads images or saves a new copy.
- The app downloads pinned speech and vision model files only after the user requests it over HTTPS. Inference is offline.
- Screenshots, accessibility labels, tasks, and inference results stay in memory and are not uploaded or saved. The local inference runtime is loaded for one analysis and released afterward.
- Model-generated action proposals are displayed only; this preview contains no action executor.
- In Overlay, the floating button is hidden during capture. Captures are rejected if the foreground window/package/bounds change during capture. Clearing a capture invalidates callbacks still in flight.
- Accessibility is opt-in in Android settings for Overlay. The service implementation and declaration are not in the Picker APK.
- No payment, purchase, or money-transfer action should be automated. An action executor must fail closed when safety checks cannot determine the action target.
- External sends and posts should require an explicit cancellation window before submission.
- Cleartext HTTP is disabled. Model downloads accept only HTTPS redirects to Hugging Face domains and reject files that do not match the pinned size and SHA-256.

## Build and test

### Requirements

- JDK 17
- Android SDK Platform 36 and Build Tools 36.0.0
- NDK `29.0.13113456` and CMake `3.31.6`
- Android 12 (API 31) or later; the current build targets `arm64-v8a`

Test both editions and build a debug APK:

```sh
./gradlew testPickerDebugUnitTest testOverlayDebugUnitTest assemblePickerDebug
```

CI builds both debug APKs for development, checks their merged permissions and does not publish releases automatically. Debug-signed APKs are not a production update channel. Run `./gradlew lintPickerRelease lintOverlayRelease assemblePickerRelease assembleOverlayRelease` and sign the release APKs separately with a persistent, privately stored release key. Back up the signing key and its password securely: losing either prevents signing compatible updates. A release signed with a different key cannot update an existing installation without uninstalling it first. Do not enable the Accessibility service on a device with sensitive accounts until independently tested.

To exercise the real Sico template, projector and JNI bridge on Linux, put both pinned GGUF files in `SICO_MODEL_DIR` with their original filenames. The test asks about a synthetic image without accessibility labels. It skips when `SICO_MODEL_DIR` is unset and never downloads weights.

```sh
cmake -S app/src/main/cpp -B app/build/sico-host -DCMAKE_BUILD_TYPE=Release
cmake --build app/build/sico-host --target localskydive_inference -j 2
SICO_MODEL_DIR=/path/to/models ./gradlew testPickerDebugUnitTest --tests '*SicoVisionEngineTest' --rerun
```

The Android application ID remains `io.github.romanvrable.localskydive` for compatibility with existing installs and saved data despite the project rename.

## Licenses and third-party notices

The app source and llama.cpp are licensed under MIT (see `LICENSE` and `app/src/main/assets/third_party_licenses/llama.cpp.txt`). Bundled sherpa-onnx and ONNX Runtime license texts are in `app/src/main/assets/third_party_licenses/`. Third-party model weights are separate from these source licenses:

- The upstream Microsoft Sico-GUI-4B model is MIT-licensed and fine-tuned from Qwen3.5-4B (Apache 2.0). The selected GGUF is a third-party conversion; its provenance and license claims have not been independently verified, so review the upstream terms before redistribution.
- Fluid Speech Pro is CC BY 4.0 and requires attribution. Its model license and notice must accompany any distributed model files.

The application does not bundle third-party model weights.
