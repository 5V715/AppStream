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

## The unknown (must come from `com.google.android.gms`)

When GMS opens the Nearby secure channel to the receiver, does it require the peer to be:

- **(a) a CryptAuth-enrolled "Better Together" device** in the *same Google account*
  (the Eche/Phone Hub model — `refs/device_to_device_authenticator.h`, the 5-step
  device-to-device handshake over long-term enrolled keys), **or**
- **(b) just any peer that completes CDM association + Nearby UKEY2** (a per-session
  pairing, no account enrolment)?

- **(a) is a wall.** Emulating CryptAuth enrolment means minting device keys the Google
  account backend will vouch for — fragile and server-breakable.
- **(b) is a weekend.** UKEY2 has open implementations; we'd pair like any companion.

The classic Phone Hub / Eche path is firmly (a). The **open question is whether the newer
`ambient.streaming` + CDM-self-managed flow relaxes to (b)** for non-ChromeOS receivers —
the Googlebook "connects automatically when you sign in" behaviour hints the trust may
still be account-bound, but the CDM self-managed path is a new ingredient.

## How to answer it (next step)

1. **Static, targeted GMS teardown** — don't decompile all 121 MB. Pull just the Nearby +
   auth modules and grep for the app-streaming service id and the handshake:
   ```bash
   # from the extracted GMS base.apk + feature splits:
   tools/teardown.sh /path/to/gms_base.apk out_gms
   rg -i 'appstream|exo|mirroring|COMPANION_DEVICE_APP_STREAMING' out_gms/sources
   rg -i 'ukey2|Ukey2|D2DConnection|cryptauth|DeviceToDevice|BetterTogether' out_gms/sources
   ```
   Find the service id string Nearby advertises/accepts for app streaming, and whether the
   accept path checks account enrolment or only the UKEY2 result.

2. **Runtime capture on a rooted Pixel** (ground truth):
   ```bash
   adb logcat | rg -i 'nearby|ukey2|securechannel|cryptauth|exo|appstream|mirroring'
   # Frida: hook the UKEY2 finish + the Nearby accept callback; dump whether an
   # account/enrollment check gates the accept, and the service id + endpoint info.
   ```

Resolve (a) vs (b) before writing a line of receiver code — it's the decision the whole
plan pivots on (`docs/03-linux-client-plan.md`).
