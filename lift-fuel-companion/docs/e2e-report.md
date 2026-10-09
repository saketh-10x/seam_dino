# Emulator end-to-end run

- When: 2026-10-09 12:55 IST, 2713 s
- Device: Android SDK built for x86_64, Android 16 (API 36)
- APK: lift-fuel-companion-debug.apk
- Result: **37/37 checks passed**

| Check | Result | Detail |
|---|---|---|
| token: signed JWT accepted by verifier (signature, iss, aud, scope, exp) | PASS | 1 exchange(s) |
| reminder times read from Settings (morning 8:32, evening 19:30, summary 21:00) | PASS |  |
| dropped key imported and deleted from shared storage | PASS |  |
| three exact reminder alarms registered | PASS | 3 found |
| exactly one row per real transaction; OTP, request, failed, promo, personal and merchant SMS skipped | PASS | 6 rows |
| row SWIGGY: amount/direction/account/category/ref | PASS | got (250, 'debit', 'HDFC ••1234', 'Food', '627812345678') |
| row SWIGGY: date/time is the SMS time in IST | PASS | 2026-10-09 12:12 |
| row SWIGGY: id, source, note, created_at | PASS | sms-b367a8939e748f58 2026-10-09T12:12:35+05:30 |
| row ZEPTO MARKETPLACE: amount/direction/account/category/ref | PASS | got (1499, 'debit', 'ICICI ••123', '', '627812345681') |
| row ZEPTO MARKETPLACE: date/time is the SMS time in IST | PASS | 2026-10-09 12:12 |
| row ZEPTO MARKETPLACE: id, source, note, created_at | PASS | sms-94921425d24df975 2026-10-09T12:12:40+05:30 |
| row ZOMATO: amount/direction/account/category/ref | PASS | got (1250.5, 'debit', 'HDFC Card ••5678', '', '') |
| row ZOMATO: date/time is the SMS time in IST | PASS | 2026-10-09 12:12 |
| row ZOMATO: id, source, note, created_at | PASS | sms-b21f4ec08a4f51a9 2026-10-09T12:12:45+05:30 |
| row RAHUL KUMAR: amount/direction/account/category/ref | PASS | got (500, 'credit', 'Axis ••4321', '', '627812345687') |
| row RAHUL KUMAR: date/time is the SMS time in IST | PASS | 2026-10-09 12:12 |
| row RAHUL KUMAR: id, source, note, created_at | PASS | sms-6ae2c6fc4bb3e7bd 2026-10-09T12:12:49+05:30 |
| row CHAI POINT: amount/direction/account/category/ref | PASS | got (80, 'debit', 'SBI ••9876', '', '627812345683') |
| row CHAI POINT: date/time is the SMS time in IST | PASS | 2026-10-09 12:12 |
| row CHAI POINT: id, source, note, created_at | PASS | sms-74cf5455785a36e8 2026-10-09T12:12:56+05:30 |
| row ORIGIN TECH PVT LTD: amount/direction/account/category/ref | PASS | got (85000, 'credit', 'HDFC ••1234', '', '') |
| row ORIGIN TECH PVT LTD: date/time is the SMS time in IST | PASS | 2026-10-09 12:12 |
| row ORIGIN TECH PVT LTD: id, source, note, created_at | PASS | sms-67a302fe7717661b 2026-10-09T12:13:01+05:30 |
| rows written with valueInputOption=RAW, insertDataOption=INSERT_ROWS | PASS | 5 append call(s) |
| same SMS twice, a second SMS for the same payment, and an inbox rescan add no rows | PASS | 6 → 6 |
| upload retried with backoff after 503s and landed once | PASS | 2 injected failure(s) |
| append that lost its reply is not written twice (ids checked before retrying) | PASS | 7 → 8 |
| changing times in Settings reschedules the alarms (no APK change) | PASS | evening_check=12:21, daily_summary=12:23, morning_reminder=12:25 |
| evening check fires on time and says what the Sheet implies | PASS | 'Lower B not logged yet' / 'Protein 60 / 130 g, 70 g to go' |
| daily summary fires on time and says what the Sheet implies | PASS | '₹3,275 spent today' / '6 payments · 5 to tag · Lower B missed · protein 60 / 130 g' |
| morning fires on time and says what the Sheet implies | PASS | 'Lower B today' / 'Missed Upper B yesterday. 6 exercises. First up Leg press: beat 100 × 12 → 100 × 13.' |
| each reminder replaces the previous one (one current reminder in the shade) | PASS | showing [10] |
| reminder's tap action is a VIEW of app_url (system PendingIntent record) | PASS | act=android.intent.action.VIEW cat=[android.intent.category.BROWSABLE] dat=https://claude.ai/artifact/Y9SZw2E74R1J2vzZ4vusTw flg=0x10000000 xflg=0x4 |
| app_url resolves to a browser on the device | PASS | org.chromium.webview_shell/.WebViewBrowserActivity |
| tapping the reminder in the shade opens app_url in the browser | PASS | START u0 {act=android.intent.action.VIEW cat=[android.intent.category.BROWSABLE] dat=https://claude.ai/... flg=0x10000000 xflg=0x4 cmp=org.chromium.webview_shell/.WebViewBrowserActivity} with LAUNCH_MULTIPLE from uid 101 |
| SMS queued before a reboot is uploaded after it | PASS |  |
| reminder alarms re-registered after boot | PASS |  |

## Transactions tab after the run

| id | date | time | payee | amount | direction | account | category | ref | source |
|---|---|---|---|---|---|---|---|---|---|
| sms-b367a8939e748f58 | 2026-10-09 | 12:12 | SWIGGY | 250 | debit | HDFC ••1234 | Food | 627812345678 | sms |
| sms-94921425d24df975 | 2026-10-09 | 12:12 | ZEPTO MARKETPLACE | 1499 | debit | ICICI ••123 |  | 627812345681 | sms |
| sms-b21f4ec08a4f51a9 | 2026-10-09 | 12:12 | ZOMATO | 1250.5 | debit | HDFC Card ••5678 |  |  | sms |
| sms-6ae2c6fc4bb3e7bd | 2026-10-09 | 12:12 | RAHUL KUMAR | 500 | credit | Axis ••4321 |  | 627812345687 | sms |
| sms-74cf5455785a36e8 | 2026-10-09 | 12:12 | CHAI POINT | 80 | debit | SBI ••9876 |  | 627812345683 | sms |
| sms-67a302fe7717661b | 2026-10-09 | 12:12 | ORIGIN TECH PVT LTD | 85000 | credit | HDFC ••1234 |  |  | sms |
| sms-6f53ebf3307c768c | 2026-10-09 | 12:14 | chai@ybl | 120 | debit | Kotak ••1111 |  | 627812345690 | sms |
| sms-1e1f1b49bb3e40bd | 2026-10-09 | 12:15 | juice@okaxis | 75 | debit | Federal ••2222 |  | 627812345696 | sms |
| sms-608925a3a77eaac7 | 2026-10-09 | 12:25 | REBOOT TEST | 42 | debit | HDFC ••1234 |  | 627812345699 | sms |

## Fake Google request log

| kind | code | path |
|---|---|---|
| token | 200 | /token |
| batchGet | 200 | /v4/spreadsheets/16Qghy0GqK3M2cZG22grF3FN9IN_-_R2NeKPRRXmCAvg/values:batchGet?majorDimension=ROWS&valueRenderOption=FORM |
| batchGet | 200 | /v4/spreadsheets/16Qghy0GqK3M2cZG22grF3FN9IN_-_R2NeKPRRXmCAvg/values:batchGet?majorDimension=ROWS&valueRenderOption=FORM |
| batchGet | 200 | /v4/spreadsheets/16Qghy0GqK3M2cZG22grF3FN9IN_-_R2NeKPRRXmCAvg/values:batchGet?majorDimension=ROWS&valueRenderOption=FORM |
| append | 200 | /v4/spreadsheets/16Qghy0GqK3M2cZG22grF3FN9IN_-_R2NeKPRRXmCAvg/values/Transactions%21A1:append?valueInputOption=RAW&inser |
| batchGet | 200 | /v4/spreadsheets/16Qghy0GqK3M2cZG22grF3FN9IN_-_R2NeKPRRXmCAvg/values:batchGet?majorDimension=ROWS&valueRenderOption=FORM |
| batchGet | 200 | /v4/spreadsheets/16Qghy0GqK3M2cZG22grF3FN9IN_-_R2NeKPRRXmCAvg/values:batchGet?majorDimension=ROWS&valueRenderOption=FORM |
| append | 200 | /v4/spreadsheets/16Qghy0GqK3M2cZG22grF3FN9IN_-_R2NeKPRRXmCAvg/values/Transactions%21A1:append?valueInputOption=RAW&inser |
| batchGet | 200 | /v4/spreadsheets/16Qghy0GqK3M2cZG22grF3FN9IN_-_R2NeKPRRXmCAvg/values:batchGet?majorDimension=ROWS&valueRenderOption=FORM |
| batchGet | 200 | /v4/spreadsheets/16Qghy0GqK3M2cZG22grF3FN9IN_-_R2NeKPRRXmCAvg/values:batchGet?majorDimension=ROWS&valueRenderOption=FORM |
| append | 200 | /v4/spreadsheets/16Qghy0GqK3M2cZG22grF3FN9IN_-_R2NeKPRRXmCAvg/values/Transactions%21A1:append?valueInputOption=RAW&inser |
| batchGet | 200 | /v4/spreadsheets/16Qghy0GqK3M2cZG22grF3FN9IN_-_R2NeKPRRXmCAvg/values:batchGet?majorDimension=ROWS&valueRenderOption=FORM |
| batchGet | 200 | /v4/spreadsheets/16Qghy0GqK3M2cZG22grF3FN9IN_-_R2NeKPRRXmCAvg/values:batchGet?majorDimension=ROWS&valueRenderOption=FORM |
| append | 200 | /v4/spreadsheets/16Qghy0GqK3M2cZG22grF3FN9IN_-_R2NeKPRRXmCAvg/values/Transactions%21A1:append?valueInputOption=RAW&inser |
| batchGet | 200 | /v4/spreadsheets/16Qghy0GqK3M2cZG22grF3FN9IN_-_R2NeKPRRXmCAvg/values:batchGet?majorDimension=ROWS&valueRenderOption=FORM |
| batchGet | 200 | /v4/spreadsheets/16Qghy0GqK3M2cZG22grF3FN9IN_-_R2NeKPRRXmCAvg/values:batchGet?majorDimension=ROWS&valueRenderOption=FORM |
| append | 200 | /v4/spreadsheets/16Qghy0GqK3M2cZG22grF3FN9IN_-_R2NeKPRRXmCAvg/values/Transactions%21A1:append?valueInputOption=RAW&inser |
| batchGet | 200 | /v4/spreadsheets/16Qghy0GqK3M2cZG22grF3FN9IN_-_R2NeKPRRXmCAvg/values:batchGet?majorDimension=ROWS&valueRenderOption=FORM |
| batchGet (injected) | 503 | /v4/spreadsheets/16Qghy0GqK3M2cZG22grF3FN9IN_-_R2NeKPRRXmCAvg/values:batchGet?majorDimension=ROWS&valueRenderOption=FORM |
| batchGet (injected) | 503 | /v4/spreadsheets/16Qghy0GqK3M2cZG22grF3FN9IN_-_R2NeKPRRXmCAvg/values:batchGet?majorDimension=ROWS&valueRenderOption=FORM |
| batchGet | 200 | /v4/spreadsheets/16Qghy0GqK3M2cZG22grF3FN9IN_-_R2NeKPRRXmCAvg/values:batchGet?majorDimension=ROWS&valueRenderOption=FORM |
| batchGet | 200 | /v4/spreadsheets/16Qghy0GqK3M2cZG22grF3FN9IN_-_R2NeKPRRXmCAvg/values:batchGet?majorDimension=ROWS&valueRenderOption=FORM |
| append | 200 | /v4/spreadsheets/16Qghy0GqK3M2cZG22grF3FN9IN_-_R2NeKPRRXmCAvg/values/Transactions%21A1:append?valueInputOption=RAW&inser |
| batchGet | 200 | /v4/spreadsheets/16Qghy0GqK3M2cZG22grF3FN9IN_-_R2NeKPRRXmCAvg/values:batchGet?majorDimension=ROWS&valueRenderOption=FORM |
| batchGet | 200 | /v4/spreadsheets/16Qghy0GqK3M2cZG22grF3FN9IN_-_R2NeKPRRXmCAvg/values:batchGet?majorDimension=ROWS&valueRenderOption=FORM |
| append | 500 | /v4/spreadsheets/16Qghy0GqK3M2cZG22grF3FN9IN_-_R2NeKPRRXmCAvg/values/Transactions%21A1:append?valueInputOption=RAW&inser |
| batchGet | 200 | /v4/spreadsheets/16Qghy0GqK3M2cZG22grF3FN9IN_-_R2NeKPRRXmCAvg/values:batchGet?majorDimension=ROWS&valueRenderOption=FORM |
| batchGet | 200 | /v4/spreadsheets/16Qghy0GqK3M2cZG22grF3FN9IN_-_R2NeKPRRXmCAvg/values:batchGet?majorDimension=ROWS&valueRenderOption=FORM |
| batchGet | 200 | /v4/spreadsheets/16Qghy0GqK3M2cZG22grF3FN9IN_-_R2NeKPRRXmCAvg/values:batchGet?majorDimension=ROWS&valueRenderOption=FORM |
| batchGet | 200 | /v4/spreadsheets/16Qghy0GqK3M2cZG22grF3FN9IN_-_R2NeKPRRXmCAvg/values:batchGet?majorDimension=ROWS&valueRenderOption=FORM |
| batchGet | 200 | /v4/spreadsheets/16Qghy0GqK3M2cZG22grF3FN9IN_-_R2NeKPRRXmCAvg/values:batchGet?majorDimension=ROWS&valueRenderOption=FORM |
| batchGet | 200 | /v4/spreadsheets/16Qghy0GqK3M2cZG22grF3FN9IN_-_R2NeKPRRXmCAvg/values:batchGet?majorDimension=ROWS&valueRenderOption=FORM |
| batchGet (injected) | 503 | /v4/spreadsheets/16Qghy0GqK3M2cZG22grF3FN9IN_-_R2NeKPRRXmCAvg/values:batchGet?majorDimension=ROWS&valueRenderOption=FORM |
| token | 200 | /token |
| batchGet | 200 | /v4/spreadsheets/16Qghy0GqK3M2cZG22grF3FN9IN_-_R2NeKPRRXmCAvg/values:batchGet?majorDimension=ROWS&valueRenderOption=FORM |
| batchGet | 200 | /v4/spreadsheets/16Qghy0GqK3M2cZG22grF3FN9IN_-_R2NeKPRRXmCAvg/values:batchGet?majorDimension=ROWS&valueRenderOption=FORM |
| append | 200 | /v4/spreadsheets/16Qghy0GqK3M2cZG22grF3FN9IN_-_R2NeKPRRXmCAvg/values/Transactions%21A1:append?valueInputOption=RAW&inser |
| batchGet | 200 | /v4/spreadsheets/16Qghy0GqK3M2cZG22grF3FN9IN_-_R2NeKPRRXmCAvg/values:batchGet?majorDimension=ROWS&valueRenderOption=FORM |

## App log

```
--------- beginning of main
10-09 07:25:05.736  5931  5931 I LiftFuel: system event android.intent.action.BOOT_COMPLETED: rescheduling
10-09 07:25:08.969  5931  5931 I LiftFuel: alarms set: Morning 12:25 (next Sat 12:25);Evening check 12:21 (next Sat 12:21);Daily summary 12:23 (next Sat 12:23);Timezone Asia/Kolkata
10-09 07:25:27.451  5931  5965 I LiftFuel: Added 1 row to the Sheet (Transactions!A10:L10)
10-09 07:25:34.640  5931  5965 I LiftFuel: sync job 1001: Added 1 row
```
