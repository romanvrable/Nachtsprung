# LocalSkydive

An Android on-device voice and screen assistant prototype inspired by the shared demo. The goal is to keep screen understanding, speech recognition, and action selection on the phone.

## Current status

The app now supports explicit, resumable downloads of Fluid Speech Pro ONNX and tap-to-record, on-device transcription (up to 20 seconds per utterance). It also includes the staged privacy/permission setup, an Accessibility status overlay, and an initial payment-action safety policy with unit tests.

The app still does **not** include Sico-GUI inference, screen understanding, automated phone actions, continuous listening, or a compiled Hexagon/OpenCL runtime. The Accessibility overlay is only a readiness indicator; it does not inspect or control other apps.

## Planned local model stack

- Vision and GUI actions: `microsoft/Sico-GUI-4B`, with a compatible GGUF conversion and projector selected after validating the exact model/runtime pairing on the target device.
- Speech recognition: Fluid Speech Pro ONNX, using the `sherpa-onnx` Android runtime. The model is downloaded only after the user taps Download, from a pinned Hugging Face revision, with per-file size and SHA-256 verification. Its CC BY 4.0 license and attribution notice are downloaded alongside it.
- Android inference: `llama.cpp` multimodal support with Snapdragon Hexagon, Adreno OpenCL, and CPU fallback, gated on a successful Galaxy Z Fold 8 compatibility test.

Model weights are not included in the repository or APK. The speech runtime AAR is fetched at build time from the pinned sherpa-onnx 2.0.4 GitHub release and checksum-verified.

## Safety and privacy

- Audio capture is explicit and foreground-only: the user starts and stops each recording, with a 20-second limit. Audio remains in memory and is passed directly to the local recognizer; it is not saved or uploaded.
- The only app network operation is the user-triggered download of pinned speech-model files over HTTPS. Inference is offline.
- Accessibility is opt-in in Android settings. Android displays the service and its capabilities before it is enabled.
- No payment, purchase, or money-transfer action should be automated. An action executor must fail closed when safety checks cannot determine the action target.
- External sends and posts should require an explicit cancellation window before submission.
- Cleartext HTTP is disabled. The model downloader accepts only HTTPS redirects to Hugging Face domains and rejects files that do not match the pinned size and SHA-256.

## Build

Use JDK 17 and Android SDK Platform 36:

```sh
./gradlew testDebugUnitTest assembleDebug
```

The public CI workflow builds a debug APK for development/testing. It is not a production update channel: the app has no release signing key configured, so generated APKs are not guaranteed to update one another. Do not install the Accessibility service on a device with sensitive accounts until the safety and action-execution paths have been independently tested.

## Model and upstream notices

The app source is licensed under MIT (see `LICENSE`). The sherpa-onnx runtime is distributed under its upstream license. Third-party model weights are separate from these source licenses:

- Sico-GUI-4B is MIT-licensed and is fine-tuned from Qwen3.5-4B; check the base model's terms before redistribution.
- Fluid Speech Pro is CC BY 4.0 and requires attribution. Its model license and notice must accompany any distributed model files.

The app does not bundle these weights.
