# On-device VirtualDevice path (current plan)

This supersedes the MediaProjection plan in `docs/04`. On Silas's Android 17 phone we
verified the shell user can do what Google's app streaming does, so AppStream drives a
**VirtualDevice** from a bundled shell helper — no root, no Shizuku, no second app, no PC
in normal use. Phone screen can be off; the phone stays usable.

## What was verified on the phone (2026-12-26)

- **Shell holds the permissions**, all `granted=true`:
  `CREATE_VIRTUAL_DEVICE` (flags `GRANTED_BY_ROLE`), `ADD_TRUSTED_DISPLAY`,
  `ADD_ALWAYS_UNLOCKED_DISPLAY`. So `docs/02`'s "internal|role, out of reach" conclusion is
  wrong **for the shell user** — it's reachable without root.
- **Virtual display hosts a real app**: `scrcpy --new-display --start-app=com.duolingo
  --turn-screen-off --keep-active` ran Duolingo on a separate display with the panel off.
- **Shell can self-associate**: `cmd companiondevice associate 0 com.android.shell <mac>
  android.app.role.COMPANION_DEVICE_APP_STREAMING` created association #27 (the same
  profile Google's `com.google.ambient.streaming` uses).

Still unverified (the helper and the Termux self-connect test settle these):
1. The full `VirtualDeviceManager` chain (device → display → touchscreen → launch) run as
   the shell user from `app_process`.
2. The app connecting to the phone's **own** adbd over `127.0.0.1` (libadb-android), so no
   PC is needed. This is also the path Google has discussed restricting.

## Blueprint taken from `com.google.ambient.streaming` (decompiled)

We reuse Google's *recipe*, not its code or its transport:

- `VirtualDeviceParams.Builder().setLockState(LOCK_STATE_ALWAYS_UNLOCKED)
  .setDevicePolicy(POLICY_TYPE_*, DEVICE_POLICY_CUSTOM)…` — keeps apps alive while locked;
  custom policies route audio to us and keep streamed apps out of the phone's recents.
- `VirtualDisplayConfig` with the device's trusted/own-group display; backed by a
  `MediaCodec` input `Surface`.
- `createVirtualTouchscreen` / `createVirtualKeyboard` / `createVirtualMouse` bound to that
  display — real input, better than `adb input`.
- Activity listeners: `onTopActivityChanged`, `onDisplayEmpty`, and `onSecureWindowShown`
  (so we show "this app blocks capture" instead of a black frame).

Dropped entirely: Google's CryptAuth/Nearby/Cast pairing and transport. Our OTP + the
vm-droid server replace them.

## Secure windows (the Signal black-screen finding)

Google's display flags do **not** include `SECURE`, and shell lacks
`CAPTURE_SECURE_VIDEO_OUTPUT`. So apps that set `FLAG_SECURE` (Signal with Screen security
on, banking, DRM video) render black for us — and almost certainly for Google's own
streaming too. The helper detects this via `onSecureWindowShown` and surfaces a message
rather than a blank screen. Not fixable without a privilege shell doesn't have.

## Architecture

```
  PHONE (one app: AppStream)                         BROWSER (big screen)
  ┌──────────────────────────────────────────┐      ┌────────────────────┐
  │ AppStream app (normal uid)                │      │  <video> + input   │
  │  • one-time Wireless-debugging pairing     │      │  over WebSocket    │
  │  • libadb-android → 127.0.0.1 adbd         │      └─────────┬──────────┘
  │  • starts helper as shell (app_process)    │                │
  │  • OTP + serves browser page               │◄═══════════════�┘
  └───────────────┬────────────────────────────┘      (LAN / vm-droid server)
                  │ runs as shell (uid 2000)
  ┌───────────────┴────────────────────────────┐
  │ helper (bundled, app_process)               │
  │  VirtualDevice → display(Surface=MediaCodec) │
  │  → VirtualTouchscreen/Keyboard → launch app  │
  └──────────────────────────────────────────────┘
```

## Build order

1. **Helper** (`helper/`) — the whole phone-side chain, runnable via `app_process` over adb,
   logging pass/fail per step. Running it on-device is the probe. *(building now)*
2. **Built-in pairing** — libadb-android self-pairing so the app starts the helper with no
   PC.
3. **AppStream app + server** — pairing UI, OTP, the vm-droid-derived browser server, and
   the capture/input wired to the helper.

If step 1's chain fails, fall back to the plain trusted virtual display (already shown
working with Duolingo). If the loopback self-connect in step 2 is ever blocked, fall back
to starting the helper from a PC once per boot.
