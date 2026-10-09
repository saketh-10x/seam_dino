import com.saketh.liftfuel.core.Http
import com.saketh.liftfuel.core.HttpRequest
import com.saketh.liftfuel.core.HttpResponse
import com.saketh.liftfuel.core.Json
import com.saketh.liftfuel.core.Schedule
import com.saketh.liftfuel.core.ServiceAccountKey
import com.saketh.liftfuel.core.SheetSnapshot
import com.saketh.liftfuel.core.SheetsClient
import com.saketh.liftfuel.core.SheetsException
import com.saketh.liftfuel.core.Slot
import com.saketh.liftfuel.core.TokenSource
import com.saketh.liftfuel.core.TxnRows
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.KeyPairGenerator
import java.util.Base64
import kotlin.system.exitProcess

/**
 * Read-only check against real Google, using the same code the phone runs.
 *   with a key:    the key signs in, the Sheet is shared with it, the headers and reminder settings read back
 *   without a key: Google accepts the app's JWT format (expects "account not found") and the API paths exist
 */
private val http = Http { req ->
    val c = URL(req.url).openConnection() as HttpURLConnection
    c.requestMethod = req.method
    c.connectTimeout = 15_000
    c.readTimeout = 30_000
    req.headers.forEach { (k, v) -> c.setRequestProperty(k, v) }
    req.body?.let { b -> c.doOutput = true; c.outputStream.use { it.write(b) } }
    val code = c.responseCode
    HttpResponse(code, ((if (code >= 400) c.errorStream else c.inputStream)?.readBytes() ?: ByteArray(0)).toString(Charsets.UTF_8))
}

fun main(args: Array<String>) {
    val sheetId = args.getOrNull(1) ?: "16Qghy0GqK3M2cZG22grF3FN9IN_-_R2NeKPRRXmCAvg"
    if (args.isEmpty()) formatOnly(sheetId) else withKey(File(args[0]), sheetId)
}

private fun withKey(file: File, sheetId: String) {
    val key = ServiceAccountKey.parse(file.readText())
    println("key: ${key.clientEmail}")
    val sheets = SheetsClient(http, TokenSource(http, key) { System.currentTimeMillis() }, sheetId)
    try {
        val (header, settingsGrid) = sheets.batchGet(listOf("${TxnRows.TAB}!1:1", "Settings!A1:B1000"))
        println("OK   signed in and read the Sheet")
        val h = header.firstOrNull() ?: emptyList()
        val problem = TxnRows.headerProblem(h)
        println(if (problem == null) "OK   Transactions header: ${h.joinToString(", ")}" else "FAIL $problem")
        val settings = SheetSnapshot.parseSettings(settingsGrid)
        val zone = Schedule.zone(settings)
        Slot.values().forEach { println("OK   ${it.label}: ${Schedule.timeFor(it, settings) ?: "off"} ($zone)") }
        println("OK   app_url: ${settings["app_url"] ?: "(not set, the app uses its default)"}")
        val snap = SheetSnapshot.fromRanges(sheets.batchGet(SheetSnapshot.RANGES))
        println("OK   read ${snap.plan.size} plan rows, ${snap.workouts.size} sets, ${snap.food.size} food rows, ${snap.tx.size} transactions")
        if (problem != null) exitProcess(1)
    } catch (e: SheetsException) {
        println("FAIL ${e.message}")
        exitProcess(1)
    }
}

private fun formatOnly(sheetId: String) {
    val kp = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
    val pem = "-----BEGIN PRIVATE KEY-----\n" + Base64.getMimeEncoder(64, "\n".toByteArray()).encodeToString(kp.private.encoded) + "\n-----END PRIVATE KEY-----\n"
    val key = ServiceAccountKey.parse(
        Json.stringify(
            mapOf(
                "type" to "service_account",
                "private_key_id" to "0123456789abcdef",
                "private_key" to pem,
                "client_email" to "format-check@lift-fuel-check-0000.iam.gserviceaccount.com",
                "token_uri" to ServiceAccountKey.DEFAULT_TOKEN_URI,
            ),
        ),
    )
    var ok = true
    try {
        TokenSource(http, key) { System.currentTimeMillis() }.get()
        println("??   token endpoint accepted a throwaway key")
    } catch (e: SheetsException) {
        val accepted = e.message!!.contains("account not found")
        ok = ok && accepted
        println((if (accepted) "OK   JWT format accepted by Google: " else "FAIL ") + e.message)
    }
    val q = SheetSnapshot.RANGES.joinToString("") { "&ranges=" + TokenSource.enc(it) }
    val get = http.send(HttpRequest("GET", "https://sheets.googleapis.com/v4/spreadsheets/$sheetId/values:batchGet?majorDimension=ROWS&valueRenderOption=FORMATTED_VALUE$q"))
    val append = http.send(
        HttpRequest(
            "POST",
            "https://sheets.googleapis.com/v4/spreadsheets/$sheetId/values/${TokenSource.enc("Transactions!A1")}:append?valueInputOption=RAW&insertDataOption=INSERT_ROWS&includeValuesInResponse=false",
            mapOf("Content-Type" to "application/json"),
            """{"values":[["x"]]}""".toByteArray(),
        ),
    )
    for ((name, r) in listOf("batchGet" to get, "append" to append)) {
        val good = r.code == 401 || r.code == 403
        ok = ok && good
        println((if (good) "OK   " else "FAIL ") + "$name path exists, needs auth (${r.code}): ${TokenSource.errorText(r.body).take(90)}")
    }
    if (!ok) exitProcess(1)
}
