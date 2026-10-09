package com.saketh.liftfuel.core

import java.io.IOException
import java.net.URLEncoder
import java.security.KeyFactory
import java.security.Signature
import java.security.interfaces.RSAPrivateKey
import java.security.spec.PKCS8EncodedKeySpec
import java.util.Base64

data class HttpRequest(val method: String, val url: String, val headers: Map<String, String> = emptyMap(), val body: ByteArray? = null)

data class HttpResponse(val code: Int, val body: String)

/** The only network surface: HttpURLConnection on the phone, a fake in tests. Throws IOException on network failure. */
fun interface Http {
    @Throws(IOException::class)
    fun send(req: HttpRequest): HttpResponse
}

/** [retryable] is true for network trouble, 429 and 5xx; false means fix the setup (key, sharing, sheet id). */
class SheetsException(val code: Int, message: String, val retryable: Boolean) : Exception(message)

/** The fields of a Google service-account JSON key that the app uses. */
data class ServiceAccountKey(
    val clientEmail: String,
    val privateKeyPem: String,
    val privateKeyId: String?,
    val tokenUri: String,
    /** Test-only override for the Sheets API base URL; honoured in debug builds only. */
    val testSheetsBase: String?,
) {
    companion object {
        const val DEFAULT_TOKEN_URI = "https://oauth2.googleapis.com/token"

        fun parse(json: String): ServiceAccountKey {
            val m = try {
                Json.obj(json)
            } catch (e: IllegalArgumentException) {
                throw IllegalArgumentException("Not a JSON key file")
            }
            val type = m.str("type")
            require(type == null || type == "service_account") { "This is a \"$type\" key, not a service account key" }
            val email = m.str("client_email")?.takeIf { it.contains('@') } ?: throw IllegalArgumentException("Key has no client_email")
            val pem = m.str("private_key")?.takeIf { it.contains("PRIVATE KEY") } ?: throw IllegalArgumentException("Key has no private_key")
            return ServiceAccountKey(
                clientEmail = email,
                privateKeyPem = pem,
                privateKeyId = m.str("private_key_id"),
                tokenUri = m.str("token_uri")?.takeIf { it.startsWith("http") } ?: DEFAULT_TOKEN_URI,
                testSheetsBase = m.str("lf_test_sheets_base"),
            )
        }
    }

    fun privateKey(): RSAPrivateKey {
        val b64 = privateKeyPem.replace(Regex("-----[A-Z ]+-----"), "").replace(Regex("\\s"), "")
        val der = Base64.getDecoder().decode(b64)
        return KeyFactory.getInstance("RSA").generatePrivate(PKCS8EncodedKeySpec(der)) as RSAPrivateKey
    }
}

/** RS256 JWT bearer assertion for Google's OAuth token endpoint (RFC 7523). */
object Jwt {
    const val SHEETS_SCOPE = "https://www.googleapis.com/auth/spreadsheets"

    private fun b64(bytes: ByteArray): String = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)

    fun assertion(key: ServiceAccountKey, nowSeconds: Long, scope: String = SHEETS_SCOPE): String {
        val header = LinkedHashMap<String, Any?>().apply {
            put("alg", "RS256"); put("typ", "JWT")
            key.privateKeyId?.let { put("kid", it) }
        }
        val claims = linkedMapOf<String, Any?>(
            "iss" to key.clientEmail,
            "scope" to scope,
            "aud" to key.tokenUri,
            "iat" to nowSeconds,
            "exp" to nowSeconds + 3600,
        )
        val signingInput = b64(Json.stringify(header).toByteArray()) + "." + b64(Json.stringify(claims).toByteArray())
        val sig = Signature.getInstance("SHA256withRSA").run {
            initSign(key.privateKey())
            update(signingInput.toByteArray(Charsets.US_ASCII))
            sign()
        }
        return signingInput + "." + b64(sig)
    }
}

/** Exchanges the JWT for an access token and caches it until shortly before it expires. */
class TokenSource(private val http: Http, private val key: ServiceAccountKey, private val clockMillis: () -> Long) {
    private var token: String? = null
    private var expiresAtMillis = 0L

    @Synchronized
    fun get(forceRefresh: Boolean = false): String {
        val now = clockMillis()
        token?.let { if (!forceRefresh && now < expiresAtMillis - 60_000) return it }
        val form = "grant_type=" + enc("urn:ietf:params:oauth:grant-type:jwt-bearer") + "&assertion=" + enc(Jwt.assertion(key, now / 1000))
        val res = try {
            http.send(HttpRequest("POST", key.tokenUri, mapOf("Content-Type" to "application/x-www-form-urlencoded"), form.toByteArray()))
        } catch (e: IOException) {
            throw SheetsException(-1, "Network: ${e.message ?: e.javaClass.simpleName}", true)
        }
        if (res.code !in 200..299) {
            val retryable = res.code == 429 || res.code >= 500
            throw SheetsException(res.code, "Google sign-in failed (${res.code}): ${errorText(res.body)}", retryable)
        }
        val m = Json.obj(res.body)
        val t = m.str("access_token") ?: throw SheetsException(res.code, "Token response had no access_token", true)
        token = t
        expiresAtMillis = now + ((m.num("expires_in") ?: 3600.0) * 1000).toLong()
        return t
    }

    companion object {
        fun enc(s: String): String = URLEncoder.encode(s, "UTF-8").replace("+", "%20")

        fun errorText(body: String): String = try {
            val m = Json.obj(body)
            (m.objOf("error")?.str("message") ?: m.str("error_description") ?: m.str("error") ?: body).take(300)
        } catch (e: Exception) {
            body.take(300)
        }
    }
}

data class AppendResult(val updatedRange: String, val updatedRows: Int)

/** Sheets API v4: just the two calls the companion needs. */
class SheetsClient(
    private val http: Http,
    private val tokens: TokenSource,
    val spreadsheetId: String,
    private val baseUrl: String = "https://sheets.googleapis.com",
) {
    /** Formatted values for each range, every cell as a string (missing trailing cells are absent). */
    fun batchGet(ranges: List<String>): List<List<List<String>>> {
        val q = ranges.joinToString("") { "&ranges=" + TokenSource.enc(it) }
        val url = "$baseUrl/v4/spreadsheets/${TokenSource.enc(spreadsheetId)}/values:batchGet?majorDimension=ROWS&valueRenderOption=FORMATTED_VALUE$q"
        val m = Json.obj(call("GET", url, null))
        val vrs = m.listOf("valueRanges") ?: emptyList()
        return ranges.indices.map { i ->
            @Suppress("UNCHECKED_CAST")
            val vr = vrs.getOrNull(i) as? Map<String, Any?>
            (vr?.listOf("values") ?: emptyList()).map { row -> (row as? List<*>)?.map { cell -> cellText(cell) } ?: emptyList() }
        }
    }

    /** Appends rows below the table in [range], inserting new rows. RAW keeps refs and times as text. */
    fun append(range: String, rows: List<List<Any?>>): AppendResult {
        val url = "$baseUrl/v4/spreadsheets/${TokenSource.enc(spreadsheetId)}/values/${TokenSource.enc(range)}:append" +
            "?valueInputOption=RAW&insertDataOption=INSERT_ROWS&includeValuesInResponse=false"
        val body = Json.stringify(mapOf("range" to range, "majorDimension" to "ROWS", "values" to rows))
        val m = Json.obj(call("POST", url, body))
        val u = m.objOf("updates")
        return AppendResult(u?.str("updatedRange") ?: "", u?.num("updatedRows")?.toInt() ?: 0)
    }

    private fun call(method: String, url: String, body: String?): String {
        var refreshed = false
        while (true) {
            val headers = mutableMapOf("Authorization" to "Bearer ${tokens.get(forceRefresh = refreshed)}")
            if (body != null) headers["Content-Type"] = "application/json; charset=utf-8"
            val res = try {
                http.send(HttpRequest(method, url, headers, body?.toByteArray(Charsets.UTF_8)))
            } catch (e: IOException) {
                throw SheetsException(-1, "Network: ${e.message ?: e.javaClass.simpleName}", true)
            }
            if (res.code == 401 && !refreshed) {
                refreshed = true
                continue
            }
            if (res.code in 200..299) return res.body
            val retryable = res.code == 429 || res.code >= 500
            val hint = when (res.code) {
                403 -> " Is the Sheet shared with the service account as Editor, and the Sheets API enabled?"
                404 -> " Check the spreadsheet id."
                else -> ""
            }
            throw SheetsException(res.code, "Sheets API ${res.code}: ${TokenSource.errorText(res.body)}$hint", retryable)
        }
    }

    private fun cellText(cell: Any?): String = when (cell) {
        null -> ""
        is String -> cell
        is Double -> if (cell == Math.rint(cell)) cell.toLong().toString() else cell.toString()
        else -> cell.toString()
    }
}
