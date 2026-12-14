package com.novo.drive.core.network

internal expect fun executeHttpPatch(
    url: String,
    headers: Map<String, String>,
    body: String,
    timeoutMs: Int = 5000
): Pair<Int, String>
