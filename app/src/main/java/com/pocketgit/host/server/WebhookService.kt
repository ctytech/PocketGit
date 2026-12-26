package com.pocketgit.host.server

import com.pocketgit.host.data.WebhookDao
import com.pocketgit.host.data.WebhookDeliveryEntity
import com.pocketgit.host.util.Security
import com.pocketgit.host.util.rootMessage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.URL
import kotlin.coroutines.cancellation.CancellationException

private const val CONNECT_TIMEOUT_MS = 5_000
private const val READ_TIMEOUT_MS = 5_000
// Deliveries kept per hook. The list is a diagnostics aid, not an audit log.
private const val DELIVERIES_KEPT = 50

/**
 * Outbound webhooks: JSON POST with HMAC-SHA256 signature.
 * Deliveries are recorded; failures never break a push.
 */
class WebhookService(private val webhooks: WebhookDao) {

    suspend fun deliverPush(repoId: Long, payload: String) {
        val body = payload.toByteArray(Charsets.UTF_8)
        for (hook in webhooks.enabledForRepo(repoId)) {
            if (hook.events.split(',').none { it.trim().equals("push", ignoreCase = true) }) continue
            var responseCode: Int? = null
            var success = false
            var failure: String? = null
            try {
                responseCode = withContext(Dispatchers.IO) { send(hook.url, hook.secret, body) }
                success = responseCode in 200..299
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Recorded below as a failed delivery, with the reason.
                failure = e.rootMessage?.take(300) ?: e::class.java.simpleName
            }
            webhooks.insertDelivery(
                WebhookDeliveryEntity(
                    webhookId = hook.id, event = "push", payload = payload,
                    responseCode = responseCode, success = success, error = failure,
                )
            )
            runCatching { webhooks.pruneDeliveries(hook.id, DELIVERIES_KEPT) }
        }
    }

    /** One POST; returns the status line's code. Blocking, so callers dispatch. */
    private fun send(url: String, secret: String, body: ByteArray): Int {
        val connection = URL(url).openConnection() as HttpURLConnection
        try {
            connection.requestMethod = "POST"
            connection.connectTimeout = CONNECT_TIMEOUT_MS
            connection.readTimeout = READ_TIMEOUT_MS
            // A redirect would resend the signed body to a host nobody configured.
            connection.instanceFollowRedirects = false
            connection.doOutput = true
            connection.setFixedLengthStreamingMode(body.size)
            connection.setRequestProperty("Content-Type", "application/json")
            connection.setRequestProperty("User-Agent", "PocketGit-Webhook/1.0")
            connection.setRequestProperty("X-PocketGit-Event", "push")
            if (secret.isNotEmpty()) {
                connection.setRequestProperty("X-PocketGit-Signature", "sha256=" + Security.hmacSha256Hex(secret, body))
            }
            connection.outputStream.use { it.write(body) }
            return connection.responseCode
        } finally {
            connection.disconnect()
        }
    }
}
