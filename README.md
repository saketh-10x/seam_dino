# Lift & Fuel companion (Android)

A small Android app for Saketh's phone, sideloaded with ADB and never published. It does three things and nothing else:

1. **Bank SMS → Sheet.** Each real bank transaction SMS becomes one row in the `Transactions` tab of the *Lift and Fuel* Google Sheet. OTPs, offers, reminders, collect requests, failed payments and personal SMS are skipped.
2. **Reminders.** At the times in the Sheet's `Settings` tab (`morning_reminder`, `evening_check`, `daily_summary`) it reads the Sheet and decides what to say.
3. **Tap → web app.** Tapping a reminder opens `app_url`, the Lift & Fuel web app, in the Claude app or the browser.

Day-to-day screens stay in the web app. The companion has one status screen for setup and checks. It uses no third-party libraries, so there is nothing to keep up to date. Behaviour you might want to change (times, links, categories) lives in the Sheet, not in the APK.

## Set up once (about 10 minutes)

### 1. Let the phone write to the Sheet

The phone signs in to Google with a *service account*, a robot account with its own key. Only the Sheets you share with it are visible to it.

1. Open the [Google Cloud console](https://console.cloud.google.com/) and create a project, or pick one.
2. **APIs & Services → Library**: enable **Google Sheets API**.
3. **IAM & Admin → Service accounts → Create service account**. Name it `lift-fuel-phone`, grant no roles, then **Done**.
4. Open the account and go to **Keys → Add key → Create new key → JSON**. A `.json` file downloads. Treat it like a password.
5. In the *Lift and Fuel* Sheet, choose **Share** and add the service account's email (`lift-fuel-phone@<project>.iam.gserviceaccount.com`) as **Editor**.

If Google refuses to create the key (an organisation policy) or to share the Sheet with that address (Workspace sharing rules), make the Cloud project with a personal Google account instead.

To check the key before touching the phone, run `tools/check-google.sh lift-fuel-phone.json` (needs a JDK and `kotlinc`). It is read-only and runs the app's own code: the key signs in, the Sheet is shared with it, the `Transactions` header is usable and the reminder times read back.

### 2. Build and install

With Android Studio or the Gradle wrapper (needs JDK 17+ and the Android SDK):

```sh
./gradlew assembleRelease
adb install -r app/build/outputs/apk/release/app-release.apk
```

With only the SDK build-tools and a Kotlin compiler, no Gradle (this is how the tested APK was built):

```sh
ANDROID_HOME=~/Android/Sdk KOTLIN_HOME=~/kotlinc tools/build-apk.sh release
adb install -r build/outputs/lift-fuel-companion-release.apk
```

To be able to install updates from any machine, sign with your own key; see [Signing](#signing).

### 3. On the phone

1. Open **L&F Companion** and tap **Allow SMS and notifications**.
2. Import the key in one of two ways:
   * `adb push lift-fuel-phone.json /sdcard/Android/data/com.saketh.liftfuel/files/service-account.json`, then reopen the app. It imports the key and deletes the file.
   * Or tap **Import service-account key…** and pick the file.
3. Tap **Sync now**: the status should read *Up to date*. Then tap **Send test reminders**: one notification shows what each reminder would say right now, and tapping it opens the web app.
4. Optional: **Import this month's bank SMS** backfills since the 1st. Rows already in the Sheet are skipped.

From then on, a bank SMS normally reaches the Sheet within a minute when the phone is online. Offline or in deep sleep, it waits in a queue and goes out with the next sync.

## What lands in the Sheet

One row per transaction, in the columns the web app already uses:

| Column | Example | Notes |
|---|---|---|
| `id` | `sms-3f9c0a1b2c4d5e6f` | Hash of the SMS; makes re-processing safe |
| `date`, `time` | `2026-10-09`, `13:45` | When the bank sent the SMS, in the Sheet's `timezone` |
| `payee` | `SWIGGY`, `rahul@oksbi` | Merchant, person or UPI id; blank if the SMS names none |
| `amount` | `250` | Number |
| `direction` | `debit` / `credit` | Credits never count as spending in the web app |
| `account` | `HDFC ••1234`, `HDFC Card ••5678` | |
| `category` | `Food` | From `rule:<payee>` in Settings, otherwise blank so it shows up "to tag" |
| `ref` | `627812345678` | UPI / IMPS reference when present |
| `source` | `sms` | The web app's cash entries say `manual` |
| `note` | original SMS text | Lets you, or Claude, see exactly why a row exists |
| `created_at` | `2026-10-09T13:45:07+05:30` | When the phone logged it |

Values are placed by **header name**, so reordering or adding columns in the Sheet is safe. If the `id`, `date` or `amount` header disappears, the app stops writing and shows a "needs a look" notification instead of writing into the wrong columns.

A transaction is logged once even if the SMS is seen twice (by the live receiver and the inbox catch-up), if the bank sends two SMS for one payment (same direction, amount and reference), or if an upload's reply is lost and it retries (ids already in the Sheet are checked first).

## Changing things without a new APK

Everything below lives in the Sheet's `Settings` tab (column A key, column B value), which the web app and Claude already edit:

| Key | Effect |
|---|---|
| `morning_reminder`, `evening_check`, `daily_summary` | Reminder times such as `8:32` or `19:30`. `off` disables one; blank uses the default (8:30, 19:30, 21:00). |
| `timezone` | Zone for reminder times and row dates. Default `Asia/Kolkata`. |
| `app_url` | What tapping a reminder opens. |
| `protein_target_g`, `everyday_budget_inr` | Used in reminder text (target, safe to spend). |
| `rule:<payee>` | Category for new rows from that payee. The web app's "Always use this for …" writes these. |

The phone picks up changes on its next sync: every 6 hours, after each bank SMS, at each reminder, or when you tap **Sync now**.

## What the reminders say

The logic mirrors the web app: today's session by weekday from `Plan`, "done" when any set is ticked today, protein = Σ qty × protein each, "to tag" = debits without a category in the last 45 days.

| Reminder | Example | Stays silent when |
|---|---|---|
| Morning | **Lower B today**: "Missed Upper B yesterday. 6 exercises. First up Leg press: beat 100 × 12 → 100 × 13." On a rest day: **Rest day**: "Walk, stretch, eat your protein: 130 g today." | You already trained today |
| Evening check | **Lower B not logged yet**: "Protein 60 / 130 g, 70 g to go" | Training is done (or it's a rest day) and protein is within 5 g of target |
| Daily summary | **₹3,275 spent today**: "6 payments · 5 to tag · Lower B missed · protein 60 / 130 g" | Never |

Each reminder replaces the previous one, so the shade only ever holds the current one. If the Sheet can't be reached at reminder time, the app uses what it read in the last 6 hours, or else shows a plain "tap to open" reminder. It never stays silent because of an error.

## How it works

```
SMS_RECEIVED ─► SmsReceiver ─┐
Inbox catch-up (every 6 h) ──┴─► BankSmsParser ─► SQLite outbox ─► SyncJobService ─► Sheets API values:append
Exact alarm ─► ReminderReceiver ─► upload queue, Sheets API values:batchGet ─► ReminderComposer ─► notification ─tap─► app_url
Boot, app update, clock or timezone change ─► re-arm alarms and sync
```

* `app/src/main/java/com/saketh/liftfuel/core/` holds the logic in plain Kotlin with no Android imports, so it is unit-tested on the JVM:
  * `BankSms.kt`: classifier and parser
  * `SheetModel.kt`, `Reminders.kt`: the web app's logic, ported, plus schedule maths
  * `TxnRows.kt`: header-mapped rows
  * `Sheets.kt`: service-account JWT, token cache, Sheets REST client
  * `Json.kt`: a small JSON codec
* The rest is Android glue:
  * receivers
  * the JobScheduler job, which waits for a network; failed uploads retry on an exact alarm at 30 s, 1, 2, 5, 10, 20 and 30 minutes, then hourly
  * AlarmManager exact alarms
  * notifications
  * `MainActivity` (the status screen)

## Privacy and security

* Nothing leaves the phone except rows for bank transactions, sent to your own Sheet, with that SMS's text in `note`. OTPs and personal messages are never stored or uploaded. Skipped bank-looking SMS are noted on the status screen with the reason only.
* The key is kept in app-private storage. Backups and device-transfer are disabled for the app (`allowBackup=false` plus exclusion rules), so the key and SMS-derived data don't leave with them.
* Only Android's telephony stack can call the SMS receiver (it requires `BROADCAST_SMS`). The only other exported component is the launcher screen.
* HTTPS only. Debug builds may additionally use plain HTTP to `10.0.2.2`, the emulator's host, for the test fake of Google.
* SMS permissions and `USE_EXACT_ALARM` are fine for a sideloaded app. The Play Store would not accept them.

## When something is off

Open the app. The status screen shows the key, the last sync and its error, the upload queue, the permissions, the next reminder times and recent activity, including skipped SMS and why. A quiet **needs a look** notification appears when uploads fail for a setup reason (key, sharing, Sheet header) or have failed for more than 6 hours.

* **"Restricted setting" when allowing SMS.** Recent Android versions guard SMS access for sideloaded apps. Open **App info → ⋮ → Allow restricted settings**, then tap **Allow SMS and notifications** again.
* **A payment didn't show up.** Check **Recent activity**: a bank SMS is either queued, already logged, or skipped with a reason. A skip that shouldn't have happened means the parser needs that format. The SMS text plus the rules in `core/BankSms.kt` and a new case in `BankSmsParserTest` is all a fix takes.
* **Uploads are slow to retry.** Failed uploads retry at 30 s, 1, 2, 5, 10, 20 and 30 minutes, then hourly, and on every new bank SMS, reminder, 6-hourly sync or **Sync now**. Nothing is dropped while it waits.

## Signing

Create a key once and keep it with your backups:

```sh
keytool -genkeypair -v -keystore ~/lift-fuel.jks -alias liftfuel -keyalg RSA -keysize 2048 -validity 10000
```

Then add `keystore.properties` in the repo root. It is git-ignored.

```properties
storeFile=/home/you/lift-fuel.jks
storePassword=…
keyAlias=liftfuel
keyPassword=…
```

For `tools/build-apk.sh release`, set `KEYSTORE`, `KEYSTORE_PASS`, `KEY_ALIAS` and `KEY_PASS` instead. Without a key, release builds are signed with the machine's debug key, and installing a build from another machine then needs an uninstall first, which clears the app's queue and imported key.

## Development

* **Unit tests** (92: bank SMS corpus, reminders, schedule, rows, JWT, Sheets client): `./gradlew testDebugUnitTest`, or `tools/run-unit-tests.sh` without Gradle.
* **Emulator end to end**: `python3 e2e/run_e2e.py`, plus `e2e/release_smoke.py` for the release build. The last full run passed 37 of 37 checks on Android 16. See [docs/TESTING.md](docs/TESTING.md) for what it covers and the results.
* **CI**: `.github/workflows/android.yml` runs the unit tests and builds both APKs with Gradle on every push. The sandbox this was built in couldn't reach Google's Maven repository, so the tested APKs were built with `tools/build-apk.sh` from the same sources, and the Gradle build is first exercised by CI.
* **Design and plan**: [docs/PLAN.md](docs/PLAN.md).
