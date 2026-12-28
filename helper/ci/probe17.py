import subprocess, time, re
sh = lambda c: (lambda r: (r.stdout + r.stderr).decode(errors="replace"))(subprocess.run(["adb", "shell", c], capture_output=True))
sh("settings put global development_settings_enabled 1"); sh("settings put global hide_error_dialogs 1"); time.sleep(25)
d = sh("dumpsys package com.android.settings")
for l in sorted(set(l.strip() for l in d.splitlines() if re.search(r"wireless|adb|develop|qs_tile", l, re.I))): print("PKG", l[:200])
subprocess.run("adb pull $(adb shell pm path com.android.settings | head -1 | cut -d: -f2) s.apk", shell=True)
t = subprocess.run("$(ls -d $ANDROID_HOME/build-tools/3[4-9]* | tail -1)/aapt2 dump xmltree --file AndroidManifest.xml s.apk", shell=True, capture_output=True, text=True).stdout
blk = re.split(r"\n\s+E: (?=activity)", t)
for b in blk:
    if re.search(r"wireless|adbw|Development", b, re.I): print("ACT", " | ".join(x.strip()[-110:] for x in b.splitlines() if re.search(r"name|value|exported|permission|targetAct", x))[:900])
strs = subprocess.run("mkdir -p x && cd x && unzip -oq ../s.apk '*.dex' && strings -n 8 *.dex | grep -iE 'WirelessDebugging|QS_TILE_PREF|adb_wireless|toggle_adb' | sort -u", shell=True, capture_output=True, text=True).stdout
for l in strs.splitlines(): print("STR", l[:160])
P = "am start -W -f 0x10008000 "
C = "com.android.settings/.development.qstile.DevelopmentTiles\\$WirelessDebugging"
K = " --es :settings:fragment_args_key toggle_adb_wireless"
for n, c in {
 "tile": P + f"-a android.service.quicksettings.action.QS_TILE_PREFERENCES -p com.android.settings --ecn android.intent.extra.COMPONENT_NAME '{C}'".replace("'", "'"),
 "tile+key": P + f"-a android.service.quicksettings.action.QS_TILE_PREFERENCES -p com.android.settings --ecn android.intent.extra.COMPONENT_NAME '{C}'" + K,
 "key": P + "-a android.settings.APPLICATION_DEVELOPMENT_SETTINGS" + K,
 "adbwifi": P + "-a android.settings.WIRELESS_DEBUGGING_SETTINGS", "adbwifi2": P + "-a android.settings.ADB_WIFI_SETTINGS",
}.items():
    c = c.replace("\\$", "$"); out = sh(c); time.sleep(4); sh("uiautomator dump /sdcard/u.xml"); x = sh("cat /sdcard/u.xml")
    print("TRY", n, out.replace("\n", " ")[-160:], "=>", [t for t in re.findall(r'text="([^"]+)"', x)][:12])
