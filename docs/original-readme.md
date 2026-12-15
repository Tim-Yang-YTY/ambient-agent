# Trail Ball (`ball-tracker`)

Minimal Android prototype that takes **only the floating ball** from [Andee](https://github.com/kuafuai/andee) (no chat panel, no cards, no agent UI) and pairs it with a read-only `AccessibilityService` to track what the user does on the phone home screen and across app switches in real time.

It is **observation-only by construction**: `accessibility_service_config.xml` omits `canPerformGestures`, so the service cannot inject taps, swipes, or keys.

## Gestures on the ball

- **Drag**: move anywhere; snaps to the nearer left/right edge on release.
- **Single tap**: ball nods and emits `ball.tap`.
- **Double tap**: pause / resume tracking (dimmed to 45% opacity while paused).
- **Long press**: open the single status screen (`MainActivity`) to grant permissions, pause/resume, or inspect recent events.

## Build & install

Requires JDK 17 and Android SDK (compileSdk 34, minSdk 30).

```bash
export JAVA_HOME="C:/Users/<you>/.jdks/jdk-17.0.21.1+2"
./gradlew assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

APK output: `app/build/outputs/apk/debug/app-debug.apk`.

### Quick enable via adb (dev / emulator)

```bash
adb shell appops set app.balltracker SYSTEM_ALERT_WINDOW allow
adb shell settings put secure enabled_accessibility_services app.balltracker/app.balltracker.TrackerService
adb shell settings put secure accessibility_enabled 1
```

On a real phone without adb, open **Trail Ball** and tap the two buttons to enable Accessibility and Draw over other apps.

## Event stream

Every event is one JSON object per line (JSONL) with monotonic `seq`, epoch ms `t`, and `kind`:

| `kind` | When |
|---|---|
| `session.start` | Service connected (reports `sdk`, `device`, `paused`, `ball`) |
| `screen` | Foreground app / Activity settled (`pkg`, `app`, `home`, `cls`) |
| `home` | Returned to the launcher (`from`) |
| `app_open` | Opened an app from home or another app (`pkg`, `app`, `from`) |
| `home_items` | Icons / widgets visible on the settled home screen (`label`, `bounds`, `clickable`) |
| `tap` / `long_tap` | Click / long-click (`pkg`, `app`, `home`, `view`, `bounds`, `text`, `desc`) |
| `scroll` | Scroll / page turn (`pkg`, `app`, `home`, `dx`, `dy`, `items`) |
| `wander` | ≥ 5 home/drawer scrolls within 20 s without opening an app (ball shows `CONCERNED` mood) |
| `idle` / `idle_long` | No user event for 8 s / 30 s |
| `ball.tap` | User tapped the ball |
| `tracking.paused` / `tracking.resumed` | Tracking paused or resumed |

**Privacy boundary**: labels on the home screen are recorded in plain text; text/descriptions tapped inside other apps are replaced with `[N chars]`.

### Three outputs

1. **Logcat**: `adb logcat -s BallTracker`
2. **File**: `/sdcard/Android/data/app.balltracker/files/tracker/events-<timestamp>-<n>.jsonl` (rotates at 4 MB)
3. **Live loopback TCP (`127.0.0.1:9300`)**:
   ```bash
   adb forward tcp:9300 tcp:9300
   nc 127.0.0.1 9300
   ```

## Licence & provenance

See [NOTICE.md](NOTICE.md) and [LICENSE-ANDEE](LICENSE-ANDEE). The OpenGL ball renderer under `app/src/main/java/net/kuafuai/andee/ui/ball/` is vendored unmodified from `kuafuai/andee` (v0.17.0). Internal / personal device use is permitted; shipping as part of a product distributed to others requires KUAFUAI's prior written authorisation (LICENSE-ANDEE A.1(d)).
