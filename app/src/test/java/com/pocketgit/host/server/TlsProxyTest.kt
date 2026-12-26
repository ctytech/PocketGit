package com.pocketgit.host.server

import org.junit.Assert.*
import org.junit.Test
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.file.Files
import java.security.KeyStore
import java.security.cert.X509Certificate
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager
import kotlin.concurrent.thread

class TlsProxyTest {
    private class Echo(val server: ServerSocket) : AutoCloseable {
        // Stays open until the test closes it: one thread per connection, bytes echoed back.
        private val connections = CopyOnWriteArrayList<Socket>()
        private val thread = thread(isDaemon = true, name = "echo") {
            while (!server.isClosed) {
                val socket = try { server.accept() } catch (_: IOException) { break }
                connections += socket
                thread(isDaemon = true, name = "echo-conn") {
                    try {
                        socket.getInputStream().copyTo(socket.getOutputStream(), 16 * 1024)
                        // EOF here: the caller is done, as a server with
                        // "Connection: close" would be after its response.
                    } catch (_: IOException) {
                    } finally {
                        // The proxy only sees EOF once this side really closes.
                        runCatching { socket.close() }
                    }
                }
            }
        }

        override fun close() {
            server.close()
            connections.forEach { runCatching { it.close() } }
            thread.join(5_000)
        }
    }

    /** The client side of the test: any server certificate, as this is about the pipe, not the trust. */
    private fun clientContext(): SSLContext {
        val trust = object : X509TrustManager {
            override fun checkClientTrusted(chain: Array<out X509Certificate>, authType: String) = Unit
            override fun checkServerTrusted(chain: Array<out X509Certificate>, authType: String) = Unit
            override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
        }
        return SSLContext.getInstance("TLS").apply { init(null, arrayOf(trust), null) }
    }

    @Test fun `TLS traffic flows both ways and stop closes live connections`() {
        val echo = Echo(ServerSocket(0))
        val cert = Files.createTempDirectory("pocketgit-tls").toFile().resolve("server.p12")
        CertGenerator.generate(cert, "secret".toCharArray(), "localhost")
        val listen = ServerSocket(0).use { it.localPort }
        val proxy = TlsProxy(listenPort = listen, certFile = cert, certPassword = "secret".toCharArray(), targetPort = echo.server.localPort)
        try {
            proxy.start()
            // Several connections at once: each parks two pump threads.
            val sockets = (1..3).map { clientContext().socketFactory.createSocket("127.0.0.1", listen) as SSLSocket }
            sockets.forEach { it.soTimeout = 10_000 }
            for (socket in sockets) {
                val payload = ByteArray(300_000) { (it * 7).toByte() }
                val sent = CountDownLatch(1)
                thread(isDaemon = true) {
                    try {
                        socket.getOutputStream().write(payload)
                        // Signal EOF so the echo ends instead of waiting for more.
                        socket.shutdownOutput()
                    } finally {
                        sent.countDown()
                    }
                }
                val received = socket.getInputStream().readBytes()
                assertTrue("writer finished", sent.await(10, TimeUnit.SECONDS))
                assertArrayEquals(payload, received)
            }

            // A connection that is open and idle when the proxy stops.
            val idle = clientContext().socketFactory.createSocket("127.0.0.1", listen) as SSLSocket
            idle.soTimeout = 10_000
            idle.getOutputStream().write(42)
            assertEquals(42, idle.getInputStream().read())

            proxy.stop()
            // The idle connection does not outlive the proxy: cancelled threads alone
            // would leave it parked in a blocking read forever.
            idle.soTimeout = 5_000
            val ended = runCatching { idle.getInputStream().read() }
            assertTrue("idle connection still open after stop(): $ended", ended.getOrNull() == -1 || ended.exceptionOrNull() is IOException)
            // The port is free again.
            ServerSocket(listen).use { }
            idle.close()
        } finally {
            proxy.stop()
            echo.close()
            cert.delete()
            cert.parentFile?.delete()
        }
    }

    /**
     * Opens a TLS connection the way a client that saved the served chain
     * does: the platform validates the chain against [saved], and the
     * certificate must name the address connected to.
     */
    private fun openTrusting(port: Int, saved: List<X509Certificate>, host: String = "127.0.0.1"): SSLSocket {
        val trusted = KeyStore.getInstance(KeyStore.getDefaultType()).apply {
            load(null, null)
            saved.forEachIndexed { i, certificate -> setCertificateEntry("pocketgit-$i", certificate) }
        }
        val managers = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm())
            .apply { init(trusted) }.trustManagers
        // A context of its own: a resumed session presents no certificate again.
        val context = SSLContext.getInstance("TLS").apply { init(null, managers, null) }
        val socket = context.socketFactory.createSocket(host, port) as SSLSocket
        socket.soTimeout = 10_000
        socket.sslParameters = socket.sslParameters.apply { endpointIdentificationAlgorithm = "HTTPS" }
        socket.startHandshake()
        return socket
    }

    private fun served(socket: SSLSocket): X509Certificate = socket.session.peerCertificates.first() as X509Certificate

    @Test fun `a client that saved the chain verifies by address, through a reissue, and not for another install`() {
        val echo = Echo(ServerSocket(0))
        val cert = Files.createTempDirectory("pocketgit-tls").toFile().resolve("server.p12")
        val password = "secret".toCharArray()
        CertGenerator.ensureValidKeystore(cert, password, "PocketGit", listOf(InetAddress.getByName("192.168.1.20")))
        val listen = ServerSocket(0).use { it.localPort }
        val proxy = TlsProxy(listenPort = listen, certFile = cert, certPassword = password, targetPort = echo.server.localPort)
        try {
            proxy.start()
            val saved = CertGenerator.chain(CertGenerator.load(cert, password))
            val open = openTrusting(listen, saved)
            open.getOutputStream().write(7)
            assertEquals(7, open.getInputStream().read())
            // The device name names the loopback address too.
            openTrusting(listen, saved, "localhost").close()

            // The phone joined another network: reissued for the new address, under the same root and key.
            CertGenerator.generate(cert, password, "PocketGit", listOf(InetAddress.getByName("10.0.0.8")), CertGenerator.load(cert, password))
            proxy.certificateReplaced()
            val second = CertGenerator.chain(CertGenerator.load(cert, password))
            assertFalse(second[0].encoded.contentEquals(saved[0].encoded))

            val next = openTrusting(listen, saved)
            assertArrayEquals("the next connection presents the new certificate", second[0].encoded, served(next).encoded)
            next.getOutputStream().write(9)
            assertEquals(9, next.getInputStream().read())

            // The connection opened before the replacement is not interrupted.
            open.getOutputStream().write(8)
            assertEquals(8, open.getInputStream().read())

            // Another install's chain does not vouch for this phone.
            val other = Files.createTempDirectory("pocketgit-tls").toFile().resolve("other.p12")
            try {
                CertGenerator.ensureValidKeystore(other, password, "PocketGit", listOf(InetAddress.getByName("127.0.0.1")))
                val refused = runCatching { openTrusting(listen, CertGenerator.chain(CertGenerator.load(other, password))) }
                assertTrue("accepted with another install's chain: $refused", refused.exceptionOrNull() is IOException)
            } finally {
                other.delete()
                other.parentFile?.delete()
            }
            open.close()
            next.close()
        } finally {
            proxy.stop()
            echo.close()
            cert.delete()
            cert.parentFile?.delete()
        }
    }

    @Test fun `a port that is taken fails the start and leaves nothing bound`() {
        val cert = Files.createTempDirectory("pocketgit-tls").toFile().resolve("server.p12")
        CertGenerator.generate(cert, "secret".toCharArray(), "localhost")
        val taken = ServerSocket(0)
        val proxy = TlsProxy(listenPort = taken.localPort, certFile = cert, certPassword = "secret".toCharArray(), targetPort = taken.localPort)
        try {
            assertThrows(IOException::class.java) { proxy.start() }
            // stop() on a proxy that never started is harmless.
            proxy.stop()
        } finally {
            taken.close()
            cert.delete()
            cert.parentFile?.delete()
        }
    }
}
