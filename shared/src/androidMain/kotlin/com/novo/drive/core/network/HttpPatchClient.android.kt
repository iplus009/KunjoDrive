package com.novo.drive.core.network

import java.net.HttpURLConnection
import java.net.URI

internal actual fun executeHttpPatch(
    url: String,
    headers: Map<String, String>,
    body: String,
    timeoutMs: Int
): Pair<Int, String> {
    var conn: HttpURLConnection? = null
    return try {
        conn = (URI(url).toURL().openConnection() as HttpURLConnection).apply {
            connectTimeout = timeoutMs
            readTimeout = timeoutMs
            requestMethod = "PATCH"
            headers.forEach { (key, value) -> setRequestProperty(key, value) }
            doOutput = true
        }
        conn.outputStream.bufferedWriter().use { it.write(body) }
        val code = conn.responseCode
        val stream = if (code in 200..299) conn.inputStream else conn.errorStream
        val text = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
        code to text
    } finally {
        conn?.disconnect()
    }
}
