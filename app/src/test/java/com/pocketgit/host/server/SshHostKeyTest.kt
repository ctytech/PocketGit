package com.pocketgit.host.server

import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermissions
import java.util.concurrent.TimeUnit

class SshHostKeyTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun keyFile(name: String = "ssh/host_key") = File(tmp.root, name)

    @Test fun `the key is created once and every reader sees the same fingerprint`() {
        val file = keyFile()
        val fingerprint = SshHostKey(file).fingerprint()
        assertNotNull(fingerprint)
        assertTrue("in the form ssh clients print: $fingerprint", fingerprint!!.startsWith("SHA256:"))
        assertTrue("written to disk", file.length() > 0)
        // Another reader, as the Settings screen and the server each are.
        val other = SshHostKey(file)
        assertEquals(fingerprint, other.fingerprint())
        val key = other.load()
        assertNotNull(key)
        assertArrayEquals(key!!.public.encoded, SshHostKey(file).load()!!.public.encoded)
    }

    @Test fun `a damaged key file is replaced and the fingerprint follows`() {
        val file = keyFile()
        val reader = SshHostKey(file)
        val first = reader.fingerprint()
        assertNotNull(first)
        file.writeBytes(ByteArray(64) { 3 })
        val second = reader.fingerprint()
        assertNotNull(second)
        assertNotEquals(first, second)
    }

    @Test fun `the fingerprint is the one ssh-keygen reports for the key file`() {
        val sshKeygen = File("/usr/bin/ssh-keygen")
        assumeTrue("ssh-keygen is not installed", sshKeygen.canExecute())
        val file = keyFile()
        val fingerprint = SshHostKey(file).fingerprint()
        assertNotNull(fingerprint)

        // ssh-keygen refuses a private key that other users could read.
        Files.setPosixFilePermissions(file.toPath(), PosixFilePermissions.fromString("rw-------"))
        val publicKey = ProcessBuilder(sshKeygen.path, "-y", "-f", file.path).redirectErrorStream(true).start().let { process ->
            process.inputStream.bufferedReader().readText() to process.waitFor()
        }
        assertEquals("ssh-keygen -y failed: ${publicKey.first}", 0, publicKey.second)
        val reported = ProcessBuilder(sshKeygen.path, "-lf", "-").start().let { process ->
            process.outputStream.write(publicKey.first.trim().toByteArray())
            process.outputStream.close()
            val output = process.inputStream.bufferedReader().readText()
            assertTrue("ssh-keygen -lf timed out", process.waitFor(10, TimeUnit.SECONDS))
            output
        }
        assertTrue("$fingerprint is not in: $reported", reported.contains(fingerprint!!))
    }
}
