package test.initialcapacity.househack.web

import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.double
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class MetricsRouteTest {
    @Test
    fun metrics_reports_request_count_and_rates_as_json() = WebTest.run { client ->
        repeat(3) { client.get("/health") }

        val response = client.get("/metrics")

        assertEquals(HttpStatusCode.OK, response.status)
        assertTrue(response.contentType()!!.match(ContentType.Application.Json))
        val body = Json.parseToJsonElement(response.bodyAsText()).jsonObject
        assertEquals(4, body["requestCount"]!!.jsonPrimitive.long)   // three /health calls plus this one
        val rates = body["requestsPerSecond"]!!.jsonObject
        assertTrue(rates["mean"]!!.jsonPrimitive.double > 0.0)
        listOf("oneMinute", "fiveMinute", "fifteenMinute").forEach { assertTrue(rates[it]!!.jsonPrimitive.double >= 0.0) }
    }
}
