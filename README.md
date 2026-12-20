# LocalSkydive

An Android on-device voice and screen assistant prototype inspired by the shared demo. The goal is to keep screen understanding, speech recognition, and action selection on the phone.

## Current status

This repository currently contains the Android app shell, staged privacy/permission setup, an Accessibility status overlay, and an initial payment-action safety policy with unit tests. It does **not** yet include voice capture/transcription, model downloads, Sico-GUI inference, Android UI automation, or a compiled Hexagon/OpenCL runtime. The app deliberately does not claim that those features work yet.

## Planned local model stack

- Vision and GUI actions: `microsoft/Sico-GUI-4B`, with a compatible GGUF conversion and projector selected after validating the exact model/runtime pairing on the target device.
- Speech recognition: Fluid Speech Pro ONNX, using the `sherpa-onnx` Android runtime. The model is published under CC BY 4.0; downstream builds must retain its attribution and license notices.
- Android inference: `llama.cpp` multimodal support with Snapdragon Hexagon, Adreno OpenCL, and CPU fallback, gated on a successful Galaxy Z Fold 8 compatibility test.

Model files are not included in this repository or APK. Future downloads must be explicit, resumable, integrity-checked, and initiated by the user.

## Safety and privacy

- This preview does not continuously record audio or inspect screen content.
- Accessibility is opt-in in Android settings. Android displays the service and its capabilities before it is enabled.
- No payment, purchase, or money-transfer action should be automated. An action executor must fail closed when safety checks cannot determine the action target.
- External sends and posts should require an explicit cancellation window before submission.
- The `INTERNET` permission is not present in the preview. It will be added only with a model downloader restricted to documented model sources.

## Build

Use JDK 17 and Android SDK Platform 36:

```sh
./gradlew testDebugUnitTest assembleDebug
```

The public CI workflow builds a debug APK for development/testing. It is not a production update channel: the app has no release signing key configured, so generated APKs are not guaranteed to update one another. Do not install the Accessibility service on a device with sensitive accounts until the safety and action-execution paths have been independently tested.

## Model and upstream notices

The app source is licensed under MIT (see `LICENSE`). Third-party model weights are separate from this source license:

- Sico-GUI-4B is MIT-licensed and is fine-tuned from Qwen3.5-4B; check the base model's terms before redistribution.
- Fluid Speech Pro is CC BY 4.0 and requires attribution. Its model license and notice must accompany any distributed model files.

The app does not bundle these weights.
