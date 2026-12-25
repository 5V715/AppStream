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
signalling are tractable. **The gate is GMS device trust**: whether the phone's GMS will
open a Nearby secure channel to a box that isn't an account-enrolled Google device. That
single question, answered in `com.google.android.gms` (not in this app), decides whether
the project is a weekend or a wall.

## Layout

| Path | What |
|------|------|
| `docs/01-architecture.md` | Full reconstructed architecture, both paths, with evidence |
| `docs/02-pairing-and-auth.md` | CDM association + Nearby/UKEY2 + the GMS-trust unknown |
| `docs/03-linux-client-plan.md` | The receiver build plan and open building blocks |
| `protocol/exo_messages.proto` | The Exo signalling wire format (from Chromium) |
| `protocol/services.md` | Manifest inventory: services, permissions, native libs |
| `refs/` | Chromium Eche / secure_channel source (the open receiver half) |
| `tools/teardown.sh` | jadx + ripgrep teardown you run against the APKs locally |

## Status

Static teardown done; architecture mapped. **Next:** resolve the GMS-trust question
(targeted `com.google.android.gms` teardown + a runtime Nearby/UKEY2 capture from a
rooted Pixel). Not started: the receiver itself.
