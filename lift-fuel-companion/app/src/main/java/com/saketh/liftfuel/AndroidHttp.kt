package com.saketh.liftfuel

import com.saketh.liftfuel.core.Http
import com.saketh.liftfuel.core.HttpRequest
import com.saketh.liftfuel.core.HttpResponse
import java.net.HttpURLConnection
import java.net.URL

/** Plain HttpURLConnection; no HTTP library to keep up to date. */
class AndroidHttp : Http {
    override fun send(req: HttpRequest): HttpResponse {
        val c = URL(req.url).openConnection() as HttpURLConnection
        try {
            c.requestMethod = req.method
            c.connectTimeout = 15_000
            c.readTimeout = 30_000
            c.useCaches = false
            req.headers.forEach { (k, v) -> c.setRequestProperty(k, v) }
            val body = req.body
            if (body != null) {
                c.doOutput = true
                c.setFixedLengthStreamingMode(body.size)
                c.outputStream.use { it.write(body) }
            }
            val code = c.responseCode
            val stream = if (code >= 400) c.errorStream else c.inputStream
            val text = stream?.use { it.readBytes().toString(Charsets.UTF_8) } ?: ""
            return HttpResponse(code, text)
        } finally {
            c.disconnect()
        }
    }
}
