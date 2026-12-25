# Architecture

Reconstructed from `com.google.ambient.streaming` v1.0.1393 (jadx) + Chromium (`refs/`).
Google's own classes keep their names and log strings; only third-party deps are
obfuscated (`defpackage.*`), so the control flow reads clearly.

## The roles

```
  ANDROID PHONE (sender)                         RECEIVER (ChromeOS / Googlebook / us)
  ┌─────────────────────────────┐                ┌──────────────────────────────┐
  │ com.google.ambient.streaming │                │  Eche SWA (Chromium)  — open   │
  │  ├ Exo endpoint (WebRTC)     │                │   or Googlebook Cast receiver  │
  │  ├ AppCast (Open Screen)     │                │   or  OUR LINUX CLIENT         │
  │  ├ VirtualDisplay host       │                └──────────────┬─────────────────┘
  │  └ CompanionDeviceManager    │                               │
  └──────────────┬──────────────┘                               │
                 │ AIDL (cert-pinned)                            │
  ┌──────────────┴──────────────┐      Nearby Connections        │
  │ com.google.android.gms       │◄──── (UKEY2 secure channel) ──►│
  │  ├ Nearby Connections        │                               │
  │  ├ secure channel / trust    │                               │
  │  └ CryptAuth / Better Together                                │
  └─────────────────────────────┘
```

The streaming app does **not** own the network. It is an Exo/Cast endpoint that hands
WebRTC/stream data to **GMS**, which owns discovery, the secure channel and transport.

## Path A — Exo + WebRTC (classic Chromebook Phone Hub)

**Signalling.** `api.ExoNearbySignalingService` is a bound service. Its `onBind()`
rejects every caller except `com.google.android.gms` (pinned to a set of signing-cert
SHA-256 hashes); the reject log reads *"Not authorized to receive WebRTC signals from
G->B"*. So GMS binds this service and shuttles WebRTC signalling in and out. On teardown
it sends an "unbind G->X" message. The wire framing is the `ExoMessage` protobuf —
reconstructed in full in `protocol/exo_messages.proto` from the Chromium receiver:

- `SignalingRequest/Response { bytes data }` — raw SDP / ICE candidates.
- `SignalingAction { ACTION_TEAR_DOWN }`.
- `NetworkInfo { bytes ssid; bool mobile_network }` — both ends compare a **hashed Wi-Fi
  SSID**; different networks or remote-on-cellular is treated as a failure
  (`refs/eche_signaler.cc`).
- `SendAppsSetupRequest/Response`, `GetAppsAccessStateRequest/Response`, `StatusChange
  {STREAM_START, STREAM_STOP}`, `PolicyStateChange`.

**Media.** Full `org.webrtc` JNI (84 classes: `PeerConnection`, `PeerConnectionFactory`,
`RtpTransceiver`, `DataChannel`, `IceCandidate`, `SessionDescription`) over
`libjingle_peerconnection_so.so`. So once signalling completes it is a **standard WebRTC
peer** — H.264/VP8/VP9 video + a data channel for input events. A Chromium comment points
the receiver video logic at `google3: typescript/webrtc/webrtc_peer_connection.ts`, i.e.
the receiver is a TypeScript WebRTC peer (the web app).

## Path B — AppCast + Open Screen (newer Googlebook "Cast My Apps")

Media/transport here is **Open Screen** (Google's Cast implementation), not WebRTC:

- `multidevicesync/appcast/core/openscreen/JniOpenScreenReceiver` + `…Sender` wrap
  `libopenscreen_jni.so` / `libappcast_openscreen_jni.so`.
- `JniOpenScreenReceiver` takes an Android `Surface` to render onto and **key material**
  (two keypairs/secrets passed into the constructor) — i.e. Cast Streaming with its own
  key exchange riding on the paired channel.
- Session/control lives in `appstreaming.cast.StreamingSessionManagerService` and
  `CastMirroringService`, with a rich control vocabulary (`START_STREAMING`,
  `STOP_STREAMING`, `ENTER/EXIT_FULLSCREEN`, app picker, toolbar).

This is the path with the active feature work; it's also the one whose receiver is
**not** open (Open Screen the library is open; Google's app-streaming receiver app isn't).

## Shared: hosting + pairing

- **VirtualDisplay / VirtualDeviceManager** (`CREATE_VIRTUAL_DEVICE`, `ADD_TRUSTED_DISPLAY`,
  `ADD_MIRROR_DISPLAY`): the streamed app is rendered to an off-screen virtual display so
  it doesn't disrupt the phone's main screen.
- **CompanionDeviceManager**: see `docs/02-pairing-and-auth.md`.

## Why the split matters for us

The **Exo/WebRTC path is the better target**: every layer has an open reference
(`ExoMessage` proto here; WebRTC via `aiortc`/`libwebrtc`; the ChromeOS receiver in
`refs/`). The AppCast/Open Screen path means reimplementing a Cast-streaming receiver with
Google's key exchange and no open receiver to crib from. Start with Exo.
