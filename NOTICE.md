# Notice

## What this is

A small Android prototype built around the floating ball from
[Andee](https://github.com/kuafuai/andee). It follows what the person does on the phone,
and in the current version it points at the next control with a pointer and short cards.
It is **guidance only**: the accessibility service has no gesture capability and never
taps or types for the person. See `README.md` and `HANDOFF.md`.

This project is **not** an official Andee release and is not presented as one.

## What came from Andee, unchanged

Under `app/src/main/java/net/kuafuai/andee/ui/ball/`, copied verbatim (original packages
kept) from `kuafuai/andee` at commit `0b90567043ad833f3c9d7d16da0bf836e1bd0753` (v0.17.0):

- `core/src/main/kotlin/net/kuafuai/andee/ui/ball/` → `BallLook.kt`, `EmotionBallRenderer.kt`,
  `EmotionState.kt`, `Mood.kt`, `Pose.kt`, and `gl/*.kt`
- `app/src/main/java/net/kuafuai/andee/ui/ball/` → `EmotionBallTextureView.kt`, `AndroidGl.kt`

The Gradle wrapper, the version numbers and the Aliyun-first repository order were taken
from the same checkout so both projects share one Gradle cache.

Written for this project, in `app/src/main/java/app/balltracker/`: `TrackerService.kt`,
`BallOverlay.kt`, `Apps.kt`, `EventSink.kt`, `Events.kt`, `MainActivity.kt`. Two ideas in
them are Andee's, re-implemented in new code rather than copied: hiding the overlay from the
accessibility tree (`hideFromAccessibility` in `BallOverlay.kt`), and asking the overlay
grant through `Settings.canDrawOverlays` instead of inferring it from a view.

The launcher icon uses Andee's mipmap assets, copied from the same checkout
(`res/mipmap-anydpi/ic_launcher*.xml` and `res/mipmap-*dpi/ic_launcher*.webp`). The
adaptive icon's background, foreground and monochrome layers are those webp files.

## Licence

Andee is under the Apache License 2.0 with additional conditions; the full text is in
[LICENSE-ANDEE](LICENSE-ANDEE). The conditions that matter here:

- **Running it yourself, or inside your own organisation, on devices you are responsible
  for, is permitted** (A.1(b), A.1(d)).
- **Shipping it, or a derivative, as part of a product offered to others needs KUAFUAI's
  prior written authorisation** (A.1(d)). This prototype is not that.
- **Distributing to end users may not remove or replace the product name, icon or notices
  the software shows** (A.1(a)), and modified files must say that they were modified
  (A.1(c)). Nothing in `net/kuafuai/andee/ui/ball/` has been modified.

## PhoneGo maps

`third_party/phonego/` contains execution-map YAML data from
[HKUDS/PhoneGo](https://github.com/HKUDS/PhoneGo) at commit
`613019fc479503365159bd98992ef32ee32eae57`, under the **MIT License** (see
`third_party/phonego/LICENSE`). Only map data and the upstream readme are included; no
PhoneGo agent, CLI or Android-app code is vendored. `third_party/phonego/UPSTREAM.md`
records exactly what is used and how it is converted.

## Project licence

No project-wide licence file existed in the original `ball-tracker` workspace. Add one
before publishing this repository; the third-party licences above remain in force.


## Live guidance 0.3

The Android client uses OkHttp 4.12.0 and Okio 3.6.0 by Square, distributed under the Apache License 2.0. See LICENSE-APACHE-2.0 and https://square.github.io/okhttp/ and https://square.github.io/okio/.
The Realtime message sequence was informed by QwenLM/Qwen-Live-Harness (Apache License 2.0), revision b2d17b8706b226ff7792683ecd8f050f18f9752e. The mobile implementation is Kotlin and does not bundle the desktop harness.
