#!/usr/bin/env bash
# eche / cast-my-apps static teardown kit
# Run on YOUR machine, where the APKs and a Pixel are reachable.
# Needs: jadx (https://github.com/skylot/jadx/releases), ripgrep (rg), unzip.
#
# Usage:
#   ./teardown.sh /path/to/CrossDeviceServices.apk  out_cds
#   ./teardown.sh /path/to/PlayServices.apk          out_gms   # huge; be patient
#
# Pull the APKs off your Pixel instead of a mirror site:
#   adb shell pm path com.google.android.gms.supervision 2>/dev/null   # (not this one)
#   # Cross-device services package id varies; find it:
#   adb shell pm list packages | rg -i 'crossdevice|cross_device|mdm|better'
#   adb shell pm path <pkg>            # prints /data/app/.../base.apk (+ splits)
#   adb pull <each path>
# Play services is split; grab base.apk and all config/dpi splits, or use the
# standalone "Cross-Device Services" app from Play if present on the device.

set -euo pipefail
APK="${1:?apk path}"; OUT="${2:?out dir}"
JADX="${JADX:-jadx}"

mkdir -p "$OUT"
echo ">> decompiling $APK -> $OUT (this can take several minutes for GMS)"
"$JADX" -d "$OUT" --no-res --show-bad-code "$APK" >/dev/null 2>&1 || \
  echo "   (jadx returned nonzero; partial output is usually still fine)"

SRC="$OUT/sources"
echo; echo "============================================================"
echo " 1. SESSION TYPE  — is it Cast mirroring, WebRTC(Exo), or both?"
echo "============================================================"
rg -il --no-messages -e 'CastMirroring' -e 'MirroringAppStream' \
   -e 'RemotingSink|RemotingSource|CAST_V2_MIRRORING' "$SRC" | head -40
echo "--- WebRTC / Exo (the Eche path) ---"
rg -il --no-messages -e 'PeerConnection|RTCPeerConnection|IceCandidate' \
   -e 'ExoMessage|SignalingRequest|SignalingResponse|exo_messages' "$SRC" | head -40
echo "--- codecs / RTP (media path) ---"
rg -in --no-messages -e 'H264|H265|HEVC|AV1|VP8|VP9|Opus|RtpSender|rtp' "$SRC" | head -20

echo; echo "============================================================"
echo " 2. TRANSPORT  — Nearby Connections vs BLE vs direct TCP"
echo "============================================================"
rg -il --no-messages -e 'NearbyConnection|Nearby\.|startAdvertising|startDiscovery' \
   -e 'WeaveConnection|BleWeave|GATT|BluetoothGatt' \
   -e 'mDNS|ServiceInfo|NsdManager|ServerSocket|SSLSocket' "$SRC" | head -40

echo; echo "============================================================"
echo " 3. AUTH / PAIRING  — the gate (CryptAuth / device-to-device)"
echo "============================================================"
rg -il --no-messages -e 'CryptAuth|DeviceSync|device_to_device|SecureMessage' \
   -e 'BetterTogether|multidevice|EnrollDevice|GcmDeviceInfo' \
   -e 'SessionKeys|ResponderAuth|InitiatorAuth|Ukey2|UKEY2' "$SRC" | head -40
echo "--- UKEY2 is the modern handshake used by Nearby; grep its states ---"
rg -in --no-messages -e 'Ukey2ClientInit|Ukey2ServerInit|Ukey2ClientFinished|D2D' "$SRC" | head -20

echo; echo "============================================================"
echo " 4. PROTOS  — dump every bundled .proto descriptor to read the wire format"
echo "============================================================"
# jadx won't give .proto; pull descriptors straight from the dex/resources:
TMP="$(mktemp -d)"; unzip -o -q "$APK" -d "$TMP" || true
rg -l --no-messages '' "$TMP" 2>/dev/null | rg -i '\.proto$|descriptor' | head -20
# generated protobuf classes carry the field map; list the signalling ones:
rg -il --no-messages -e 'extends GeneratedMessageLite' "$SRC" \
  | rg -i 'signal|exo|mirror|stream|offer|cast' | head -40
rm -rf "$TMP"

echo; echo ">> done. Start with section 1: the file hits there name the service class."
echo ">> Follow its constructor to find which transport (2) and auth (3) it wires up."
