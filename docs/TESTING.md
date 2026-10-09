# Testing

Three layers, from fast to real:

| Layer | Command | What is real |
|---|---|---|
| Unit tests (JVM, ~1 s) | `./gradlew testDebugUnitTest` or `tools/run-unit-tests.sh` | All app logic: SMS parsing, dedupe ids, row mapping, reminder text, schedule maths, JWT signing, Sheets request shapes |
| Google contract check | `tools/check-google.sh [key.json]` | Real `oauth2.googleapis.com` and `sheets.googleapis.com`, using the app's own core code |
| Emulator end to end (~25 min) | `python3 e2e/run_e2e.py` | The APK on Android 16, the telephony stack, SMS delivery, JobScheduler, exact alarms, notifications, the browser, a reboot |

## Unit tests (92)

* `BankSmsParserTest`: 60 cases.
  * Real-world-shaped SMS from HDFC (UPI multi-line, card old and new, IMPS, NEFT salary, ATM, card bill, reversal), ICICI, SBI (no currency marker, glued `A/cX1234`), Axis (multi-line UPI, merchant on its own line), Kotak, IDFC, Yes, IndusInd, BoB (`Dr.`/`Cr.`), PNB, Canara, Federal, Union, AU, Amex, SBI Card and OneCard.
  * Messages that must not become rows: OTPs (three phrasings), collect requests, failed and declined payments, pre-debit mandate notices, statements, due reminders, loan promos, balance alerts, personal numbers, merchant confirmations.
  * A "never share your OTP" footer on a real debit still counts.
* `ReminderComposerTest`: morning, evening and summary text from fixture Sheets built on the real `Plan` and `Settings` rows. Covers progression (same weight, +1 rep, or step up when every set topped out), missed-yesterday, rest days, silence rules, safe-to-spend, and Indian digit grouping.
* `ScheduleAndRowsTest`: times as the Sheet shows them (`8:32`, `8:32 PM`, day fractions), `off`, next trigger in IST, header-mapped rows (reordered and extra columns), the JSON codec.
* `SheetsClientTest`:
  * the JWT signature verifies with the public key, with the right claims
  * exact batchGet and append URLs and bodies
  * token reuse, refresh on 401, refresh after an hour
  * retryable versus setup errors
  * key validation

## Google contract check

Run without a key, it shows Google accepts the app's request formats. Last run:

```
OK   JWT format accepted by Google: Google sign-in failed (400): Invalid grant: account not found
OK   batchGet path exists, needs auth (403): Method doesn't allow unregistered callers …
OK   append path exists, needs auth (401): Request is missing required authentication credential …
```

"Account not found" is the answer for a well-formed, correctly signed assertion from an account that doesn't exist. A malformed JWT, wrong audience or bad timestamps get "Invalid JWT …" instead.

Run with your real key (`tools/check-google.sh lift-fuel-phone.json`) before installing on the phone. It confirms read-only that the key signs in, the Sheet is shared with it, the `Transactions` header is usable and the reminder settings read back.

## Emulator end to end

`e2e/run_e2e.py` drives a running emulator through `adb` and writes `build/e2e-report.md`.

**Real:**
* the debug APK, installed fresh
* Android's SMS path: messages are injected through the emulator's modem with `adb emu sms send`, so they arrive like carrier SMS (alphanumeric senders such as `VM-HDFCBK-S`, multi-line text, `₹`, multipart messages)
* `SMS_RECEIVED` delivery
* the default SMS app writing the inbox
* JobScheduler with its network constraint and backoff
* exact alarms, notifications, the notification shade and tap, the browser
* a full reboot

**Stand-in:** Google. `e2e/fake_google.py` runs on the host (the emulator reaches it at `10.0.2.2`) and behaves like the real services in the ways the app depends on:
* it verifies the RS256 JWT (signature, `iss`, `aud`, scope, `iat`/`exp`) against a throwaway service-account key
* it requires the Bearer token and the right spreadsheet id
* it returns formatted values with empty trailing cells trimmed
* it implements `values:append` with `RAW` + `INSERT_ROWS`

It is seeded with the real `Plan` and `Settings`. Weekdays are remapped so "today" is always Lower B and "yesterday" Upper B, which keeps the checks the same on any day. The debug build finds the fake through the test key's `lf_test_sheets_base` field; release builds ignore that field.

Emulator-only preparation (`prepare_device()`):
* `ro.hw_timeout_multiplier=10`, so system processes have time to start under software emulation.
* Captive-portal validation is turned off. The sandbox has no internet, so otherwise Android never marks the network "validated" and JobScheduler holds every network job.
* Error dialogs are hidden.
* The step waits for a validated network.

None of this applies to a phone.

What it checks, in order:

1. **Setup.** Fresh install, permissions, key dropped with `adb push` is imported and deleted, the JWT is exchanged, Settings are read, and three exact alarms are set at the Settings times.
2. **Bank SMS.** 12 SMS: 6 transactions and 6 that must not become rows (OTP, collect request, failed, promo, personal number, merchant confirmation). The result is exactly 6 rows with the right amount, direction, payee, account, category (`rule:SWIGGY` → Food), reference, IST date and time, id, source, note and `created_at`.
3. **Duplicates.** The same SMS again, a second SMS about the same payment, and a forced inbox rescan add no rows.
4. **Failures.** Two injected 503s lead to retries (exact-alarm backoff) and exactly one row. An append that is written but loses its reply leads to a retry that finds the id and does not write again.
5. **Reminders.** New times are written into the fake Settings and the app re-arms its alarms from them. Each reminder fires at its minute with the text the Sheet implies (evening check, daily summary with live totals, morning with missed-yesterday and progression). Each one replaces the previous, so one current reminder is showing.
6. **Tap.** The system's record of the reminder's PendingIntent is a `VIEW` of `app_url`, `app_url` resolves to a browser, and a real tap on the notification in the shade starts the browser with it (read from the system's `START` log line).
7. **Restart.** An SMS queued while Google is down is uploaded after the phone restarts, and the alarms are re-registered. With `--emulator-cmd` this is a full power cycle, otherwise `adb reboot`.

Command used here:

```sh
python3 e2e/run_e2e.py --adb $ANDROID_HOME/platform-tools/adb \
  --emulator-cmd "$ANDROID_HOME/emulator/emulator -avd lf36 -no-window -no-audio -no-boot-anim -accel off -gpu swiftshader_indirect -no-snapshot -memory 3072 -cores 4"
```

The AVD is an Android 16 (API 36) x86_64 image. There is no KVM in this sandbox, so it runs in software emulation (`-accel off`): a cold boot takes about 13 minutes. With KVM, drop `-accel off`.

## What the emulator runs caught

| Run | Finding | Change |
|---|---|---|
| 1 | Sync jobs never ran: with no internet the emulator's network is never "validated", and JobScheduler's network constraint waits for that. | Emulator-only: `prepare_device()` turns off captive-portal validation. On a phone with real internet the constraint is met normally, and the app waits for a working network as intended. |
| 2 | After a 503 the "30 s" JobScheduler backoff did not run for 10+ minutes. Android satisfies job delays with an inexact `*job.delay*` alarm whose delivery window was 13 minutes. This happens on phones too. | Upload retries now use the app's own exact alarm (30 s, 1, 2, 5, 10, 20, 30 min, then hourly) that re-queues the job. Run 3 log: retries landed at +31 s and +62 s, and the row was added once. |
| 3 | The tap check looked for `Intent { act=…`, but `dumpsys` prints `intent={act=…}`. A guest-only `adb reboot` under software emulation came back with no telephony or Wi-Fi, so the queued row (correctly) waited forever for a network. | Test fixes only: a looser intent match, re-tapping when a bundled group only expands, and the reboot test now power-cycles the emulator (`--emulator-cmd`) and waits for the network like a phone coming back online. In that run the app itself handled the boot (`BOOT_COMPLETED` received, alarms re-armed, sync queued). |
| 4 | The tap still missed: under emulation the UI dump takes so long that the shade closed and the tap landed on the app's launcher icon (the START log showed `MainActivity` from the launcher). Separately, after `stop; start` the runner trusted `sys.boot_completed`, which survives a framework restart. | Test fixes only: re-open the shade just before tapping, detect the launch from the `START` log, add a deterministic check of the PendingIntent record, and wait for the restarted `system_server`'s services. |
| 5 | A real UX bug: with three reminders showing, Android bundled them, and tapping the bundle opens the companion, not the web app. A single reminder tapped straight through. | App change: each reminder replaces the previous one and carries an explicit group key, so Android never bundles them. **Send test reminders** posts one combined preview. The test now also checks that only one reminder is showing. |
| – | After a cold boot, `com.android.phone` was killed every minute ("failed to complete startup"), so there was no cellular network. Software emulation is slower than Android 16's process-start timeout. | Emulator-only: `ro.hw_timeout_multiplier=10`, the platform's knob for slow virtual devices, set by `prepare_device()` with a framework restart. The emulator's `-prop` only accepts `qemu.*` names. |

## Results

Latest full run (run 6, Android 16 / API 36): **37 of 37 checks passed in 45 minutes, power-cycle restart included.** See [e2e-report.md](e2e-report.md) for every check, the resulting `Transactions` rows, the fake Google request log and the app log.

Release build smoke test (`e2e/release_smoke.py`, same emulator): **4 of 4 passed**:

```
PASS release build is not debuggable  (pkgFlags=[ HAS_CODE ALLOW_CLEAR_USER_DATA ])
PASS bank SMS received and queued
PASS upload fails as a retryable network error and is scheduled for retry  (sync failed: Network: Cleartext HTTP traffic to 10.0.2.2 not permitted)
PASS nothing reaches the test server: cleartext refused, HTTPS only  (0 request(s))
```

Not covered here: a real Google account. The sandbox has no service-account key for your Sheet and can't reach Google from the emulator. The JWT and API formats were checked against the real endpoints (see the contract check above). The real key and Sheet are covered by `tools/check-google.sh lift-fuel-phone.json` and the 10-minute phone check below.

## Manual check on the phone (10 minutes)

1. `tools/check-google.sh lift-fuel-phone.json` should pass on your laptop.
2. Install, open, tap **Allow SMS and notifications**, and import the key.
3. Tap **Sync now**: the status should read *Up to date*.
4. Tap **Send test reminders**: three notifications. Tap one and the web app opens.
5. Pay ₹1 by UPI: within about a minute there is a new row in `Transactions` and the web app's Money tab shows it to tag.
6. Watch the next scheduled reminder arrive at its Settings time.
