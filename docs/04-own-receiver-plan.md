> **Superseded by `docs/05-on-device-virtualdevice.md`.** On-device testing showed the
> shell user has `CREATE_VIRTUAL_DEVICE`, so AppStream drives a real VirtualDevice instead
> of MediaProjection — the phone can be off and stays usable, which this plan couldn't do.
> Kept for the approach comparison and the MediaProjection fallback.

# Build our own — pure-app design & build plan

The clone is blocked at Google's device-trust layer (`docs/02`). This track sidesteps it
entirely: build our **own** app streaming, drop Google's trust model, and keep only the
open AOSP primitives. Target: **no root, no adb, a plain installed app** — plus the
browser-side server already built in [[vm-droid]].

## Intent & why

Stream a chosen app that's already on the phone to a **browser window** on any device,
controllable there, paired with **our own OTP** instead of CryptAuth/Cast certs. The hard,
polished half — HTTP server, OTP login, biometric gate, Wi-Fi/USB, encode→browser
transport — already exists in vm-droid. This plan adds only the two on-device pieces that
turn "a Linux VM's framebuffer" into "an installed Android app."

## Goals / non-goals / anti-goals

- **Goal:** pure installed app (sideload-OK), no root, no adb, no platform signature.
- **Goal:** single chosen app in the browser, controllable (touch, scroll, type, nav).
- **Goal:** reuse the vm-droid server (OTP, transport, biometric) unchanged where possible.
- **Non-goal (v1):** detached execution (phone free to use while you drive the app
  elsewhere). Not achievable without the privileged virtual-display path — see Tradeoffs.
- **Non-goal (v1):** multi-app simultaneously; audio; clipboard. Follow-ons.
- **Anti-goal:** anything that needs `CREATE_VIRTUAL_DEVICE`, `ADD_TRUSTED_DISPLAY`,
  `INJECT_EVENTS`, or the `COMPANION_DEVICE_APP_STREAMING` role. If a design step wants one
  of those, it's the wrong step.

## Approach chosen, and the alternatives

| Approach | Per-app video | Control other apps | Phone stays free | Setup | Verdict |
|----------|---------------|--------------------|------------------|-------|---------|
| **Pure app: MediaProjection + AccessibilityService** | yes (A14+ single-app) | yes (dispatchGesture) | **no** (mirror) | consent + a11y toggle | **chosen** |
| adb helper (scrcpy model) | yes | yes | yes | one-time wireless-debug pair | rejected: not "just an app" |
| root / VDM role | yes | yes | yes | root/privilege | rejected: no root |

Pure-app is the only one that meets "works as a plain app." Its cost is the detached-screen
property; everything else is achievable.

### Why the privileged path can't be unlocked by adb (checked)

Natural question: can `CREATE_VIRTUAL_DEVICE` be `adb pm grant`-ed, the way AVF's VM
permission can (as in vm-droid)? **No — and the reason is one protection-level flag:**

- vm-droid's `MANAGE_VIRTUAL_MACHINE` is `signature|privileged|**development**`. The
  `development` flag is exactly what lets `adb shell pm grant` give it to a normal app.
- `CREATE_VIRTUAL_DEVICE` is `**internal|role**` (AOSP `frameworks/base` manifest). No
  `development` flag, not a runtime permission → `pm grant` refuses it. It's granted only
  to the holder of the `COMPANION_DEVICE_APP_STREAMING` / `COMPANION_DEVICE_COMPUTER` role,
  or by internal platform logic.

So the only ways to hold it:
1. **Be the role holder** — but that role is OEM-allowlisted/certified (Google gatekeeps
   it; AOSP docs say "contact your Google point of contact"). A stock third-party app can't
   obtain it.
2. **Privileged system app** in `/system/priv-app` + a privapp-permissions allowlist XML —
   needs `adb root && remount` to write the system partition, i.e. a rooted / userdebug /
   custom-ROM device. The official VDM demo requires exactly this and lists "a rooted device
   running Android 14+" as a prerequisite.

One low-odds thing worth a single test, since adb is already set up:
`adb shell cmd role add-role-holder android.app.role.COMPANION_DEVICE_APP_STREAMING <pkg>`.
On a production/user build the role manager will almost certainly reject a non-qualifying
package (if shell-adding worked on stock, the demo wouldn't need /system/priv-app). Treat a
failure here as confirmation, not a bug. **Conclusion: on a stock, non-rooted phone,
MediaProjection is the ceiling — this plan's path.**

## Architecture

```
  PHONE (plain app, our own)                          ANY BROWSER
  ┌───────────────────────────────────────┐          ┌────────────────────┐
  │ Capture:  MediaProjection (single-app) │  video   │  <video> element   │
  │   → Surface → MediaCodec (H.265/H.264) ├─────────►│                    │
  │                                        │          │  pointer/key events│
  │ Control:  AccessibilityService         │◄─────────┤  (data channel/WS) │
  │   dispatchGesture / globalAction / IME │  input   │                    │
  │                                        │          │  OTP login page    │
  │ Server:   vm-droid (HTTP+OTP+transport)│◄════════►│                    │
  └───────────────────────────────────────┘  signaling└────────────────────┘
```

Two new components feed the **existing** vm-droid server: capture replaces the VM
framebuffer as the video source; the a11y service replaces the VM's input sink.

## Components

### 1. Capture — MediaProjection (single-app on Android 14+)

- Foreground service with `foregroundServiceType="mediaProjection"` (required when
  targeting Android 14+); request consent via `createScreenCaptureIntent()`.
- On Android 14+ the system consent dialog offers **"share one app"** — user picks the
  target app; capture then contains only that app's window (no status/nav bar, no
  notifications). On older Android it's whole-screen; keep both paths.
- `MediaProjection.createVirtualDisplay(...)` with an output `Surface` that is the
  **input Surface of a `MediaCodec` encoder** (H.265 preferred for quality/bitrate, H.264
  fallback). This is the same encoder stage vm-droid already drives from the VM — reuse it.
- Handle `MediaProjection.Callback.onCapturedContentResize/VisibilityChanged` (A14+) to
  track the app's size and whether it's covered.

### 2. Control — AccessibilityService

- Manifest: `BIND_ACCESSIBILITY_SERVICE`, config `canPerformGestures="true"`,
  `canRetrieveWindowContent="true"`. One-time enable in Settings → Accessibility.
- Map browser input → device input:
  - pointer/touch → `dispatchGesture()` (tap, long-press, swipe, multi-touch, drag; build
    `GestureDescription` from streamed coordinates, scaled from the captured surface size).
  - back / home / recents → `performGlobalAction()`.
  - typing → focus the field, `ACTION_SET_TEXT` / `SoftKeyboardController`, or ship a tiny
    IME for raw key events.
- Coordinates are in the captured app's space; keep a transform between browser pixels and
  device pixels (and DPI) in one place.

### 3. Server — reuse vm-droid

- Reused unchanged: OTP generation + browser login, biometric-to-start, HTTP server,
  Wi-Fi + USB, the signaling/transport layer, the browser client shell.
- Two integration points to generalize in the vm-droid codebase:
  - **video source**: an interface the VM framebuffer implements today; add a
    `MediaProjectionSource`.
  - **input sink**: an interface the VM input implements today; add an
    `AccessibilityInputSink`.
- Transport: reuse whatever vm-droid uses for the VM (WebRTC is the right fit for the
  Boosteroid-grade latency target; input rides a data channel / WS alongside).

## Permission & consent flow

First run: (1) biometric unlock → (2) enable the Accessibility service once in Settings
(explain why first) → (3) tap start → MediaProjection consent + pick the app → (4) open the
browser URL, enter the OTP. Subsequent runs: biometric → start → (MediaProjection consent
is required each session by the OS) → OTP. A persistent cast indicator is shown by the OS
and cannot be hidden (privacy by design).

## Build plan (each phase is go/no-go)

- **Phase 0 — spike (half a day):** whole-screen MediaProjection → MediaCodec → dump to a
  local file or a bare WebSocket → `<video>` in a browser on the LAN. No vm-droid, no a11y.
  Proves the capture→encode→browser path end to end. **Go/no-go on latency & quality.**
- **Phase 1 — control:** add the AccessibilityService; wire browser clicks → dispatchGesture.
  Success = tap/scroll/type a visible app from the browser.
- **Phase 2 — single-app + OTP:** switch to A14+ single-app capture; fold capture + input
  into the vm-droid server behind its source/sink interfaces; OTP login. Success = pick an
  app, drive it over the vm-droid stack.
- **Phase 3 — polish:** H.265 + bitrate/latency tuning (Boosteroid benchmark), coordinate/
  DPI correctness, reconnect, rotation, soft-keyboard typing.
- **Phase 4 — follow-ons:** audio (needs its own MediaProjection audio capture), clipboard,
  the "phone stays free" question (revisit only if an adb-assisted mode is ever acceptable).

## Risks & honest tradeoffs

- **Mirror, not detached.** The app runs on the phone's real display; you can't use the
  phone for something else while driving it in the browser. This is the price of staying a
  plain app; it's the one capability the privileged virtual-display path buys.
- **FLAG_SECURE apps render black** under MediaProjection (banking, Netflix, many DRM
  apps). Unavoidable for any non-privileged capture. Expect some apps to be unstreamable.
- **Accessibility scrutiny.** Play Store restricts a11y-gated apps; fine for personal /
  sideloaded use, a problem only if you'd ever publish.
- **Input is gesture-level** (coordinates), not raw events — great for app control, coarse
  for twitch gaming.
- **Per-session consent + cast indicator** are mandatory OS UX; can't be suppressed.

## Open references

- **Headwind Remote** (`github.com/lt3stus3el/remote-control-android`) — open-source, no
  root: screen share + replay of remote gestures. Closest existing proof + code to crib for
  both components.
- **scrcpy** — not used here (it's the adb path), but its MediaCodec/encoder handling and
  input mapping are worth reading.

## Relationship to the rest of this repo

`docs/01–03` document Google's protocol and why a faithful clone is blocked. **This doc is
the divergent track:** not Google's protocol, but the same user-facing outcome, buildable
as a plain app on top of vm-droid. The two tracks share nothing at the wire level — that's
deliberate; dropping Google's trust model is what makes this one shippable.
