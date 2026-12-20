package com.pocketgit.host.server

import com.pocketgit.host.data.WebhookDao
import com.pocketgit.host.data.WebhookDeliveryEntity
import com.pocketgit.host.util.Security
import java.net.HttpURLConnection
import java.net.URL

/**
 * Outbound webhooks: JSON POST with HMAC-SHA256 signature.
 * Deliveries are recorded; failures never break a push.
 */
class WebhookService(private val webhooks: WebhookDao) {

    suspend fun deliverPush(repoId: Long, payload: String) {
        for (hook in webhooks.enabledForRepo(repoId)) {
            if (!hook.events.split(',').map { it.trim() }.contains("push")) continue
            var responseCode: Int? = null
            var success = false
            try {
                val conn = URL(hook.url).openConnection() as HttpURLConnection
                conn.requestMethod = "POST"
                conn.connectTimeout = 5000
                conn.readTimeout = 5000
                conn.doOutput = true
                conn.setRequestProperty("Content-Type", "application/json")
                conn.setRequestProperty("User-Agent", "PocketGit-Webhook/1.0")
                conn.setRequestProperty("X-PocketGit-Event", "push")
                if (hook.secret.isNotEmpty()) {
                    conn.setRequestProperty("X-PocketGit-Signature", "sha256=" + Security.hmacSha256Hex(hook.secret, payload.toByteArray(Charsets.UTF_8)))
                }
                conn.outputStream.use { it.write(payload.toByteArray(Charsets.UTF_8)) }
                responseCode = conn.responseCode
                success = responseCode in 200..299
            } catch (_: Exception) {
                // Recorded below as a failed delivery.
            }
            webhooks.insertDelivery(
                WebhookDeliveryEntity(webhookId = hook.id, event = "push", payload = payload, responseCode = responseCode, success = success)
            )
        }
    }
}
