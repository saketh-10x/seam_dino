package com.saketh.liftfuel

object Config {
    const val TAG = "LiftFuel"

    /** The "Lift and Fuel" sheet. Changeable on the status screen. */
    const val DEFAULT_SPREADSHEET_ID = "16Qghy0GqK3M2cZG22grF3FN9IN_-_R2NeKPRRXmCAvg"

    /** Used when the Sheet's Settings has no app_url. */
    const val DEFAULT_APP_URL = "https://claude.ai/artifact/Y9SZw2E74R1J2vzZ4vusTw"

    const val SHEETS_BASE = "https://sheets.googleapis.com"

    const val CHANNEL_REMINDERS = "reminders"
    const val CHANNEL_STATUS = "status"
    const val NOTIFICATION_PROBLEM = 99

    const val JOB_SYNC_NOW = 1001
    const val JOB_SYNC_PERIODIC = 1002

    /** `adb push key.json /sdcard/Android/data/<package>/files/service-account.json` imports a key. */
    const val KEY_DROP_FILE = "service-account.json"

    const val MINUTE = 60_000L
    const val HOUR = 60 * MINUTE
    const val DAY = 24 * HOUR
}
