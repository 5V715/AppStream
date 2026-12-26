# AppStream helper

The phone-side chain as a single `app_process` program: system Context → app-streaming
association → VirtualDevice (always-unlocked) → trusted virtual display (backed by an H.264
encoder surface) → virtual touchscreen → launch the target app → WebSocket stream to a
browser with pointer input. It logs **PASS/FAIL per step**, so the first on-device run tells
us exactly how far the chain gets.

> Not installed as an app. The APK is a code container; its dex runs under the shell user,
> which is what holds `CREATE_VIRTUAL_DEVICE`. Built, not verified at runtime — CI only
> proves it compiles. The runtime risks, roughly in order: the system-Context bootstrap
> (`SystemContext`), and whether NanoHTTPD's WebSocket server runs cleanly under app_process.

## Get the APK

From GitHub Actions → "Build helper APK" → artifact `appstream-helper-debug-apk`. (Or build
`helper/` in Android Studio / `gradle assembleDebug`.)

## Run it (one-time, over adb from a PC for now)

```bash
# 0. (once) create the app-streaming association for the shell user, if you haven't:
adb shell cmd companiondevice associate 0 com.android.shell 02:00:00:00:00:01 \
    android.app.role.COMPANION_DEVICE_APP_STREAMING

# 1. push the APK somewhere shell can read it
adb push app-debug.apk /data/local/tmp/helper.apk

# 2. run the helper as the shell user
adb shell CLASSPATH=/data/local/tmp/helper.apk app_process / \
    dev.silas.appstream.helper.Main --pkg=com.duolingo --w=1080 --h=1920 --dpi=320 --port=8080
```

Watch the output: each `STEP n: PASS/FAIL` line shows progress. On full success it prints a
`http://<phone-ip>:8080/` URL — open it in Chrome on the same network. You should see
Duolingo and be able to tap it from the browser; the phone's own screen can be off.

## What to send back if it fails

Copy the `STEP n: FAIL: ...` line and the few `at ...` lines under it. The step number tells
us which part of the chain to fix:

| Fails at | Likely cause / next move |
|----------|--------------------------|
| 1 system context | `ActivityThread` reflection differs on this build — adjust bootstrap |
| 2 association | run the associate command above, or pass `--assoc=<id>` |
| 4 device / 5 display | VirtualDevice API shape differs, or display flags — adjust |
| 9 launch | package not installed, or launch-on-display refused |
| black browser, steps pass | target app sets `FLAG_SECURE` (e.g. Signal) — expected |

## Next

Once the chain passes, this gets wrapped by the AppStream app: libadb-android pairs with the
phone's own adbd over loopback and starts this helper with no PC, and the vm-droid server +
OTP replace the bare WebSocket server here.
