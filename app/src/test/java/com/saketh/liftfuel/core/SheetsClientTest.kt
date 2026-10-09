package com.saketh.liftfuel.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.IOException
import java.net.URLDecoder
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.Signature
import java.util.Base64

class SheetsClientTest {

    companion object {
        val keyPair: KeyPair = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()

        fun keyJson(tokenUri: String = "https://oauth2.googleapis.com/token"): String {
            val pem = "-----BEGIN PRIVATE KEY-----\n" +
                Base64.getMimeEncoder(64, "\n".toByteArray()).encodeToString(keyPair.private.encoded) +
                "\n-----END PRIVATE KEY-----\n"
            return Json.stringify(
                mapOf(
                    "type" to "service_account",
                    "project_id" to "lift-fuel",
                    "private_key_id" to "kid123",
                    "private_key" to pem,
                    "client_email" to "phone@lift-fuel.iam.gserviceaccount.com",
                    "token_uri" to tokenUri,
                ),
            )
        }
    }

    /** Scripted Google: answers the token endpoint and queued API responses, and records every request. */
    private class FakeGoogle : Http {
        val requests = ArrayList<HttpRequest>()
        val api = ArrayDeque<HttpResponse>()
        var tokens = 0
        var networkDown = false

        override fun send(req: HttpRequest): HttpResponse {
            if (networkDown) throw IOException("unreachable")
            requests += req
            if (req.url.endsWith("/token")) {
                tokens++
                return HttpResponse(200, """{"access_token":"tok$tokens","expires_in":3599,"token_type":"Bearer"}""")
            }
            return api.removeFirstOrNull() ?: HttpResponse(500, "{}")
        }
    }

    private var now = 1_791_500_000_000L
    private fun client(g: FakeGoogle) =
        SheetsClient(g, TokenSource(g, ServiceAccountKey.parse(keyJson()), { now }), "SHEET123")

    @Test fun jwtIsSignedAndHasGoogleClaims() {
        val g = FakeGoogle()
        g.api += HttpResponse(200, """{"valueRanges":[{"range":"Settings!A1:B2","values":[["key","value"]]}]}""")
        client(g).batchGet(listOf("Settings!A1:B2"))

        val form = String(g.requests[0].body!!)
        assertEquals("https://oauth2.googleapis.com/token", g.requests[0].url)
        assertTrue(form.startsWith("grant_type=urn%3Aietf%3Aparams%3Aoauth%3Agrant-type%3Ajwt-bearer&assertion="))
        val jwt = URLDecoder.decode(form.substringAfter("assertion="), "UTF-8")
        val (h, c, s) = jwt.split(".")
        val verifier = Signature.getInstance("SHA256withRSA").apply {
            initVerify(keyPair.public)
            update("$h.$c".toByteArray())
        }
        assertTrue("signature verifies with the public key", verifier.verify(Base64.getUrlDecoder().decode(s)))
        val header = Json.obj(String(Base64.getUrlDecoder().decode(h)))
        val claims = Json.obj(String(Base64.getUrlDecoder().decode(c)))
        assertEquals("RS256", header["alg"])
        assertEquals("kid123", header["kid"])
        assertEquals("phone@lift-fuel.iam.gserviceaccount.com", claims["iss"])
        assertEquals("https://oauth2.googleapis.com/token", claims["aud"])
        assertEquals(Jwt.SHEETS_SCOPE, claims["scope"])
        assertEquals(now / 1000, claims["iat"])
        assertEquals(now / 1000 + 3600, claims["exp"])
    }

    @Test fun batchGetBuildsTheRightUrlAndReadsGrids() {
        val g = FakeGoogle()
        g.api += HttpResponse(
            200,
            """{"spreadsheetId":"SHEET123","valueRanges":[
                {"range":"Settings!A1:B3","majorDimension":"ROWS","values":[["key","value"],["protein_target_g","130"],["morning_reminder","8:32"]]},
                {"range":"Food!A1:Z1","majorDimension":"ROWS"},
                {"range":"Plan!A1:B2","values":[["dow",1.0]]}]}""",
        )
        val grids = client(g).batchGet(listOf("Settings!A1:B3", "Food!A1:Z1", "Plan!A1:B2"))
        val req = g.requests[1]
        assertEquals("GET", req.method)
        assertEquals(
            "https://sheets.googleapis.com/v4/spreadsheets/SHEET123/values:batchGet?majorDimension=ROWS&valueRenderOption=FORMATTED_VALUE" +
                "&ranges=Settings%21A1%3AB3&ranges=Food%21A1%3AZ1&ranges=Plan%21A1%3AB2",
            req.url,
        )
        assertEquals("Bearer tok1", req.headers["Authorization"])
        assertEquals(listOf("morning_reminder", "8:32"), grids[0][2])
        assertEquals(emptyList<List<String>>(), grids[1])
        assertEquals(listOf("dow", "1"), grids[2][0])
    }

    @Test fun appendSendsRawRowsWithNumbersUnquoted() {
        val g = FakeGoogle()
        g.api += HttpResponse(200, """{"updates":{"updatedRange":"Transactions!A2:L3","updatedRows":2}}""")
        val res = client(g).append("Transactions!A1", listOf(listOf("sms-1", "2026-10-09", 250.0, ""), listOf("sms-2", "2026-10-09", 1234.5, "Food")))
        val req = g.requests[1]
        assertEquals("POST", req.method)
        assertEquals(
            "https://sheets.googleapis.com/v4/spreadsheets/SHEET123/values/Transactions%21A1:append?valueInputOption=RAW&insertDataOption=INSERT_ROWS&includeValuesInResponse=false",
            req.url,
        )
        assertEquals(
            """{"range":"Transactions!A1","majorDimension":"ROWS","values":[["sms-1","2026-10-09",250,""],["sms-2","2026-10-09",1234.5,"Food"]]}""",
            String(req.body!!),
        )
        assertEquals(AppendResult("Transactions!A2:L3", 2), res)
    }

    @Test fun tokenIsReusedThenRefreshedOn401() {
        val g = FakeGoogle()
        val c = client(g)
        g.api += HttpResponse(200, """{"valueRanges":[]}""")
        g.api += HttpResponse(200, """{"valueRanges":[]}""")
        c.batchGet(listOf("A")); c.batchGet(listOf("A"))
        assertEquals(1, g.tokens)
        g.api += HttpResponse(401, """{"error":{"message":"expired"}}""")
        g.api += HttpResponse(200, """{"valueRanges":[]}""")
        c.batchGet(listOf("A"))
        assertEquals(2, g.tokens)
        assertEquals("Bearer tok2", g.requests.last().headers["Authorization"])
    }

    @Test fun tokenRefreshesAfterAnHour() {
        val g = FakeGoogle()
        val c = client(g)
        repeat(2) { g.api += HttpResponse(200, """{"valueRanges":[]}""") }
        c.batchGet(listOf("A"))
        now += 3_600_000
        c.batchGet(listOf("A"))
        assertEquals(2, g.tokens)
    }

    @Test fun errorsSayWhetherARetryCanHelp() {
        val g = FakeGoogle()
        val c = client(g)
        g.api += HttpResponse(403, """{"error":{"code":403,"message":"The caller does not have permission","status":"PERMISSION_DENIED"}}""")
        try {
            c.batchGet(listOf("A")); fail()
        } catch (e: SheetsException) {
            assertFalse(e.retryable)
            assertTrue(e.message!!, e.message!!.contains("The caller does not have permission") && e.message!!.contains("shared with the service account"))
        }
        g.api += HttpResponse(503, "Service Unavailable")
        try {
            c.batchGet(listOf("A")); fail()
        } catch (e: SheetsException) {
            assertTrue(e.retryable)
        }
        g.networkDown = true
        try {
            c.batchGet(listOf("A")); fail()
        } catch (e: SheetsException) {
            assertTrue(e.retryable)
            assertEquals(-1, e.code)
        }
    }

    @Test fun keyParsingValidates() {
        val k = ServiceAccountKey.parse(keyJson("https://example.test/token"))
        assertEquals("https://example.test/token", k.tokenUri)
        val noUri = Json.obj(keyJson()).toMutableMap().apply { remove("token_uri") }
        assertEquals(ServiceAccountKey.DEFAULT_TOKEN_URI, ServiceAccountKey.parse(Json.stringify(noUri)).tokenUri)
        for (bad in listOf("not json", """{"type":"authorized_user","client_email":"a@b","private_key":"-----BEGIN PRIVATE KEY-----"}""", """{"client_email":"a@b"}""")) {
            try {
                ServiceAccountKey.parse(bad); fail(bad)
            } catch (e: IllegalArgumentException) {
                // expected
            }
        }
    }
}
