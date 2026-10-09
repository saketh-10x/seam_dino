# Lift & Fuel Companion: design and test plan

A small Android app, sideloaded with ADB, that does three things and nothing else:

1. **Bank SMS → Sheet.** Reads bank SMS, turns each real transaction into exactly one row and appends it to the `Transactions` tab.
2. **Reminders.** Fires at the fixed times in the Sheet's `Settings` tab and decides from the Sheet what to say.
3. **Tap → web app.** Tapping a reminder opens `app_url` (the Lift & Fuel artifact).

All the day-to-day screens stay in the web app. The companion has one status/setup screen (permissions, key import, "sync now", "test reminders").

---

## 1. What the Sheet already defines

Spreadsheet `Lift and Fuel` (`16Qghy0GqK3M2cZG22grF3FN9IN_-_R2NeKPRRXmCAvg`, timezone Asia/Calcutta) has tabs `Workouts`, `Food`, `Transactions`, `Plan`, `Settings`.

| Tab | Header (row 1) | Companion use |
|---|---|---|
| Transactions | id, date, time, payee, amount, direction, account, category, ref, source, note, created_at | **append only** |
| Settings | key, value (A:B); presets in D:G | read: reminder times, `app_url`, `timezone`, `protein_target_g`, `everyday_budget_inr`, `rule:<payee>` |
| Plan | dow, session, order, exercise, sets, rep_low, rep_high, step_kg, rest_s, video_query | read (what's planned today) |
| Workouts | date, session, exercise, set, kg, reps, done, updated_at | read (trained today? last best) |
| Food | date, item, kind, qty, protein_each_g, protein_total_g, updated_at | read (protein today) |

`Settings` already holds the companion's schedule: `morning_reminder` 8:32, `evening_check` 19:30, `daily_summary` 21:00, plus `timezone` Asia/Kolkata and `app_url`. The web app's own "add cash" writes the same 12-column row (`id=cash-…`, `source=manual`), treats `direction` as `debit|credit`, treats a blank `category` as "to tag", and applies `rule:<payee>` from Settings. The web app also says "Bank SMS payments land here once the phone companion is running", so the contract is already set. The companion follows it exactly.

## 2. Architecture

```
SMS_RECEIVED ─► SmsReceiver ─┐
Inbox scan (READ_SMS) ───────┴─► Classifier + Parser ─► Outbox (SQLite) ─► SyncJob ─► Sheets values:append
                                                                            │
                                     Settings refresh ◄─ Sheets batchGet ◄──┘──► ReminderScheduler (exact alarms)

Alarm ─► ReminderReceiver ─► Sheets batchGet ─► ReminderComposer ─► Notification ──tap──► app_url
Boot / app update / time or timezone change ─► reschedule alarms + sync
```

* **Pure Kotlin core** (no Android imports, unit-tested on the JVM): SMS classifier and parser, row mapper, Sheet model, reminder composer, schedule maths, service-account JWT auth, Sheets REST client, tiny JSON codec.
* **Android glue:** SMS receiver, inbox scanner, SQLite outbox, JobScheduler sync job, AlarmManager reminders, notifications, one Activity.
* **No third-party libraries** (no AndroidX, WorkManager, Room, OkHttp or Play Services). It uses only platform APIs: JobScheduler, SQLiteOpenHelper, HttpURLConnection and java.security. The APK stays tiny and there are no library updates to chase.

## 3. Google access: service account (decision)

The phone signs a JWT with a service-account key, exchanges it at `oauth2.googleapis.com` for a one-hour token, and calls the Sheets REST API. There's no Play Services dependency, no interactive login, no server code to deploy, and nothing expires.

Setup is one time: create a service account and JSON key in any Google Cloud project, enable the Sheets API, share the Sheet with the service-account email as Editor, and push the key to the phone with `adb`.

Alternatives considered:

* **Apps Script web app.** No Cloud project needed, but it's a second codebase that must be redeployed on every change, and `script.google.com` can't be reached from the build environment, so it can't be tested here.
* **OAuth on device.** Needs Play Services and an OAuth client, and "testing"-mode consent expires every 7 days, which is bad for a background app.

Caveats: a Workspace domain that blocks sharing outside the domain, or a Cloud org that blocks key creation, needs a personal Cloud project. If sharing itself is blocked, the backend interface (two calls: append rows, read ranges) is small enough to add an Apps Script implementation later.

## 4. Sheet contract

* **Writes:** `Transactions` only, append-only, `valueInputOption=RAW` (UPI refs and times stay text, and SMS text can never become a formula), `insertDataOption=INSERT_ROWS`.
* **Columns placed by header name**, so reordered or added columns are safe. If `id`, `date` or `amount` is missing from the header, the app refuses to write and shows a problem notification instead of writing garbage.
* **Row:**
  * `id` = `sms-<16 hex>`
  * `date` = `yyyy-MM-dd` and `time` = `HH:mm` (Settings timezone)
  * `payee`, `amount` (number), `direction` = `debit|credit`
  * `account` such as `HDFC ••1234` or `HDFC Card ••5678`
  * `category` from `rule:<payee>`, otherwise blank (so it shows up "to tag")
  * `ref` (UPI/IMPS/RRN), `source` = `sms`, `note` = the original SMS text (for audit and re-parsing)
  * `created_at` = ISO time with offset
* **Reads:** the same ranges the web app reads, as formatted values.

## 5. SMS → one row per real transaction

1. **Sender:** must be an alphanumeric DLT header (`VM-HDFCBK-S`, `AD-ICICIT`…). Phone numbers are never looked at.
2. **Reject:** OTP/verification codes, offers and loan promos, statement/bill/due reminders, collect and "requested money" messages, failed/declined transactions, future or pre-debit mandate notices ("will be debited"), balance-only alerts.
3. **Accept** only with an amount, a debit/credit verb, and either a known bank header or a masked account/card number.
4. **Extract:**
   * **Amount:** skips balance and limit amounts.
   * **Direction:** the first verb wins (debited/spent/sent/paid/withdrawn/Dr versus credited/received/deposited/refund/reversed/Cr).
   * **Payee:** VPA, name or merchant patterns for HDFC, ICICI, SBI, Axis, Kotak, IDFC, Yes, IndusInd, BoB, PNB, Canara, Federal, Union, AU and card issuers.
   * **Account mask** and **ref**.
5. **Dedupe (three layers):**
   * `id` = hash(sender core + normalised body), so the same SMS seen through the broadcast and the inbox scan is still one row.
   * A `(direction, amount, ref)` key collapses two different SMS about one transaction.
   * Before every append, the ids already in column A are checked, which covers retries with an unknown outcome and reinstalls.

## 6. Reminders (text decided from the Sheet)

The logic mirrors the web app: planned session by weekday from `Plan`, "done" means any done set logged today, protein is the sum of qty × each, and untagged means debits with no category in the last 45 days.

| Slot | Says | Silent when |
|---|---|---|
| `morning_reminder` | Training day: "Upper A today", "8 exercises · first up Bench / Smith press: beat 60 × 8 → 60 × 9" (plus "missed Lower A yesterday"). Rest day: "Rest day", "Walk, stretch, eat your protein (130 g)". | already trained today |
| `evening_check` | Only what is still open: "Upper A not logged yet", "Protein 62 / 130 g, 68 g to go". | nothing left to do |
| `daily_summary` | "₹1,240 spent today", "4 payments · 3 to tag · Upper A done · protein 118 / 130 g" (plus safe-to-spend if a budget is set). | never |

* **Scheduling:** exact alarms (`USE_EXACT_ALARM`, fine for a sideloaded app). The next occurrence is computed in the Settings timezone. Alarms are rescheduled on boot, app update, time or timezone change, and whenever the times in Settings change. So a time is changed by editing Settings, for example through the web app, with no APK change.
* **At fire time:** fetch the Sheet (about 20 s budget). If that fails, use the cached snapshot if it is under 6 h old, otherwise post a generic "tap to open" reminder.
* **Tap:** opens `app_url` with a plain `ACTION_VIEW`, so it lands in the Claude app or the browser.

## 7. Reliability

* The SMS receiver parses immediately, stores the row in the outbox and schedules a sync. JobScheduler waits for a network. Failed uploads retry on the app's own exact alarm (30 s, 1, 2, 5, 10, 20, 30 min, then hourly), because JobScheduler's backoff rides an inexact alarm that Android can hold for many minutes (found in emulator run 2).
* A periodic sync runs every 6 h. It retries uploads, refreshes Settings and reconciles the last 3 days of the inbox (catches anything missed while the app was stopped).
* A problem notification appears if uploads have failed for more than 6 h, the key is missing, the Sheet header is unexpected, or SMS permission is revoked.

## 8. Security and privacy

* Only parsed transaction rows leave the phone (with that SMS's text in `note`). OTPs and personal SMS are never parsed or uploaded.
* The key lives in app-private storage, and `allowBackup=false` keeps the key and SMS-derived data out of backups.
* The SMS receiver requires `BROADCAST_SMS`, so only the system can call it. No other components are exported except the launcher activity.
* HTTPS only. The debug build alone may talk plain HTTP to `10.0.2.2` (the emulator's host) for tests.

## 9. Test plan

1. **Unit tests (JVM):**
   * parser corpus (about 40 real-world bank formats plus negatives)
   * id stability and dedupe
   * header-mapped rows
   * reminder text from fixture Sheets (using the real Plan)
   * time parsing ("8:32", "19:30", "8:32 PM") and next-trigger maths
   * JWT signature verified with the public key
   * Sheets client request shapes
2. **Contract check against real Google:** post the app's JWT assertion to `oauth2.googleapis.com`. Expect `invalid_grant` for an unknown key, which means the format was accepted, rather than `invalid_request`.
3. **Emulator end to end** (Android 16, API 36). The app talks to a local fake Google server that verifies the RS256 JWT, requires Bearer tokens and implements `values:append` and `values:batchGet`. The fake is seeded with the real `Plan` and `Settings`.
   1. Install, grant permissions with `adb`, push a test key, launch.
   2. Inject SMS through the emulator's modem, as raw PDUs with alphanumeric senders, multipart and Unicode `₹`. Rows should appear with the expected fields. OTP, promo, collect and failed messages should produce no rows.
   3. Same SMS twice, plus an inbox reconcile: still one row. `rule:<payee>` should be applied.
   4. Offline: the fake returns 503, rows queue, then on recovery they're appended exactly once.
   5. Set reminder times in the fake Settings to now + N minutes, sync, and let the alarm fire. Notification text should match the fake Sheet for each slot, and the evening check should stay silent when everything is done.
   6. Tap the notification: the browser opens `app_url`.
   7. Reboot: alarms are re-registered and queued rows flush.
4. **On your phone** (about 10 minutes): install, grant, import the key, tap "Test reminders", then pay ₹1 by UPI and check the row lands in the Sheet within a minute.

## 10. Build and delivery

* Standard Gradle project (Kotlin, AGP), plus a GitHub Actions workflow that builds and runs the unit tests on every push.
* `tools/build-apk.sh` builds the same sources with only SDK build-tools (aapt2, kotlinc, d8, apksigner). That's how the APK is built and tested in this sandbox, where Google Maven is unreachable, and it works on any machine with an Android SDK.
