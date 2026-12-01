package io.initialcapacity.househack.alerts

import org.slf4j.LoggerFactory
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration

fun interface AlertSender {
    fun send(alert: Alert)
}

/** Default when no webhook is configured: the alert shows up in the logs (and in /api/alerts). */
class LoggingAlertSender : AlertSender {
    private val logger = LoggerFactory.getLogger(this.javaClass)
    override fun send(alert: Alert) = logger.info("ALERT {}", alert.message())
}

/**
 * Posts the alert as plain text to a webhook. Works as-is with ntfy.sh (phone push notifications: subscribe to a
 * topic in the ntfy app and set ALERT_WEBHOOK_URL=https://ntfy.sh/<topic>). A non-2xx response throws so the
 * event is released and retried.
 */
class WebhookAlertSender(
    private val url: URI,
    private val client: HttpClient = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build(),
) : AlertSender {
    override fun send(alert: Alert) {
        val request = HttpRequest.newBuilder(url)
            .timeout(Duration.ofSeconds(10))
            .header("Content-Type", "text/plain; charset=utf-8")
            .header("Title", "HouseHack")
            .POST(HttpRequest.BodyPublishers.ofString(alert.message()))
            .build()
        val status = client.send(request, HttpResponse.BodyHandlers.discarding()).statusCode()
        check(status in 200..299) { "alert webhook returned HTTP $status" }
    }
}

object AlertSenders {
    fun fromEnv(env: (String) -> String? = System::getenv): AlertSender =
        env("ALERT_WEBHOOK_URL")?.takeIf { it.isNotBlank() }?.let { WebhookAlertSender(URI(it)) } ?: LoggingAlertSender()
}
