package com.pocketgit.host.util

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream

/**
 * Resolves [relativePath] under [root]; null when the result would escape
 * [root]. Use it for every path that comes from a database row or an
 * uploaded name instead of trusting `File(root, path)` to stay inside.
 */
fun safeChild(root: File, relativePath: String): File? {
    val rootPath = root.canonicalFile.toPath()
    val target = File(root, relativePath).canonicalFile.toPath()
    return if (target.startsWith(rootPath) && target != rootPath) target.toFile() else null
}

/** Thrown by [readBounded] and [spoolToTemp] when an upload is larger than the caller allows. */
class PayloadTooLargeException(val limit: Long) : IOException("Payload exceeds the ${limit}-byte limit")

private const val COPY_BUFFER_BYTES = 64 * 1024
// A stream that keeps returning 0 for a non-empty buffer is broken, not slow.
private const val MAX_EMPTY_READS = 1_000

/**
 * Reads [input] to the end but refuses more than [maxBytes]: an unbounded
 * `readBytes()` lets any client take the whole heap.
 */
fun readBounded(input: InputStream, maxBytes: Long): ByteArray {
    val out = ByteArrayOutputStream()
    copyBounded(input, out, maxBytes)
    return out.toByteArray()
}

/**
 * Streams [input] to a new temporary file (in the app cache), refusing more
 * than [maxBytes] so a push cannot fill the disk either. The caller deletes
 * the file.
 */
fun spoolToTemp(input: InputStream, prefix: String, suffix: String, maxBytes: Long): File {
    val file = File.createTempFile(prefix, suffix)
    try {
        file.outputStream().buffered(COPY_BUFFER_BYTES).use { copyBounded(input, it, maxBytes) }
        return file
    } catch (e: Exception) {
        file.delete()
        throw e
    }
}

private fun copyBounded(input: InputStream, out: java.io.OutputStream, maxBytes: Long) {
    val buffer = ByteArray(COPY_BUFFER_BYTES)
    var total = 0L
    var emptyReads = 0
    while (true) {
        val read = input.read(buffer)
        if (read < 0) return
        if (read == 0) {
            if (++emptyReads > MAX_EMPTY_READS) throw IOException("Request body stream stalled")
            continue
        }
        emptyReads = 0
        total += read
        if (total > maxBytes) throw PayloadTooLargeException(maxBytes)
        out.write(buffer, 0, read)
    }
}
