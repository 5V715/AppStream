# Linux receiver — build plan

Target the **Exo + WebRTC** path. The receiver impersonates the ChromeOS Eche side: it
becomes the Nearby peer the phone's GMS connects to, speaks `ExoMessage` signalling,
and runs a WebRTC peer that renders the stream in a window and sends input back.

## Layers, and the open building block for each

| Layer | What the receiver must do | Open building block |
|-------|---------------------------|---------------------|
| Discovery | Be found by GMS Nearby Connections (BLE advert + mDNS/Wi-Fi) | Nearby Connections reimpls (the Quick Share / NearDrop lineage do BLE + UKEY2) |
| Secure channel | UKEY2 handshake → authenticated channel | open UKEY2 implementations (the protocol is published) |
| Pairing | Satisfy the CDM self-managed association consent | phone-side dialog; receiver just needs the association to exist |
| Signalling | Exchange `ExoMessage` (SDP/ICE, teardown, apps-access) | `protocol/exo_messages.proto` + `refs/eche_signaler.cc` |
| Media | WebRTC peer: recv video, send input over data channel | `aiortc` (Python) or `libwebrtc` |
| Display | Render the video track in a window; map kbd/mouse to input events | SDL / GTK + the data-channel input format |

## Phasing (each phase is a go/no-go)

**Phase 0 — resolve the gate.** Do `docs/02-pairing-and-auth.md` first. If pairing is
account-bound CryptAuth (case a), stop and reassess — this is the project, and it may be a
wall. If it's CDM + UKEY2 (case b), continue.

**Phase 1 — get discovered + paired.** A Linux Nearby-Connections endpoint that the phone
sees and completes UKEY2 + CDM association with. Success = the phone shows the receiver in
its companion list and opens the channel. No media yet. This proves/kills the whole idea.

**Phase 2 — signalling loop.** Once the channel is up, receive the phone's `ExoMessage`
`SignalingRequest` (SDP offer), answer with a `SignalingResponse`, exchange ICE. Success =
a WebRTC connection established, even with no frames rendered.

**Phase 3 — media + input.** Decode the video track into a window; implement the input
data-channel format (capture it in Phase 2 traffic). Success = a usable app window.

**Phase 4 — polish.** App picker (list streamable apps via the apps-access messages),
multi-app, clipboard, reconnect.

## Reference capture before coding

The surest spec is the phone's own traffic. On a rooted Pixel, hook the `SecureContext`
encode/decode boundary in GMS (Frida) to dump the **plaintext `ExoMessage` stream** — that
gives the exact signalling sequence, the input-event format, and the apps-access flow
without fighting the crypto. `tools/teardown.sh` + the Frida recipe in the kit README.

## Pragmatic fallback

If Phase 0/1 proves the trust is account-bound and unemulable, `scrcpy 3.x --new-display`
already streams individual phone apps into their own Linux windows over Wi-Fi, for any
Android phone, with no account coupling. It isn't Google's protocol, but it's the same
*outcome* and ships today.
