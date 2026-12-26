package com.pocketgit.host.backup

import com.pocketgit.host.util.safeChild
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.IOException
import java.io.File
import java.nio.file.Files

class SyncWireTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun pkt(payload: String): ByteArray = ("%04x".format(payload.length + 4) + payload).toByteArray(Charsets.US_ASCII)

    /** Decodes pkt-lines; a flush-pkt comes back as "<flush>". */
    private fun packets(bytes: ByteArray): List<String> {
        val out = mutableListOf<String>()
        var pos = 0
        while (pos + 4 <= bytes.size) {
            val len = String(bytes, pos, 4, Charsets.US_ASCII).toInt(16)
            if (len == 0) { out += "<flush>"; pos += 4; continue }
            out += String(bytes, pos + 4, len - 4, Charsets.US_ASCII)
            pos += len
        }
        return out
    }

    @Test fun `advertised refs are parsed including peeled entries and the HEAD symref`() {
        val main = "a".repeat(40)
        val tag = "b".repeat(40)
        val body = pkt("# service=git-upload-pack\n") + "0000".toByteArray() +
            pkt("$main HEAD\u0000multi_ack_detailed side-band-64k thin-pack ofs-delta symref=HEAD:refs/heads/main agent=git\n") +
            pkt("$main refs/heads/main\n") + pkt("$tag refs/tags/v1\n") + pkt("$main refs/tags/v1^{}\n") + "0000".toByteArray()
        val (refs, head) = UploadPackWire.parseAdvertisedRefs(body)
        assertEquals(linkedMapOf("refs/heads/main" to main, "refs/tags/v1" to tag, "refs/tags/v1^{}" to main), refs)
        assertEquals("refs/heads/main", head)
        // A response cut off mid-line yields what was complete, without throwing.
        val (partial, _) = UploadPackWire.parseAdvertisedRefs(body.copyOfRange(0, body.size - 12))
        assertEquals(2, partial.size)
        assertTrue(UploadPackWire.parseAdvertisedRefs(ByteArray(0)).first.isEmpty())
    }

    @Test fun `upload-pack request carries wants, haves and done in git's layout`() {
        val a = "a".repeat(40)
        val b = "b".repeat(40)
        val c = "c".repeat(40)
        assertEquals(
            // No flush between the haves and "done": that is how git sends it, and a
            // flush there makes JGit end the exchange after the ACK without a pack.
            listOf("want $a ofs-delta thin-pack no-progress agent=pocketgit\n", "want $b\n", "<flush>", "have $c\n", "done\n"),
            packets(UploadPackWire.buildUploadPackRequest(listOf(a, b), listOf(c))),
        )
        assertEquals(listOf("want $a ofs-delta thin-pack no-progress agent=pocketgit\n", "<flush>", "done\n"), packets(UploadPackWire.buildUploadPackRequest(listOf(a), emptyList())))
    }

    @Test fun `acknowledgement packets before the packfile are skipped`() {
        val pack = "PACK\u0000\u0000\u0002rest".toByteArray()
        fun after(prefix: String): Pair<ByteArray?, String> {
            val input = ByteArrayInputStream(prefix.toByteArray(Charsets.US_ASCII) + pack)
            val header = UploadPackWire.skipAcknowledgePackets(input)
            return header to input.readBytes().toString(Charsets.ISO_8859_1)
        }
        val (nak, rest) = after("0008NAK\n")
        assertEquals("PACK", String(nak!!))
        assertEquals("\u0000\u0000\u0002rest", rest)
        val ack = pkt("ACK " + "d".repeat(40) + " common\n").toString(Charsets.US_ASCII)
        val (multi, _) = after(ack + ack + "0000" + "0008NAK\n")
        assertEquals("PACK", String(multi!!))
        assertNull(UploadPackWire.skipAcknowledgePackets(ByteArrayInputStream("0008NAK\n".toByteArray())))
        assertNull(UploadPackWire.skipAcknowledgePackets(ByteArrayInputStream(ByteArray(0))))
        assertThrows(IOException::class.java) { UploadPackWire.skipAcknowledgePackets(ByteArrayInputStream("XXXX".toByteArray())) }
        assertThrows(IOException::class.java) { UploadPackWire.skipAcknowledgePackets(ByteArrayInputStream("0002".toByteArray())) }
    }

    @Test fun `chunked and fixed-length bodies are decoded`() {
        val chunked = "5\r\nhello\r\n6;ext=1\r\n world\r\n0\r\nX-Trailer: y\r\n\r\n".toByteArray()
        assertEquals("hello world", UploadPackWire.bodyStream(chunked.inputStream(), mapOf("transfer-encoding" to "chunked")).use { it.readBytes().toString(Charsets.ISO_8859_1) })
        // Byte-at-a-time reads take the same path as bulk reads.
        val one = UploadPackWire.bodyStream(chunked.inputStream(), mapOf("transfer-encoding" to "Chunked"))
        val single = StringBuilder()
        while (true) { val b = one.read(); if (b < 0) break; single.append(b.toChar()) }
        assertEquals("hello world", single.toString())
        val fixed = "hello world".toByteArray()
        assertEquals("hello", UploadPackWire.bodyStream(fixed.inputStream(), mapOf("content-length" to "5")).use { it.readBytes().toString(Charsets.ISO_8859_1) })
        assertEquals("hello world", UploadPackWire.bodyStream(fixed.inputStream(), emptyMap()).use { it.readBytes().toString(Charsets.ISO_8859_1) })
        assertThrows(java.io.EOFException::class.java) {
            UploadPackWire.bodyStream("5\r\nhel".toByteArray().inputStream(), mapOf("transfer-encoding" to "chunked")).readBytes()
        }
        assertThrows(IOException::class.java) {
            UploadPackWire.bodyStream("zz\r\n".toByteArray().inputStream(), mapOf("transfer-encoding" to "chunked")).read()
        }
    }

    @Test fun `safeChild keeps paths inside the root`() {
        val root = tmp.newFolder("assets")
        assertEquals(File(root, "1/2/asset.bin").canonicalFile, safeChild(root, "1/2/asset.bin")?.canonicalFile)
        assertNull(safeChild(root, "../outside.bin"))
        assertNull(safeChild(root, "1/../../outside.bin"))
        // Java resolves an absolute child under the given parent, so it cannot leave the root either.
        assertEquals(File(root, "etc/passwd").canonicalFile, safeChild(root, "/etc/passwd")?.canonicalFile)
        assertNull(safeChild(root, ""))
        val outside = tmp.newFolder("outside")
        Files.createSymbolicLink(File(root, "link").toPath(), outside.toPath())
        assertNull(safeChild(root, "link/secret.bin"))
    }
}
