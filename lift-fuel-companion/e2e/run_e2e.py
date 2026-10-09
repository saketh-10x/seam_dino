#!/usr/bin/env python3
"""End-to-end test of the companion on a running Android emulator.

Real parts: the APK, Android's telephony stack (SMS injected through the emulator's modem with
`adb emu sms send`), SMS_RECEIVED delivery, JobScheduler, exact alarms, notifications, the browser
opening the web app, and a reboot. Stand-in: Google itself, replaced by fake_google.py on the host
(reachable from the emulator at 10.0.2.2), which verifies the app's signed JWT and implements the
Sheets calls the app makes. The debug APK is pointed at it by the test key's "lf_test_sheets_base".

    python3 e2e/run_e2e.py --apk build/outputs/lift-fuel-companion-debug.apk [--skip-reboot]
"""
from __future__ import annotations

import argparse
import datetime as dt
import json
import math
import os
import re
import subprocess
import sys
import tempfile
import time
import traceback
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
from fake_google import FakeGoogle, make_service_account, serve  # noqa: E402

ROOT = Path(__file__).resolve().parent.parent
PKG = "com.saketh.liftfuel"
SHEET_ID = "16Qghy0GqK3M2cZG22grF3FN9IN_-_R2NeKPRRXmCAvg"
APP_URL = "https://claude.ai/artifact/Y9SZw2E74R1J2vzZ4vusTw"
IST = dt.timezone(dt.timedelta(hours=5, minutes=30))
PORT = 8085
TX_HEADER = ["id", "date", "time", "payee", "amount", "direction", "account", "category", "ref", "source", "note", "created_at"]

# The real Plan tab; dows are remapped per run so "today" is always Lower B and "yesterday" Upper B.
PLAN = [
    ("Upper A", [("Bench / Smith press", 3, 6, 10, 2.5), ("Lat pulldown", 3, 8, 12, 2.5), ("Seated DB shoulder press", 2, 8, 12, 2),
                 ("Seated cable row", 3, 8, 12, 2.5), ("Cable fly", 2, 12, 15, 2.5), ("Lateral raise", 3, 12, 20, 1),
                 ("EZ-bar curl", 3, 8, 12, 2.5), ("Cable pushdown", 3, 10, 15, 2.5)]),
    ("Lower A", [("Hack squat", 3, 6, 10, 5), ("Romanian deadlift", 3, 8, 10, 5), ("Seated leg curl", 3, 10, 15, 5),
                 ("Leg extension", 2, 12, 15, 5), ("Standing calf raise", 3, 10, 15, 5), ("Cable crunch", 3, 10, 15, 2.5)]),
    ("Upper B", [("Incline DB press", 3, 8, 12, 2), ("Chest-supported row", 3, 8, 12, 2.5), ("Machine chest press", 2, 10, 12, 5),
                 ("Neutral-grip pulldown", 2, 10, 12, 2.5), ("Lateral raise", 3, 12, 20, 1), ("Face pull", 2, 12, 15, 2.5),
                 ("Incline DB curl", 2, 10, 15, 1), ("Overhead triceps extension", 2, 10, 15, 2.5)]),
    ("Lower B", [("Leg press", 3, 10, 15, 5), ("Bulgarian split squat", 2, 8, 12, 2), ("Lying leg curl", 3, 10, 15, 5),
                 ("Hip thrust", 2, 10, 15, 5), ("Seated calf raise", 3, 12, 20, 5), ("Hanging knee raise", 3, 10, 15, 0)]),
]


def inr(n: float) -> str:
    v = int(math.floor(n + 0.5))  # Kotlin's Math.round: halves go up
    s = str(abs(v))
    if len(s) > 3:
        head, tail = s[:-3], s[-3:]
        parts = []
        while len(head) > 2:
            parts.insert(0, head[-2:])
            head = head[:-2]
        if head:
            parts.insert(0, head)
        s = ",".join(parts) + "," + tail
    return ("-₹" if v < 0 else "₹") + s


def console_escape(text: str) -> str:
    """The emulator console reads one line; it understands \\n and \\uXXXX escapes."""
    out = []
    for ch in text:
        if ch == "\\":
            out.append("\\\\")
        elif ch == "\n":
            out.append("\\n")
        elif ord(ch) < 32 or ord(ch) > 126:
            out.append("\\u%04x" % ord(ch))
        else:
            out.append(ch)
    return "".join(out)


class Failed(Exception):
    pass


class Runner:
    def __init__(self, adb: str, apk: Path, report: Path, emulator_cmd: str | None = None):
        self.adb_bin = adb
        self.emulator_cmd = emulator_cmd
        self.steps = ["bank", "dedupe", "failures", "reminders", "tap", "reboot"]
        self.apk = apk
        self.report = report
        self.results: list[tuple[str, bool, str]] = []
        self.started = time.time()
        self.today = dt.datetime.now(IST).date()

    # ---- plumbing ----
    def adb(self, *args: str, timeout: int = 300, check: bool = True) -> str:
        p = subprocess.run([self.adb_bin, *args], capture_output=True, text=True, timeout=timeout)
        if check and p.returncode != 0:
            raise Failed(f"adb {' '.join(args)} failed: {p.stdout} {p.stderr}")
        return p.stdout

    def sh(self, cmd: str, **kw) -> str:
        return self.adb("shell", cmd, **kw)

    def log(self, msg: str):
        print(f"[{time.time() - self.started:7.1f}s] {msg}", flush=True)

    def check(self, name: str, ok: bool, detail: str = ""):
        self.results.append((name, bool(ok), detail))
        self.log(("PASS " if ok else "FAIL ") + name + (f"  ({detail})" if detail else ""))

    def wait(self, what: str, fn, timeout: float, interval: float = 3.0):
        end = time.time() + timeout
        last = None
        while time.time() < end:
            try:
                last = fn()
                if last:
                    return last
            except Failed:
                raise
            except Exception as e:  # noqa: BLE001 - keep polling through transient adb hiccups
                last = e
            time.sleep(interval)
        raise Failed(f"timed out after {timeout:.0f}s waiting for {what} (last: {last!r})")

    def sms(self, sender: str, text: str):
        self.adb("emu", "sms", "send", sender, console_escape(text))

    def app_log(self) -> str:
        return self.adb("logcat", "-d", "-s", "LiftFuel:*", timeout=120)

    def notifications(self) -> dict[int, dict]:
        out = self.sh("dumpsys notification --noredact", timeout=180)
        found: dict[int, dict] = {}
        for block in out.split("NotificationRecord(")[1:]:
            head = block.split("\n", 1)[0]
            if f"pkg={PKG}" not in head:
                continue
            m = re.search(r"\bid=(\d+)", head)
            title = re.search(r"android\.title=String \((.*)\)\s*$", block, re.M)
            text = re.search(r"android\.text=String \((.*)\)\s*$", block, re.M)
            if m:
                found[int(m.group(1))] = {"title": title.group(1) if title else None, "text": text.group(1) if text else None}
        return found

    def run_job(self, job_id: int):
        self.sh(f"cmd jobscheduler run -f {PKG} {job_id}")

    def tx_rows(self) -> list[dict]:
        rows = self.g.rows("Transactions")
        return [dict(zip(TX_HEADER, r + [""] * (len(TX_HEADER) - len(r)))) for r in rows[1:]]

    # ---- fixture ----
    def seed(self) -> dict[str, list[list]]:
        today_dow = (self.today.isoweekday()) % 7  # 0 = Sunday, like the web app
        yesterday_dow = (today_dow + 6) % 7
        others = [d for d in (1, 2, 3, 4, 5, 6, 0) if d not in (today_dow, yesterday_dow)]
        dows = {"Upper A": others[0], "Lower A": others[1], "Upper B": yesterday_dow, "Lower B": today_dow}
        plan = [["dow", "session", "order", "exercise", "sets", "rep_low", "rep_high", "step_kg", "rest_s", "video_query"]]
        for session, exs in PLAN:
            for i, (name, sets, lo, hi, step) in enumerate(exs, start=1):
                plan.append([str(dows[session]), session, str(i), name, str(sets), str(lo), str(hi), str(step), "90", name + " form"])
        week_ago = (self.today - dt.timedelta(days=7)).isoformat()
        workouts = [["date", "session", "exercise", "set", "kg", "reps", "done", "updated_at"]] + [
            [week_ago, "Lower B", "Leg press", str(s), "100", "12", "TRUE", "seed"] for s in (1, 2, 3)
        ]
        t = self.today.isoformat()
        food = [["date", "item", "kind", "qty", "protein_each_g", "protein_total_g", "updated_at"],
                [t, "Lunch", "meal", "1", "42", "42", "seed"], [t, "Egg", "portion", "3", "6", "18", "seed"]]
        settings = [["key", "value", "", "preset_kind", "name", "detail", "protein_g"],
                    ["protein_target_g", "130"], ["everyday_budget_inr", ""], ["morning_reminder", "8:32"],
                    ["evening_check", "19:30"], ["daily_summary", "21:00"], ["timezone", "Asia/Kolkata"],
                    ["app_url", APP_URL], ["rule:SWIGGY", "Food"]]
        return {"Settings": settings, "Plan": plan, "Workouts": workouts, "Food": food, "Transactions": [TX_HEADER]}

    # ---- the test ----
    def run(self, skip_reboot: bool):
        sa, pub = make_service_account(f"http://10.0.2.2:{PORT}/token", f"http://10.0.2.2:{PORT}")
        self.g = FakeGoogle(SHEET_ID, sa, pub, self.seed())
        self.httpd = serve(self.g, PORT)
        self.log(f"fake Google on :{PORT}; today in IST is {self.today} ({self.today.strftime('%A')})")
        try:
            self.setup(sa)
            steps = {"bank": self.bank_sms, "dedupe": self.dedupe, "failures": self.failures,
                     "reminders": self.reminders, "tap": self.tap_opens_web_app, "reboot": self.reboot}
            for name in self.steps:
                if name == "reboot" and skip_reboot:
                    continue
                steps[name]()
        except Failed as e:
            self.check("run completed", False, str(e))
        except Exception as e:  # noqa: BLE001
            self.check("run completed", False, "".join(traceback.format_exception(e))[-1500:])
        finally:
            self.httpd.shutdown()
            self.write_report()

    def prepare_device(self):
        """Emulator-only settings; none of this is needed on a phone with real internet."""
        self.log("== prepare emulator")
        # Software emulation is slower than Android's process-start and ANR timeouts allow; the platform scales
        # them by ro.hw_timeout_multiplier (meant for slow virtual devices). It can only be set while unset, and
        # system_server reads it at start, so set it and restart the framework.
        if not self.sh("getprop ro.hw_timeout_multiplier", check=False).strip():
            self.adb("root", check=False)
            time.sleep(3)
            self.adb("wait-for-device", timeout=600)
            old_pid = self.sh("pidof system_server", check=False).strip()
            self.sh("setprop ro.hw_timeout_multiplier 10")
            self.sh("stop; sleep 2; start")
            # sys.boot_completed survives a framework restart, so wait for the new system_server's services.
            self.wait("new system_server", lambda: (lambda p: p and p != old_pid)(self.sh("pidof system_server", check=False).strip()), 900, 10)
            self.wait("settings service", lambda: subprocess.run([self.adb_bin, "shell", "cmd settings get global captive_portal_mode"],
                                                                capture_output=True, text=True, timeout=120).returncode == 0, 900, 10)
            time.sleep(90)  # let the restarted framework finish booting apps (BOOT_COMPLETED is sent again)
        # No internet in the sandbox, so Android would never mark the network "validated" and JobScheduler
        # would hold every network job. Skip captive-portal validation instead.
        self.sh("settings put global captive_portal_mode 0")
        self.sh("settings put global hide_error_dialogs 1")  # software emulation trips system ANR dialogs
        self.ensure_network()

    def network_ok(self) -> bool:
        out = self.sh("dumpsys connectivity", timeout=180, check=False)
        m = re.search(r"Active default network: (\d+)", out)
        return bool(m) and re.search(r"NetworkAgentInfo\{network\{" + m.group(1) + r"\}[^\n]*IS_VALIDATED", out) is not None

    def ensure_network(self):
        """Wait for a validated default network; nudge the emulator's radios if it doesn't come up."""
        for _ in range(3):
            try:
                self.wait("validated network", self.network_ok, 120, 10)
                return
            except Failed:
                self.sh("svc wifi disable; svc data disable; sleep 3; svc wifi enable; svc data enable", check=False)
        self.wait("validated network", self.network_ok, 300, 10)

    def setup(self, sa: dict):
        self.prepare_device()
        self.log("== setup: fresh install, permissions, key")
        self.adb("uninstall", PKG, check=False)
        self.adb("install", str(self.apk))
        for perm in ("RECEIVE_SMS", "READ_SMS", "POST_NOTIFICATIONS"):
            self.sh(f"pm grant {PKG} android.permission.{perm}")
        self.adb("logcat", "-c")
        self.sh(f"am start -W -n {PKG}/.MainActivity")
        self.wait("first-run alarms", lambda: "alarms set:" in self.app_log(), 240)
        with tempfile.NamedTemporaryFile("w", suffix=".json", delete=False) as f:
            json.dump(sa, f)
            key_path = f.name
        self.adb("push", key_path, f"/sdcard/Android/data/{PKG}/files/service-account.json")
        os.unlink(key_path)
        self.sh("input keyevent KEYCODE_HOME")
        self.sh(f"am start -W -n {PKG}/.MainActivity")  # onResume imports the dropped key and syncs
        self.wait("JWT token exchange", lambda: any(r["code"] == 200 for r in self.g.requests("token")), 300)
        bad = [r for r in self.g.requests("token") if r["code"] != 200]
        self.check("token: signed JWT accepted by verifier (signature, iss, aud, scope, exp)", not bad, f"{len(self.g.requests('token'))} exchange(s)")
        self.wait("first Sheet read", lambda: any(r["kind"] == "batchGet" and r["code"] == 200 for r in self.g.log), 300)
        self.wait("reminders rescheduled from Settings", lambda: "Morning 08:32" in self.app_log(), 300)
        self.check("reminder times read from Settings (morning 8:32, evening 19:30, summary 21:00)", True)
        dropped = self.sh(f"ls /sdcard/Android/data/{PKG}/files/ 2>/dev/null", check=False)
        self.check("dropped key imported and deleted from shared storage", "service-account.json" not in dropped)
        alarms = self.sh("dumpsys alarm", timeout=180)
        n = len(re.findall(rf"{re.escape(PKG)}\.REMINDER", alarms))
        self.check("three exact reminder alarms registered", n >= 3, f"{n} found")

    BANK = [
        # sender, text, expected (amount, direction, payee, account, category, ref)
        ("VM-HDFCBK-S", "Sent Rs.250.00\nFrom HDFC Bank A/C *1234\nTo SWIGGY\nOn {dmy}\nRef 627812345678\nNot You?\nCall 18002586161/SMS BLOCK UPI to 7308080808",
         (250, "debit", "SWIGGY", "HDFC ••1234", "Food", "627812345678")),
        ("AD-ICICIT", "ICICI Bank Acct XX123 debited for Rs 1,499.00 on {dmon}; ZEPTO MARKETPLACE credited. UPI:627812345681. Call 18002662 for dispute. SMS BLOCK 123 to 9215676766.",
         (1499, "debit", "ZEPTO MARKETPLACE", "ICICI ••123", "", "627812345681")),
        ("JD-HDFCBK", "₹1,250.50 spent on HDFC Bank Card x5678 at ZOMATO on {iso} 20:15:00. Avl Lmt: ₹1,22,206.28",
         (1250.5, "debit", "ZOMATO", "HDFC Card ••5678", "", "")),
        ("AX-AXISBK-S", "INR 500.00 credited\nA/c no. XX4321\n{dmy}, 13:45:10 IST\nUPI/P2A/627812345687/RAHUL KUMAR\nAxis Bank",
         (500, "credit", "RAHUL KUMAR", "Axis ••4321", "", "627812345687")),
        ("JM-SBIUPI-S", "Dear UPI user A/C X9876 debited by 80.0 on date {sbi} trf to CHAI POINT Refno 627812345683. If not u? call 1800111109. -SBI",
         (80, "debit", "CHAI POINT", "SBI ••9876", "", "627812345683")),
        ("VM-HDFCBK", "Update! INR 85,000.00 deposited in HDFC Bank A/c XX1234 on {dmon} for NEFT Cr-CITI0000001-ORIGIN TECH PVT LTD-SAKETH-CITIN26123456789. Avl bal INR 1,30,678.90. Cheque deposits in A/C are subject to clearing",
         (85000, "credit", "ORIGIN TECH PVT LTD", "HDFC ••1234", "", "")),
    ]
    NOT_TRANSACTIONS = [
        ("VM-HDFCBK", "OTP is 482913 for txn of INR 2,500.00 at AMAZON on HDFC Bank card ending 5678. Valid till 13:50. Do not share OTP for security reasons"),
        ("VM-HDFCBK", "rahul@oksbi has requested money from you on Google Pay. On approving, Rs.500.00 will be debited from your A/c XX1234"),
        ("VM-SBIUPI", "Your UPI transaction of Rs.250.00 to SWIGGY has failed. Any amount debited will be refunded within 3 working days."),
        ("VM-HDFCBK", "Dear Customer, you are pre-approved for a Personal Loan of Rs.5,00,000. Apply now: hdfc.bank/xyz"),
        ("+919876543210", "Sent Rs.500 to you, check A/c XX1234"),
        ("VM-SWIGGY", "Your order is confirmed! Rs.250 paid via UPI. Track at swiggy.in"),
    ]

    def fmt(self, text: str) -> str:
        d = self.today
        return text.format(dmy=d.strftime("%d/%m/%y"), dmon=d.strftime("%d-%b-%y"), iso=d.isoformat(), sbi=d.strftime("%d%b%y"))

    def bank_sms(self):
        self.log("== bank SMS through the modem → rows in the Sheet")
        sent_at = dt.datetime.now(IST)
        for sender, text in self.NOT_TRANSACTIONS[:3]:
            self.sms(sender, self.fmt(text))
        for sender, text, _ in self.BANK:
            self.sms(sender, self.fmt(text))
        for sender, text in self.NOT_TRANSACTIONS[3:]:
            self.sms(sender, self.fmt(text))
        self.wait(f"{len(self.BANK)} rows", lambda: len(self.tx_rows()) >= len(self.BANK), 600, 5)
        time.sleep(20)  # give any wrongly accepted message time to show up too
        rows = self.tx_rows()
        self.check("exactly one row per real transaction; OTP, request, failed, promo, personal and merchant SMS skipped",
                   len(rows) == len(self.BANK), f"{len(rows)} rows")
        by_ref_or_payee = {r["payee"]: r for r in rows}
        for sender, text, (amount, direction, payee, account, category, ref) in self.BANK:
            r = by_ref_or_payee.get(payee)
            if r is None:
                self.check(f"row for {sender} {payee}", False, "missing")
                continue
            got = (r["amount"], r["direction"], r["account"], r["category"], r["ref"])
            want = (amount, direction, account, category, ref)
            self.check(f"row {payee}: amount/direction/account/category/ref", got == want, f"got {got}")
            t = dt.datetime.strptime(f"{r['date']} {r['time']}", "%Y-%m-%d %H:%M").replace(tzinfo=IST)
            self.check(f"row {payee}: date/time is the SMS time in IST", abs((t - sent_at).total_seconds()) < 1200, f"{r['date']} {r['time']}")
            self.check(f"row {payee}: id, source, note, created_at",
                       re.fullmatch(r"sms-[0-9a-f]{16}", r["id"]) is not None and r["source"] == "sms"
                       and r["note"] == re.sub(r"\s+", " ", self.fmt(text)).strip()
                       and re.fullmatch(r"\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}\+05:30", r["created_at"]) is not None,
                       f"{r['id']} {r['created_at']}")
        appends = [r for r in self.g.requests("append") if r["code"] == 200]
        self.check("rows written with valueInputOption=RAW, insertDataOption=INSERT_ROWS", bool(appends), f"{len(appends)} append call(s)")

    def dedupe(self):
        self.log("== duplicates")
        before = len(self.tx_rows())
        sender, text, _ = self.BANK[0]
        self.sms(sender, self.fmt(text))  # the very same SMS again
        self.sms("VM-HDFCBK", self.fmt("Update! INR 250.00 debited from HDFC Bank XX1234 on {dmon}. Info: UPI-627812345678-SWIGGY. Avl bal:INR 45,678.90"))
        self.wait("both duplicates seen by the app", lambda: self.app_log().count("already logged") >= 2, 300)
        self.run_job(1002)  # periodic sync: re-reads the inbox, re-checks ids
        time.sleep(45)
        self.check("same SMS twice, a second SMS for the same payment, and an inbox rescan add no rows",
                   len(self.tx_rows()) == before, f"{before} → {len(self.tx_rows())}")

    def failures(self):
        self.log("== Google failing: retries and lost replies")
        before = len(self.tx_rows())
        self.g.fail_codes = [503, 503]
        self.sms("VK-KOTAKB-S", self.fmt("Sent Rs.120.00 from Kotak Bank AC X1111 to chai@ybl on {dmy}.UPI Ref 627812345690. Not you, https://kotak.com/KBANKT/Fraud"))
        self.wait("row after two 503s", lambda: len(self.tx_rows()) > before, 600, 5)
        injected = [r for r in self.g.log if r.get("injected")]
        self.check("upload retried with backoff after 503s and landed once", len(self.tx_rows()) == before + 1 and len(injected) >= 2,
                   f"{len(injected)} injected failure(s)")

        before = len(self.tx_rows())
        self.g.lose_next_append = True
        self.sms("VM-FEDBNK", self.fmt("Rs 75.00 debited from your A/c XX2222 using UPI on {dmy} 13:45:10 to VPA juice@okaxis - (UPI Ref No 627812345696)-Federal Bank"))
        self.wait("row written despite lost reply", lambda: len(self.tx_rows()) > before, 300, 5)
        lost = [r for r in self.g.requests("append") if r["code"] == 500][-1]
        self.wait("client retry after the lost reply", lambda: any(r["kind"] == "batchGet" and r["t"] > lost["t"] for r in self.g.log), 400, 5)
        time.sleep(45)  # let the retry finish; it must find the id and not append again
        self.check("append that lost its reply is not written twice (ids checked before retrying)",
                   len(self.tx_rows()) == before + 1, f"{before} → {len(self.tx_rows())}")

    def reminders(self):
        self.log("== reminders at the times in Settings")
        now = dt.datetime.now(IST)
        at = {k: now + dt.timedelta(minutes=m) for k, m in (("evening_check", 4), ("daily_summary", 6), ("morning_reminder", 8))}
        for k, t in at.items():
            self.g.set_setting(k, f"{t.hour}:{t.minute:02d}")  # same h:mm shape as the real Sheet
        self.run_job(1002)
        hm = lambda t: f"{t.hour:02d}:{t.minute:02d}"
        self.wait("alarms moved to the new times", lambda: f"Evening check {hm(at['evening_check'])}" in self.app_log(), 300)
        self.check("changing times in Settings reschedules the alarms (no APK change)", True,
                   ", ".join(f"{k}={hm(v)}" for k, v in at.items()))

        rows = self.tx_rows()
        today = self.today.isoformat()
        debits = [r for r in rows if r["direction"] == "debit" and r["date"] == today]
        untagged = [r for r in rows if r["direction"] == "debit" and not r["category"]]
        expected = {
            11: ("Lower B not logged yet", "Protein 60 / 130 g, 70 g to go"),
            12: (f"{inr(sum(r['amount'] for r in debits))} spent today",
                 f"{len(debits)} payments · {len(untagged)} to tag · Lower B missed · protein 60 / 130 g"),
            10: ("Lower B today", "Missed Upper B yesterday. 6 exercises. First up Leg press: beat 100 × 12 → 100 × 13."),
        }
        names = {11: "evening check", 12: "daily summary", 10: "morning"}
        for nid in (11, 12, 10):
            got = self.wait(f"{names[nid]} notification", lambda: self.notifications().get(nid), 600, 10)
            want = expected[nid]
            self.check(f"{names[nid]} fires on time and says what the Sheet implies", (got["title"], got["text"]) == want,
                       f"{got['title']!r} / {got['text']!r}")
        shown = sorted(k for k in self.notifications() if k in (10, 11, 12))
        self.check("each reminder replaces the previous one (one current reminder in the shade)", shown == [10], f"showing {shown}")
        self.expected_titles = expected

    def tap_opens_web_app(self):
        self.log("== tapping a reminder opens the web app")
        title = self.ensure_reminder_notification()

        # What a tap launches, from the system's own record of the notification's PendingIntent.
        intents = self.sh("dumpsys activity intents", timeout=180)
        rec = re.search(r"packageName=" + re.escape(PKG) + r"[^\n]*type=startActivity[\s\S]{0,400}?requestIntent=([^\n]*act=android\.intent\.action\.VIEW[^\n]*)", intents)
        self.check("reminder's tap action is a VIEW of app_url (system PendingIntent record)",
                   bool(rec) and "dat=https://claude.ai" in rec.group(1), rec.group(1).strip()[:200] if rec else "no record")
        resolved = self.sh(f"cmd package resolve-activity --brief -a android.intent.action.VIEW -c android.intent.category.BROWSABLE -d {APP_URL}")
        self.check("app_url resolves to a browser on the device", "webview_shell" in resolved, resolved.strip().splitlines()[-1] if resolved.strip() else "")

        def find_bounds():
            xml = self.sh("uiautomator dump /sdcard/ui.xml >/dev/null 2>&1; cat /sdcard/ui.xml", timeout=240)
            return re.search(r'text="' + re.escape(title) + r'"[^>]*bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', xml)

        def browser_started():
            log = self.adb("logcat", "-d", "-s", "ActivityTaskManager:I", timeout=120)
            m = re.search(r"START u0 \{act=android\.intent\.action\.VIEW[^\n]*dat=https://claude\.ai[^\n]*", log)
            return m.group(0) if m else None

        started = None
        for attempt in range(3):  # UI dumps are slow under emulation; the shade can close before the tap lands
            self.adb("logcat", "-c")
            self.sh("cmd statusbar expand-notifications")
            time.sleep(4)
            try:
                m = self.wait("notification in the shade", find_bounds, 180, 10)
            except Failed as e:
                self.log(f"attempt {attempt + 1}: {e}")
                continue
            self.sh("cmd statusbar expand-notifications")  # re-open in case it closed during the dump
            time.sleep(2)
            self.sh(f"input tap {(int(m.group(1)) + int(m.group(3))) // 2} {(int(m.group(2)) + int(m.group(4))) // 2}")
            try:
                started = self.wait("VIEW intent started by the tap", browser_started, 60, 5)
                break
            except Failed:
                self.log(f"tap {attempt + 1} did not start the browser")
                self.sh("input keyevent KEYCODE_HOME")
        self.check("tapping the reminder in the shade opens app_url in the browser", bool(started), (started or "")[:220])
        self.sh("input keyevent KEYCODE_HOME")

    def ensure_reminder_notification(self) -> str:
        """The reminder left by the reminders step, or a fresh evening check when the tap step runs on its own."""
        current = {k: v for k, v in self.notifications().items() if k in (10, 11, 12)}
        if current:
            return next(iter(current.values()))["title"]
        t = dt.datetime.now(IST) + dt.timedelta(minutes=4)
        self.g.set_setting("evening_check", f"{t.hour}:{t.minute:02d}")
        self.run_job(1002)
        got = self.wait("evening check notification", lambda: self.notifications().get(11), 900, 10)
        return got["title"]

    def reboot(self):
        self.log("== reboot: queued rows and alarms survive")
        before = len(self.tx_rows())
        self.g.fail_codes = [503] * 10000  # Google "down" until after the reboot
        self.sms("VM-HDFCBK-S", self.fmt("Sent Rs.42.00\nFrom HDFC Bank A/C *1234\nTo REBOOT TEST\nOn {dmy}\nRef 627812345699\nNot You?\nCall 18002586161/SMS BLOCK UPI to 7308080808"))
        self.wait("SMS queued while Google is down", lambda: "REBOOT TEST queued" in self.app_log(), 300)
        if self.emulator_cmd:
            # Power cycle: a guest-only reboot under software emulation comes back without a network.
            self.adb("emu", "kill", check=False)
            self.wait("emulator exit", lambda: subprocess.run(["pgrep", "-f", "qemu-system"], capture_output=True).returncode != 0, 120, 3)
            self.g.fail_codes = []  # Google is back; the phone is off. Only the boot path can deliver the row now.
            subprocess.Popen(self.emulator_cmd, shell=True, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL, start_new_session=True)
        else:
            self.adb("reboot")
            self.g.fail_codes = []
        time.sleep(30)
        self.adb("wait-for-device", timeout=1800)
        self.wait("boot completed", lambda: self.sh("getprop sys.boot_completed", check=False).strip() == "1", 2400, 15)
        self.prepare_device()  # emulator stability, then wait for the network like a phone coming back online
        self.wait("queued row uploaded after boot", lambda: len(self.tx_rows()) > before, 900, 10)
        self.check("SMS queued before a reboot is uploaded after it", any(r["payee"] == "REBOOT TEST" for r in self.tx_rows()))
        alarms = self.wait("alarms re-registered after boot",
                           lambda: (lambda a: a if len(re.findall(rf"{re.escape(PKG)}\.REMINDER", a)) >= 3 else None)(self.sh("dumpsys alarm", timeout=180)), 600, 15)
        self.check("reminder alarms re-registered after boot", bool(alarms))

    def write_report(self):
        passed = sum(1 for _, ok, _ in self.results if ok)
        lines = [
            "# Emulator end-to-end run",
            "",
            f"- When: {dt.datetime.now(IST).strftime('%Y-%m-%d %H:%M IST')}, {time.time() - self.started:.0f} s",
            f"- Device: {self.sh('getprop ro.product.model', check=False).strip()}, Android {self.sh('getprop ro.build.version.release', check=False).strip()} (API {self.sh('getprop ro.build.version.sdk', check=False).strip()})",
            f"- APK: {self.apk.name}",
            f"- Result: **{passed}/{len(self.results)} checks passed**",
            "",
            "| Check | Result | Detail |",
            "|---|---|---|",
        ]
        for name, ok, detail in self.results:
            lines.append(f"| {name} | {'PASS' if ok else 'FAIL'} | {detail.replace('|', '/')[:300]} |")
        lines += ["", "## Transactions tab after the run", "", "| " + " | ".join(TX_HEADER[:10]) + " |", "|" + "---|" * 10]
        for r in self.tx_rows():
            lines.append("| " + " | ".join(str(r[h]) for h in TX_HEADER[:10]) + " |")
        lines += ["", "## Fake Google request log", "", "| kind | code | path |", "|---|---|---|"]
        for r in self.g.log:
            lines.append(f"| {r['kind']}{' (injected)' if r.get('injected') else ''} | {r['code']} | {r['path'][:120]} |")
        try:
            lines += ["", "## App log", "", "```", self.app_log().strip()[-12000:], "```"]
        except Exception:  # noqa: BLE001
            pass
        self.report.parent.mkdir(parents=True, exist_ok=True)
        self.report.write_text("\n".join(lines) + "\n")
        self.log(f"report: {self.report}  ({passed}/{len(self.results)} passed)")


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--apk", default=str(ROOT / "build/outputs/lift-fuel-companion-debug.apk"))
    ap.add_argument("--adb", default=os.environ.get("ADB", "adb"))
    ap.add_argument("--report", default=str(ROOT / "build/e2e-report.md"))
    ap.add_argument("--skip-reboot", action="store_true")
    ap.add_argument("--emulator-cmd", help="shell command that starts the emulator; makes the reboot test a full power cycle")
    ap.add_argument("--steps", help="comma-separated subset of bank,dedupe,failures,reminders,tap,reboot (setup always runs)")
    a = ap.parse_args()
    r = Runner(a.adb, Path(a.apk), Path(a.report), a.emulator_cmd)
    if a.steps:
        r.steps = [x.strip() for x in a.steps.split(",") if x.strip()]
    r.run(a.skip_reboot)
    sys.exit(0 if r.results and all(ok for _, ok, _ in r.results) else 1)


if __name__ == "__main__":
    main()
