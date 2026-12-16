# Ambient Agent mobile integration

The Android application owns Andee UI, accessibility, screenshots, microphone,
PCM playback and local action execution. The TypeScript daemon owns Qwen model
connections, session state, action tickets, interruption and result verification.

## Source layout

- `app/`: native Android host, including `HarnessSession`, `HarnessConnection`,
  `HarnessActions` and the existing Andee overlay.
- `harness/qwen-live-harness/`: full Apache-2.0 upstream snapshot at
  `b2d17b8706b226ff7792683ecd8f050f18f9752e`, with mobile integration under
  `packages/qwen-live-harness/src/android/`.
- `third_party/phonego/`: upstream map data and provenance. These maps are not
  evidence of exploration on a particular HONOR device.

## Development

In `harness/qwen-live-harness`, run `npm ci`, then `npm run build:ts --workspace
qwen-live-harness`. Configure `DASHSCOPE_API_KEY`, `QWEN_REALTIME_ENDPOINT` (a WSS
endpoint for your workspace) and a random `ANDROID_HOST_TOKEN` of at least 32
characters in the daemon environment. Do not put real credentials in source.
Start `node packages/qwen-live-harness/dist/android/main.js`.

Connect the Android host with `adb reverse tcp:19301 tcp:19301`, enter the same
Host token in the app, and explicitly select the realtime screen mode. The
daemon listens only on loopback. The phone requires Android 14 for scoped
window capture, microphone permission and the accessibility service.

## Verification and remaining work

Mobile TypeScript tests, typechecking and native Kotlin compilation have been
run during development. They do not prove device permissions, audio quality,
live Qwen compatibility or latency. No end-to-end demonstration is claimed.

Automatic actions are grounded in exact native control labels and fresh bounds.
Dispatched does not mean verified. Current automatic postcondition verification
only recognizes a newly visible expected label. Sensitive actions currently
require manual user operation rather than a complete approval workflow.

Remaining: robust manual takeover/resume, one-time action-bound confirmations,
cross-application session continuity, input/toggle/scroll postconditions,
PhoneGo exploration-core port and integration, and real device validation.
This is an integration prototype, not a completed Skydive replica.
