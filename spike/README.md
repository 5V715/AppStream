# Phase 0 spike — capture → encode → browser

Goal: measure **latency and quality** of the pure-app path end to end before building
anything real. Whole-screen MediaProjection → MediaCodec (H.264) → WebSocket → WebCodecs
decode in a browser. No OTP, no AccessibilityService, no vm-droid, no single-app capture
yet — deliberately minimal.

> ⚠️ Not built/verified in CI — there's no Android toolchain where this was written. Treat
> it as a scaffold: open in Android Studio, let it sync/bump AGP if prompted, build, run.
> The on-device run **is** the Phase 0 verification.

## Build & run

1. Open `spike/android/` in Android Studio (or `gradle wrapper && ./gradlew installDebug`).
   The wrapper jar isn't committed; Android Studio regenerates it, or run `gradle wrapper`.
2. Install on the phone, launch **AppStream Spike**, tap **Start streaming**, accept the
   screen-capture consent (on Android 14+ you can pick a single app here).
3. On a computer/phone on the **same Wi-Fi**, open `http://<phone-ip>:8080/` (the app shows
   the IP). Chrome/Edge recommended (WebCodecs).

The page shows decode+render latency and fps. Move something on the phone; watch the lag.

## Measuring latency honestly

- The `latency` number on the page is **decode+render only** (WS-receive → canvas-draw). It's
  good for comparing tuning changes, not an absolute figure.
- **Glass-to-glass** (the real number): show a running millisecond timer on the phone,
  point the phone camera... no — simplest: display the same stopwatch app, put phone and
  browser side by side, photograph both, subtract. Repeat a few times.

## What to tune if latency is bad (edit `CaptureService.kt`)

- `KEY_I_FRAME_INTERVAL` already 1s; drop GOP or request sync frames on demand.
- Lower resolution (`W`/`H`) and/or `BITRATE`.
- Try `KEY_LATENCY` / `KEY_PRIORITY=0` (realtime) on the encoder format.
- Switch codec to HEVC (`video/hevc`) if the device + browser support it; update the
  browser codec string accordingly.
- Reduce per-frame overhead: the WS framing is one message per access unit already.

## Known limits (by design, for a pure app)

- **Screen must stay on.** MediaProjection mirrors the main display; screen off → black.
  The app holds the display implicitly while capturing; true screen-off needs an
  independent virtual display (privileged / adb path), same wall as "phone stays free".
- **FLAG_SECURE apps capture black** (banking, DRM video).
- **WebCodecs required** in the browser (Chrome/Edge; recent Safari). No MSE fallback here.
- Fixed 1280×720@30; no rotation handling. Spike, not product.

## Next (Phase 1+, see ../docs/04-own-receiver-plan.md)

Add the AccessibilityService for input, then fold capture+input behind the vm-droid
server's video-source / input-sink interfaces with OTP.
