package com.novo.drive.core.network

import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration

private val desktopPatchClient: HttpClient by lazy {
    HttpClient.newBuilder()
        .connectTimeout(Duration.ofMillis(5000))
        .build()
}

internal actual fun executeHttpPatch(
    url: String,
    headers: Map<String, String>,
    body: String,
    timeoutMs: Int
): Pair<Int, String> {
    val builder = HttpRequest.newBuilder()
        .uri(URI.create(url))
        .timeout(Duration.ofMillis(timeoutMs.toLong()))
        .method("PATCH", HttpRequest.BodyPublishers.ofString(body))
    headers.forEach { (key, value) -> builder.header(key, value) }
    val response = desktopPatchClient.send(builder.build(), HttpResponse.BodyHandlers.ofString())
    return response.statusCode() to response.body().orEmpty()
}
