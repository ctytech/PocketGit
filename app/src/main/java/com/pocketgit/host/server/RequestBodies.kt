package com.pocketgit.host.server

import io.ktor.http.HttpHeaders
import io.ktor.server.application.ApplicationCall
import io.ktor.server.request.receiveStream
import java.io.InputStream
import java.util.zip.GZIPInputStream

/**
 * The request body with Content-Encoding undone. Git clients gzip their
 * POST bodies and Ktor does not decode them, so handlers that read a body
 * themselves go through here.
 */
suspend fun ApplicationCall.decodedBody(): InputStream {
    val raw = receiveStream()
    return when (request.headers[HttpHeaders.ContentEncoding]?.lowercase()?.trim()) {
        "gzip", "x-gzip" -> GZIPInputStream(raw, 32 * 1024)
        else -> raw
    }
}

/** The body size the client announced, if any (the compressed size for a gzip body). */
fun ApplicationCall.declaredBodyBytes(): Long? = request.headers[HttpHeaders.ContentLength]?.toLongOrNull()?.takeIf { it >= 0 }
