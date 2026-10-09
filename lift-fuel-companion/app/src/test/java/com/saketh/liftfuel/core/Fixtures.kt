package com.saketh.liftfuel.core

/** Sheet fixtures. The Plan and Settings rows are copied from the real "Lift and Fuel" sheet. */
object Fixtures {
    val SETTINGS: List<List<String>> = listOf(
        listOf("key", "value"),
        listOf("protein_target_g", "130"),
        listOf("everyday_budget_inr", ""),
        listOf("morning_reminder", "8:32"),
        listOf("evening_check", "19:30"),
        listOf("daily_summary", "21:00"),
        listOf("timezone", "Asia/Kolkata"),
        listOf("app_url", "https://claude.ai/artifact/Y9SZw2E74R1J2vzZ4vusTw"),
        listOf("deload_every_weeks", "6"),
        listOf("plan_start_date", "2026-10-05"),
        listOf("categories", "Food|Groceries|Split with friends|Family|Rent & bills|Travel|Shopping|Subscriptions|Health|EMI & loans|Card bill|Salary|Not my spending|Other"),
    )

    val PLAN: List<List<String>> = listOf(
        listOf("dow", "session", "order", "exercise", "sets", "rep_low", "rep_high", "step_kg", "rest_s", "video_query"),
        listOf("1", "Upper A", "1", "Bench / Smith press", "3", "6", "10", "2.5", "150", "bench press form"),
        listOf("1", "Upper A", "2", "Lat pulldown", "3", "8", "12", "2.5", "120", "lat pulldown form"),
        listOf("1", "Upper A", "3", "Seated DB shoulder press", "2", "8", "12", "2", "120", "seated dumbbell shoulder press form"),
        listOf("1", "Upper A", "4", "Seated cable row", "3", "8", "12", "2.5", "120", "seated cable row form"),
        listOf("1", "Upper A", "5", "Cable fly", "2", "12", "15", "2.5", "75", "cable chest fly form"),
        listOf("1", "Upper A", "6", "Lateral raise", "3", "12", "20", "1", "60", "dumbbell lateral raise form"),
        listOf("1", "Upper A", "7", "EZ-bar curl", "3", "8", "12", "2.5", "75", "ez bar curl form"),
        listOf("1", "Upper A", "8", "Cable pushdown", "3", "10", "15", "2.5", "75", "cable triceps pushdown form"),
        listOf("2", "Lower A", "1", "Hack squat", "3", "6", "10", "5", "180", "hack squat form"),
        listOf("2", "Lower A", "2", "Romanian deadlift", "3", "8", "10", "5", "150", "romanian deadlift form"),
        listOf("2", "Lower A", "3", "Seated leg curl", "3", "10", "15", "5", "90", "seated leg curl form"),
        listOf("2", "Lower A", "4", "Leg extension", "2", "12", "15", "5", "75", "leg extension form"),
        listOf("2", "Lower A", "5", "Standing calf raise", "3", "10", "15", "5", "60", "standing calf raise form"),
        listOf("2", "Lower A", "6", "Cable crunch", "3", "10", "15", "2.5", "60", "cable crunch form"),
        listOf("4", "Upper B", "1", "Incline DB press", "3", "8", "12", "2", "120", "incline dumbbell press form"),
        listOf("4", "Upper B", "2", "Chest-supported row", "3", "8", "12", "2.5", "105", "chest supported row form"),
        listOf("4", "Upper B", "3", "Machine chest press", "2", "10", "12", "5", "90", "machine chest press form"),
        listOf("4", "Upper B", "4", "Neutral-grip pulldown", "2", "10", "12", "2.5", "90", "neutral grip lat pulldown form"),
        listOf("4", "Upper B", "5", "Lateral raise", "3", "12", "20", "1", "60", "dumbbell lateral raise form"),
        listOf("4", "Upper B", "6", "Face pull", "2", "12", "15", "2.5", "60", "cable face pull form"),
        listOf("4", "Upper B", "7", "Incline DB curl", "2", "10", "15", "1", "60", "incline dumbbell curl form"),
        listOf("4", "Upper B", "8", "Overhead triceps extension", "2", "10", "15", "2.5", "60", "overhead cable triceps extension form"),
        listOf("5", "Lower B", "1", "Leg press", "3", "10", "15", "5", "150", "leg press form"),
        listOf("5", "Lower B", "2", "Bulgarian split squat", "2", "8", "12", "2", "120", "bulgarian split squat form"),
        listOf("5", "Lower B", "3", "Lying leg curl", "3", "10", "15", "5", "90", "lying leg curl form"),
        listOf("5", "Lower B", "4", "Hip thrust", "2", "10", "15", "5", "90", "hip thrust form"),
        listOf("5", "Lower B", "5", "Seated calf raise", "3", "12", "20", "5", "60", "seated calf raise form"),
        listOf("5", "Lower B", "6", "Hanging knee raise", "3", "10", "15", "0", "60", "hanging knee raise form"),
    )

    val WORKOUTS_HEADER = listOf("date", "session", "exercise", "set", "kg", "reps", "done", "updated_at")
    val FOOD_HEADER = listOf("date", "item", "kind", "qty", "protein_each_g", "protein_total_g", "updated_at")
    val TX_HEADER = listOf("id", "date", "time", "payee", "amount", "direction", "account", "category", "ref", "source", "note", "created_at")

    fun workout(date: String, ex: String, set: Int, kg: Double, reps: Int, done: Boolean = true, session: String = "Upper A") =
        listOf(date, session, ex, set.toString(), Fmt.kg(kg), reps.toString(), if (done) "TRUE" else "FALSE", "x")

    fun food(date: String, item: String, qty: Int, each: Int) =
        listOf(date, item, "meal", qty.toString(), each.toString(), (qty * each).toString(), "x")

    fun tx(id: String, date: String, payee: String, amount: Double, dir: String = "debit", category: String = "") =
        listOf(id, date, "12:00", payee, Fmt.kg(amount), dir, "HDFC ••1234", category, "", "sms", "", "x")

    fun snapshot(
        workouts: List<List<String>> = emptyList(),
        food: List<List<String>> = emptyList(),
        tx: List<List<String>> = emptyList(),
        settings: List<List<String>> = SETTINGS,
    ): SheetSnapshot = SheetSnapshot.fromRanges(
        listOf(settings, PLAN, listOf(WORKOUTS_HEADER) + workouts, listOf(FOOD_HEADER) + food, listOf(TX_HEADER) + tx),
    )
}
