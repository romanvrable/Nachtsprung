# LocalSkydive

**An experimental, privacy-first Android assistant designed to run on-device.**

LocalSkydive is a prototype exploring local speech recognition and, in a future release, on-device screen understanding. Its goal is to keep perception and decision-making on the phone rather than relying on a cloud assistant.

> **Preview status:** Speech recording and transcription are available. Screen understanding and automated actions are not implemented. This project is not ready for production use.

## What works today

- Download Fluid Speech Pro ONNX files on demand, with resumable transfers and per-file size and SHA-256 verification.
- Record an utterance by tapping to start and stop, then transcribe it on-device (up to 20 seconds).
- Complete a staged setup flow for privacy and permissions.
- Show an Accessibility status overlay. The service is opt-in and does not inspect or control other apps.
- Apply and unit-test an initial safety policy for payment-related actions.

## Current limitations

The preview does not include Sico-GUI inference, screen understanding, automated phone actions, continuous listening, or a compiled Hexagon/OpenCL runtime. The payment-action policy is an initial safeguard, not an enabled payment feature. The Accessibility overlay is only a readiness indicator.

## Planned on-device stack

- **Speech recognition:** Fluid Speech Pro ONNX, using the `sherpa-onnx` Android runtime. The user explicitly starts the model download; files are fetched from a pinned Hugging Face revision. The model's CC BY 4.0 license and attribution notice are downloaded with it.
- **Vision and GUI actions:** `microsoft/Sico-GUI-4B`, with a compatible GGUF conversion and projector to be selected after validating the exact model/runtime pairing on the target device.
- **Android inference:** `llama.cpp` multimodal support with Snapdragon Hexagon, Adreno OpenCL, and CPU fallback, pending a successful compatibility test on a Galaxy Z Fold 8.

Model weights are not included in the repository or APK. The `sherpa-onnx` 2.0.4 runtime AAR is fetched from its pinned GitHub release and checksum-verified during the build.

## Privacy and safety

- Microphone use is explicit and foreground-only. The user controls each recording, which is limited to 20 seconds. Audio stays in memory and is passed directly to the local recognizer; it is not saved or uploaded.
- The only runtime network operation is the user-triggered download of pinned speech-model files over HTTPS. Inference is offline.
- Accessibility access is optional and must be enabled in Android settings, where Android displays the service and its capabilities.
- Payment, purchase, and money-transfer actions must never be automated. An action executor must fail closed if it cannot determine the target safely.
- External sends and posts should include an explicit cancellation window before submission.
- Cleartext HTTP is disabled. The model downloader restricts HTTPS redirects to Hugging Face domains and verifies downloaded files against pinned sizes and SHA-256 hashes.

## Build and test

### Requirements

- JDK 17
- Android SDK Platform 36 and Build Tools 36.0.0
- Android 12 (API 31) or later; the current build targets `arm64-v8a`

Run the unit tests and assemble a debug APK:

```sh
./gradlew testDebugUnitTest assembleDebug
```

GitHub Actions runs the unit tests and builds a debug APK for development and testing. Tagged `v*` builds may publish a preview release. These APKs use Android's debug signing key and are not a production update channel; they are not guaranteed to update one another. Do not enable the Accessibility service on a device with sensitive accounts until the safety and action-execution paths have been independently tested.

## Licenses and third-party notices

The application source is licensed under the MIT License (see [`LICENSE`](LICENSE)). Third-party runtimes and model weights have separate terms:

- The `sherpa-onnx` runtime is distributed under its upstream license.
- Sico-GUI-4B is MIT-licensed and fine-tuned from Qwen3.5-4B; review the base model's terms before redistribution.
- Fluid Speech Pro is licensed under CC BY 4.0 and requires attribution. Its license and attribution notice must accompany any distributed model files.

The application does not bundle third-party model weights.
