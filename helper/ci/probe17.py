import re, sys, time, subprocess
from engine import *
sh = lambda c: (lambda r: (r.stdout + r.stderr).decode(errors="replace"))(subprocess.run(["adb", "shell", c], capture_output=True))
sh("settings put global hide_error_dialogs 1"); sh("locksettings set-pin 1234"); time.sleep(20)
apk = sh("pm path dev.silas.appstream.helper").strip().split("package:")[-1]; subprocess.run(["adb", "forward", "tcp:8080", "tcp:8080"])
def unlock(): sh("input keyevent 224"); time.sleep(1); sh("wm dismiss-keyguard"); time.sleep(2); sh("input -d 0 text 1234"); sh("input -d 0 keyevent 66"); time.sleep(3)
unlock()
for mode in ("--mode=app --pkg=com.android.settings --w=1080 --h=1920 --dpi=320", "--mode=desktop --w=1280 --h=720 --dpi=160 --screenoff=sleep"):
    unlock(); sh("logcat -c"); adbd = sh("pidof adbd").strip()
    p = subprocess.Popen(["adb", "shell", f"(trap '' HUP; APPSTREAM_SECRET={SECRET} CLASSPATH={apk} app_process / dev.silas.appstream.helper.Main {mode} > /data/local/tmp/p.log 2>&1; echo EXIT $? >> /data/local/tmp/p.log) & sleep 200"])
    time.sleep(10); next_minute(); pid = sh("pgrep -f 'helper.[M]ain'").split(); ck = login(codes())[1]
    try: print("P", mode, "frames", picture(ck, "p"))
    except Exception as e: print("P", mode, "EXC", repr(e))
    time.sleep(4)
    print("P pids", pid, "->", sh("pgrep -f 'helper.[M]ain'").split(), "adbd", adbd, "->", sh("pidof adbd").strip(), "forward", subprocess.run(["adb", "forward", "--list"], capture_output=True, text=True).stdout.strip())
    for l in sh("tail -25 /data/local/tmp/p.log").splitlines(): print("PLOG", l[:220])
    for l in sh("logcat -d -v time").splitlines():
        if re.search(r"FATAL|AndroidRuntime|tombstone|DEBUG|adbd|virtual ?display|VirtualDisplay|AppStream|lowmemory|Killing|killProcess|SIGABRT|lockNow|UsbDevice|Force stop|DisplayGroup|AdbDebugging", l, re.I): print("PCAT", l[:260])
    sh("pkill -f 'helper.[M]ain'"); p.kill(); time.sleep(3); sh(f"CLASSPATH={apk} app_process / dev.silas.appstream.helper.PanelOn")
