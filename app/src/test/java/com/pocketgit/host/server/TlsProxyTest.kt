package com.pocketgit.host.server

import org.junit.Assert.*
import org.junit.Test
import java.io.IOException
import java.net.ServerSocket
import java.net.Socket
import java.nio.file.Files
import java.security.cert.X509Certificate
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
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
