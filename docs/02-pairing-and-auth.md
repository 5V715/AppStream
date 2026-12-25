# Pairing & auth — the gate

The media and signalling are solvable. Whether a non-Google Linux box can **pair** is the
project's real risk. Here is what's settled from the APK and what still has to be answered
from GMS.

## Settled (from `com.google.ambient.streaming`)

**CompanionDeviceManager, self-managed association.** `core.CompanionDeviceSetupActivity`:

```java
AssociationRequest build = new AssociationRequest.Builder()
    .setForceConfirmation(true)
    .setDisplayName(str2)
    .setSelfManaged(true)
    .setDeviceProfile("android.app.role.COMPANION_DEVICE_APP_STREAMING")
    .build();
```

`setSelfManaged(true)` + the app-streaming device profile is the documented AOSP mechanism
for an app that manages its own transport to a companion. It triggers a system consent
dialog on the phone. The receiver is the "companion device"; the association is keyed on
display name + profile.

**Transport is GMS Nearby Connections.** The app references
`com.google.android.gms.nearby.connection` (and `…connection.service.START`). Nearby
Connections' own security is a **UKEY2** handshake (X25519 + an out-of-band/visual
verification), producing an authenticated channel. The streaming app itself contains **no**
UKEY2 / CryptAuth / device-to-device code — that all lives in GMS.

**The AIDL boundary is cert-pinned.** `ExoNearbySignalingService.onBind()` only accepts
`com.google.android.gms` matching a fixed set of signing-cert SHA-256 hashes. This is
phone-internal (app↔GMS), so it does not constrain our receiver — but it confirms GMS is
the only thing the app will talk to for signalling transport.

## RESOLVED (static GMS teardown, base.apk 203 MB, v26.50.32)

GMS is obfuscated, so classes located by string constants, then classes5.dex (Exo) and
classes6.dex (Cast mirroring) decompiled. **Both paths are gated by Google-issued device
credentials. Neither is a self-satisfiable UKEY2/CDM pairing.**

**Exo / WebRTC path → Better Together / CryptAuth enrolment** (classes5.dex). Strings:
`IS_ENROLLED_AS_ASSOCIATED_DEVICE`, `Exo__immediately_enroll_exo_support`,
`GetDeviceAuthorizationKeysOperation`, `No authorized devices were found.`,
`SignalingMessage{remoteDeviceId=…}`, `getAppStreamingPolicy`, all under Better Together
setup. The receiver must be an **enrolled associated device** in the Google account, with
device-authorization keys the account backend issues — the Eche model
(`refs/device_to_device_authenticator.h`). CDM + UKEY2 is the transport, but acceptance is
keyed on an enrolled `remoteDeviceId`.

**Cast mirroring path → Cast device certificate chain** (classes6.dex). The mirroring
session does a TLS handshake with device authentication:
- `bjqm.java`: throws `"The device certificate chain is null or empty"`.
- `bmpt.java`: `"Server certificate chain invalid"` (expiry / not-yet-valid checks).
- `bjvu.java`: `"Device authentication succeeded."`
Plus a per-device consent dialog (`SecurePairingSessionState`, `Requesting consent for
device`). The receiver must present a **Cast device certificate chain** rooted in a
Google/Cast CA — the same wall `node-castv2` hit ("device authentication gets in the way").

### Verdict

A faithful clean-room Linux receiver is **blocked at the device-identity layer on both
paths**. You cannot mint either credential yourself:

- CryptAuth associated-device enrolment → needs the account backend to vouch for keys.
- Cast device cert chain → needs a cert signed up to Google's Cast root.

The media (WebRTC / Open Screen) and the signalling (`ExoMessage`) remain fully open and
reimplementable — the lock is purely the handshake identity.

### What's left that could actually work

1. **Borrow a real credential instead of minting one.** Run genuine GMS inside
   **Waydroid**/an Android container on the Linux box, enrol it in the account as an
   associated device, and let *it* terminate the secure channel; bridge the decrypted
   WebRTC/Cast stream out to a native window. Heavy, but uses real credentials, so it
   doesn't fight the auth. This is the only path that keeps Google's protocol end to end.
2. **Runtime confirmation** (if an older/rootable device turns up): hook the accept path to
   double-check there's no dev/test flag that relaxes either gate. Low odds, but cheap.
3. **Abandon the protocol, keep the outcome:** `scrcpy 3.x --new-display` (below).
