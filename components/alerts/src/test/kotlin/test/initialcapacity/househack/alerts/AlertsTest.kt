package test.initialcapacity.househack.alerts

import com.sun.net.httpserver.HttpServer
import io.initialcapacity.househack.alerts.Alert
import io.initialcapacity.househack.alerts.AlertEventRepository
import io.initialcapacity.househack.alerts.AlertKinds
import io.initialcapacity.househack.alerts.AlertSender
import io.initialcapacity.househack.alerts.AlertSenders
import io.initialcapacity.househack.alerts.DeliverAlertWorker
import io.initialcapacity.househack.alerts.LoggingAlertSender
import io.initialcapacity.househack.alerts.PendingAlertWorkFinder
import io.initialcapacity.househack.alerts.TopTenAlertPublisher
import io.initialcapacity.househack.alerts.WebhookAlertSender
import io.initialcapacity.househack.db.DatabaseTemplate
import io.initialcapacity.househack.listings.Analysis
import io.initialcapacity.househack.listings.AnalysisRepository
import io.initialcapacity.househack.listings.Listing
import io.initialcapacity.househack.listings.ListingRepository
import io.initialcapacity.househack.profile.BuyerProfile
import io.initialcapacity.househack.profile.ProfileRepository
import org.junit.Before
import org.junit.Test
import test.initialcapacity.househack.db.TestDatabase
import java.net.InetSocketAddress
import java.net.URI
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AlertsTest {
    private val db = DatabaseTemplate(TestDatabase.dataSource)
    private val listings = ListingRepository(db)
    private val analyses = AnalysisRepository(db)
    private val profiles = ProfileRepository(db)
    private val events = AlertEventRepository(db)
    private val t0 = Instant.parse("2026-11-30T12:00:00Z")
    private val clock = Clock.fixed(t0, ZoneOffset.UTC)

    @Before
    fun setUp() = TestDatabase.truncateAll()

    private fun listing(sourceId: String, address: String = "215 Dixon Blvd") = listings.upsertSeen(
        Listing(
            null, "rentcast", sourceId, address, "Cocoa", "32922", 28.38, -80.74, 400_000.0, 4, 2.0, 1800, 1975,
            "Multi-Family", null, null, null, true, null, "{}",
        ),
        t0,
    )

    private fun analysis(listingId: Long, profileId: Long, cost: Double) = analyses.upsert(
        Analysis(null, listingId, profileId, null, cost, 11_000.0, true, null, 0.22, 12.0, "{}", "[]"),
    )

    @Test
    fun publish_is_once_per_listing_and_kind() {
        val l = listing("a")
        assertTrue(events.publish(1, l.id!!, AlertKinds.ENTERED_TOP_TEN))
        assertFalse(events.publish(1, l.id!!, AlertKinds.ENTERED_TOP_TEN))
        assertEquals(1, events.findUndelivered().size)
    }

    @Test
    fun undelivered_alert_carries_listing_and_cost() {
        val profile = profiles.save(BuyerProfile.defaults())
        val l = listing("a", address = "123 N Atlantic Ave")
        analysis(l.id!!, profile.id!!, 1_963.2)
        events.publish(profile.id!!, l.id!!, AlertKinds.ENTERED_TOP_TEN)

        val alert = events.findUndelivered().single()
        assertEquals("123 N Atlantic Ave", alert.address)
        assertEquals(1_963.2, alert.netMonthlyCost!!, 0.01)
        assertEquals("New top-10 house hack: 123 N Atlantic Ave, Cocoa, listed at $400,000, about $1,963/month after rent.", alert.message())
    }

    @Test
    fun publisher_alerts_only_for_listings_in_the_top_n() {
        val profile = profiles.save(BuyerProfile.defaults())
        val publisher = TopTenAlertPublisher(analyses, events, topN = 2)
        val cheap = analysis(listing("cheap").id!!, profile.id!!, 1_000.0)
        val mid = analysis(listing("mid").id!!, profile.id!!, 1_500.0)
        val pricey = analysis(listing("pricey").id!!, profile.id!!, 2_500.0)

        listOf(cheap, mid, pricey).forEach(publisher::onAnalyzed)
        publisher.onAnalyzed(cheap)   // re-analysis must not re-alert

        assertEquals(setOf(cheap.listingId, mid.listingId), events.findUndelivered().map { it.listingId }.toSet())
    }

    @Test
    fun worker_delivers_once_and_marks_delivered() {
        val l = listing("a")
        events.publish(1, l.id!!, AlertKinds.ENTERED_TOP_TEN)
        val sent = mutableListOf<Alert>()
        val worker = DeliverAlertWorker(events, { sent.add(it) }, clock)
        val alert = PendingAlertWorkFinder(events).findRequested(worker.name).single()

        worker.execute(alert)
        worker.execute(alert)   // an overlapping poll handing over the same event

        assertEquals(1, sent.size)
        assertTrue(events.findUndelivered().isEmpty())
        assertEquals(t0, events.recentForProfile(1).single().deliveredAt)
    }

    @Test
    fun failed_delivery_is_released_for_retry() {
        val l = listing("a")
        events.publish(1, l.id!!, AlertKinds.ENTERED_TOP_TEN)
        val failing = AlertSender { throw IllegalStateException("webhook down") }
        val alert = events.findUndelivered().single()

        assertFailsWith<IllegalStateException> { DeliverAlertWorker(events, failing, clock).execute(alert) }

        assertNull(events.findUndelivered().single().deliveredAt)
    }

    @Test
    fun webhook_sender_posts_the_message_as_text() {
        var body: String? = null
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            createContext("/topic") { ex ->
                body = ex.requestBody.readBytes().decodeToString()
                ex.sendResponseHeaders(200, -1); ex.close()
            }
            start()
        }
        try {
            val alert = Alert(7, 1, 2, AlertKinds.ENTERED_TOP_TEN, t0, null, "1 Main St", "Cocoa", 300_000.0, 1_200.0)
            WebhookAlertSender(URI("http://127.0.0.1:${server.address.port}/topic")).send(alert)
            assertEquals(alert.message(), body)
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun webhook_sender_throws_on_error_status() {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            createContext("/") { ex -> ex.sendResponseHeaders(500, -1); ex.close() }
            start()
        }
        try {
            val alert = Alert(7, 1, 2, AlertKinds.ENTERED_TOP_TEN, t0, null, "1 Main St", null, 300_000.0, null)
            assertFailsWith<IllegalStateException> { WebhookAlertSender(URI("http://127.0.0.1:${server.address.port}/")).send(alert) }
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun sender_comes_from_the_environment() {
        assertIs<LoggingAlertSender>(AlertSenders.fromEnv { null })
        assertIs<WebhookAlertSender>(AlertSenders.fromEnv { if (it == "ALERT_WEBHOOK_URL") "https://ntfy.sh/example" else null })
        assertNotNull(AlertSenders.fromEnv { "" })
    }
}
