#!/usr/bin/env python3
"""Smoke test for the release APK on an emulator prepared by run_e2e.py.

Checks that the release build is not debuggable, receives and queues bank SMS, and sends nothing to the
local test server even when given the test key the debug build uses: release builds allow HTTPS only, so the
key's plain-HTTP token endpoint is refused on the phone, and the Sheets override applies to debug builds only.
The upload must then fail as a retryable network error and be scheduled for retry.

    python3 e2e/release_smoke.py --apk build/outputs/lift-fuel-companion-release.apk
"""
from __future__ import annotations

import argparse
import json
import os
import subprocess
import sys
import tempfile
import time
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
from fake_google import FakeGoogle, make_service_account, serve  # noqa: E402

PKG = "com.saketh.liftfuel"
ROOT = Path(__file__).resolve().parent.parent


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--apk", default=str(ROOT / "build/outputs/lift-fuel-companion-release.apk"))
    ap.add_argument("--adb", default=os.environ.get("ADB", "adb"))
    a = ap.parse_args()

    def adb(*args, check=True):
        p = subprocess.run([a.adb, *args], capture_output=True, text=True, timeout=600)
        if check and p.returncode != 0:
            raise SystemExit(f"adb {' '.join(args)}: {p.stdout} {p.stderr}")
        return p.stdout

    sa, pub = make_service_account("http://10.0.2.2:8085/token", "http://10.0.2.2:8085")
    g = FakeGoogle("16Qghy0GqK3M2cZG22grF3FN9IN_-_R2NeKPRRXmCAvg", sa, pub, {"Settings": [["key", "value"]], "Transactions": [["id", "date", "amount"]]})
    httpd = serve(g, 8085)
    results = []

    def check(name, ok, detail=""):
        results.append((name, ok))
        print(("PASS " if ok else "FAIL ") + name + (f"  ({detail})" if detail else ""), flush=True)

    try:
        adb("uninstall", PKG, check=False)
        adb("install", a.apk)
        flags = adb("shell", f"dumpsys package {PKG} | grep -m1 'pkgFlags'")
        check("release build is not debuggable", "DEBUGGABLE" not in flags, flags.strip())
        for perm in ("RECEIVE_SMS", "READ_SMS", "POST_NOTIFICATIONS"):
            adb("shell", f"pm grant {PKG} android.permission.{perm}")
        adb("logcat", "-c")
        adb("shell", f"am start -W -n {PKG}/.MainActivity")
        time.sleep(20)
        with tempfile.NamedTemporaryFile("w", suffix=".json", delete=False) as f:
            json.dump(sa, f)
        adb("push", f.name, f"/sdcard/Android/data/{PKG}/files/service-account.json")
        os.unlink(f.name)
        adb("shell", "input keyevent KEYCODE_HOME")
        adb("shell", f"am start -W -n {PKG}/.MainActivity")
        adb("emu", "sms", "send", "VM-HDFCBK-S", "Sent Rs.10.00\\nFrom HDFC Bank A/C *1234\\nTo RELEASE SMOKE\\nRef 627812345900")
        deadline = time.time() + 300
        log = ""
        while time.time() < deadline:
            log = adb("logcat", "-d", "-s", "LiftFuel:*")
            if "RELEASE SMOKE queued" in log and "upload retry" in log:
                break
            time.sleep(5)
        check("bank SMS received and queued", "RELEASE SMOKE queued" in log)
        check("upload fails as a retryable network error and is scheduled for retry", "Network:" in log and "upload retry" in log,
              next((l.split("LiftFuel: ")[-1] for l in log.splitlines() if "sync failed" in l), "no failure logged"))
        check("nothing reaches the test server: cleartext refused, HTTPS only", not g.log and "Cleartext" in log, f"{len(g.log)} request(s)")
    finally:
        httpd.shutdown()
    sys.exit(0 if all(ok for _, ok in results) else 1)


if __name__ == "__main__":
    main()
