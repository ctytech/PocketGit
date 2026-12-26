package com.pocketgit.host.util

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream

class FilesTest {
    @get:Rule val tmp = TemporaryFolder()
    private val systemTemp = File(requireNotNull(System.getProperty("java.io.tmpdir")))

    /** A stream that hands out at most [chunk] bytes per read, like a socket does. */
    private class Trickle(private val data: ByteArray, private val chunk: Int) : InputStream() {
        private var at = 0
        override fun read(): Int = if (at < data.size) data[at++].toInt() and 0xff else -1
        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (at >= data.size) return -1
            val n = minOf(len, chunk, data.size - at)
            System.arraycopy(data, at, b, off, n)
            at += n
            return n
        }
    }

    @Test fun `bounded reads return the body and refuse what is over the limit`() {
        val data = ByteArray(100_000) { (it % 251).toByte() }
        assertArrayEquals(data, readBounded(ByteArrayInputStream(data), 100_000))
        // Many small reads still add up to the same total.
        assertArrayEquals(data, readBounded(Trickle(data, 7), 100_000))
        assertArrayEquals(ByteArray(0), readBounded(ByteArrayInputStream(ByteArray(0)), 0))
        val refused = assertThrows(PayloadTooLargeException::class.java) { readBounded(Trickle(data, 7), 99_999) }
        assertEquals(99_999L, refused.limit)
    }

    @Test fun `a stalled stream is an error, not an endless loop`() {
        val stalled = object : InputStream() {
            override fun read(): Int = 0
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                b[off] = 1
                return 0
            }
        }
        assertThrows(IOException::class.java) { readBounded(stalled, 10) }
    }

    @Test fun `uploads spool to a file up to their limit and leave nothing behind past it`() {
        val data = ByteArray(300_000) { (it * 31).toByte() }
        val spooled = spoolToTemp(ByteArrayInputStream(data), "pocketgit-spool", ".bin", 300_000)
        try {
            assertArrayEquals(data, spooled.readBytes())
        } finally {
            spooled.delete()
        }
        assertThrows(PayloadTooLargeException::class.java) {
            spoolToTemp(Trickle(data, 4_096), "pocketgit-spool", ".bin", 299_999)
        }
        val leftovers = systemTemp.listFiles { f -> f.name.startsWith("pocketgit-spool") }
        assertTrue("partial upload left behind: ${leftovers?.toList()}", leftovers.isNullOrEmpty())
    }

    @Test fun `a spool that fails mid-way is removed`() {
        val broken = object : InputStream() {
            var served = 0
            override fun read(): Int = throw IOException("socket closed")
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                if (served > 10_000) throw IOException("socket closed")
                val n = minOf(len, 1_000)
                served += n
                return n
            }
        }
        assertThrows(IOException::class.java) { spoolToTemp(broken, "pocketgit-broken", ".bin", 1_000_000) }
        val leftovers = systemTemp.listFiles { f -> f.name.startsWith("pocketgit-broken") }
        assertTrue(leftovers.isNullOrEmpty())
    }

    @Test fun `safeChild keeps resolved paths inside the root`() {
        val root = tmp.newFolder("root")
        val inside = safeChild(root, "a/b.txt")
        assertNotNull(inside)
        assertTrue(inside!!.canonicalPath.startsWith(root.canonicalPath + File.separator))
        assertNull(safeChild(root, "../escape.txt"))
        assertNull(safeChild(root, "a/../../escape.txt"))
        assertNull(safeChild(root, ""))
        // An absolute-looking child still lands under the root on this platform's File semantics.
        val absolute = safeChild(root, "/etc/passwd")
        assertTrue(absolute == null || !absolute.path.endsWith("etc/passwd") || absolute.canonicalPath.startsWith(root.canonicalPath))
    }
}
