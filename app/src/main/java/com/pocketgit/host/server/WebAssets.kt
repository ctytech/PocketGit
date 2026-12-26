package com.pocketgit.host.server

/**
 * True when an Accept-Encoding header allows gzip: named, or covered by
 * `*`, with a q-value above zero. A bare substring test treated
 * `gzip;q=0` (explicitly refused) as acceptance.
 */
internal fun acceptsGzip(header: String?): Boolean {
    if (header.isNullOrBlank()) return false
    var wildcard = -1.0
    var named = -1.0
    for (part in header.split(',')) {
        val pieces = part.trim().split(';')
        val name = pieces[0].trim().lowercase()
        if (name != "gzip" && name != "x-gzip" && name != "*") continue
        val q = pieces.drop(1).map { it.trim() }.firstOrNull { it.startsWith("q=", ignoreCase = true) }
            ?.substring(2)?.toDoubleOrNull() ?: 1.0
        if (name == "*") wildcard = maxOf(wildcard, q) else named = maxOf(named, q)
    }
    return (if (named >= 0) named else wildcard) > 0.0
}

/**
 * Bytes of immutable APK assets, kept in memory: every page load asks for
 * the same bundle, and reading it from the APK decompresses it each time.
 * Bounded by total size, least recently used evicted first. A cached null
 * means "no such asset", which for an APK is just as permanent.
 *
 * Pure JVM, so the cache and the header parsing are unit-tested.
 */
internal class AssetCache<K : Any>(private val maxBytes: Int) {
    private val entries = LinkedHashMap<K, Pair<ByteArray?, Int>>(16, 0.75f, true)
    private var total = 0
    private val lock = Any()

    /** The cached bytes for [key], loading them on first use. */
    fun get(key: K, load: () -> ByteArray?): ByteArray? = synchronized(lock) {
        // containsKey, not `?.first ?:`: a cached null means "known to be missing".
        if (entries.containsKey(key)) return entries[key]!!.first
        return load().also { put(key, it) }
    }

    private fun put(key: K, bytes: ByteArray?) {
        val size = bytes?.size ?: 0
        if (size > maxBytes) return // too large to keep
        entries[key] = bytes to size
        total += size
        while (total > maxBytes && entries.isNotEmpty()) {
            val eldest = entries.entries.first()
            total -= eldest.value.second
            entries.remove(eldest.key)
        }
    }
}
