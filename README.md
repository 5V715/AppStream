# AppStream

Reverse-engineering Google's phone→Chromebook/Googlebook **app streaming** to build
an open **Linux receiver**. Interoperability research — EU Software Directive Art. 6.

## What this is

Google lets an Android phone stream individual apps to a ChromeOS/Googlebook screen
(Phone Hub "app streaming" / Googlebook "Cast My Apps"). The receiver is closed and
ships only on Google's own OSes. This repo documents the protocol, reconstructed from
the two apps that implement the phone side, and plans a Linux receiver.

Reconstructed from:

- `com.google.ambient.streaming` v1.0.1393 — the app-streaming component (the sender).
- `com.google.android.gms` — owns pairing, the secure channel, and Nearby transport.
- Chromium source (`refs/`) — the **open** ChromeOS receiver half (Eche / secure_channel).

> The APKs themselves are **not** committed (`.gitignore`) — they're Google's
> proprietary binaries and not redistributable. Pull them yourself with `tools/teardown.sh`;
> the derived analysis here is interop work product.

## The one-paragraph answer

There are **two stacks in one app**. The **Exo path** (classic Chromebook) negotiates a
**WebRTC** session: signalling is `ExoMessage` protobuf (`protocol/exo_messages.proto`)
tunnelled by **GMS over Nearby Connections**; media is plain WebRTC (`libjingle`). The
**AppCast path** (newer Googlebook) uses **Open Screen** Cast streaming instead. Both
pair via Android's **CompanionDeviceManager** self-managed association
(`android.app.role.COMPANION_DEVICE_APP_STREAMING`) and host the app on a
**VirtualDisplay**. Every receiver layer has an open reference — so the media and
signalling are tractable. **The gate is GMS device trust**, and the GMS teardown resolved
it: both paths require a Google-issued device credential — Exo/WebRTC a CryptAuth
associated-device enrolment, Cast mirroring a Cast device certificate chain. A clean-room
Linux box can speak every layer except that handshake identity, which it can't mint. See
`docs/02-pairing-and-auth.md` for the verdict and the routes that remain.

## Layout

| Path | What |
|------|------|
| `docs/01-architecture.md` | Full reconstructed architecture, both paths, with evidence |
| `docs/02-pairing-and-auth.md` | CDM association + Nearby/UKEY2 + the GMS-trust unknown |
| `docs/03-linux-client-plan.md` | Clone-track receiver notes (blocked at pairing) |
| `docs/04-own-receiver-plan.md` | Pure-app MediaProjection plan (superseded; kept as fallback) |
| `docs/05-on-device-virtualdevice.md` | **Current plan** — shell-driven VirtualDevice, no root/Shizuku/PC |
| `protocol/exo_messages.proto` | The Exo signalling wire format (from Chromium) |
| `protocol/services.md` | Manifest inventory: services, permissions, native libs |
| `refs/` | Chromium Eche / secure_channel source (the open receiver half) |
| `tools/teardown.sh` | jadx + ripgrep teardown you run against the APKs locally |

## Status

Static teardown done; architecture mapped; **GMS trust question resolved**. Both pairing
paths are gated by Google-issued device credentials — Exo/WebRTC needs CryptAuth
associated-device enrolment, Cast mirroring needs a Cast device certificate chain
(`docs/02-pairing-and-auth.md`). A clean-room Linux receiver can reimplement the media and
signalling but **cannot mint either credential**. Viable routes left: (1) terminate the
real handshake inside GMS-in-Waydroid and bridge the stream out; (2) `scrcpy --new-display`
for the same outcome via a different mechanism. Runtime confirmation pending an
older/rootable device.

**Chosen direction — on-device VirtualDevice (`docs/05`).** On-device testing showed the
shell user (uid 2000) holds `CREATE_VIRTUAL_DEVICE` + `ADD_TRUSTED_DISPLAY` +
`ADD_ALWAYS_UNLOCKED_DISPLAY`, can host a real app on a separate display with the panel off
(Duolingo confirmed), and can self-associate for the app-streaming role. So AppStream
bundles a shell helper (started via the phone's own adbd over loopback, after a one-time
Wireless-debugging pairing — no root, no Shizuku, no second app, no PC in normal use) that
drives a VirtualDevice the way Google's app does, and streams it to the browser via the
vm-droid server + OTP. `FLAG_SECURE` apps (Signal with Screen security, banking, DRM) stay
black — not fixable at this privilege level. Building the helper now (`helper/`).
