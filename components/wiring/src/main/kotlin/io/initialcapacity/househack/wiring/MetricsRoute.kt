package io.initialcapacity.househack.wiring

import com.codahale.metrics.Meter
import com.codahale.metrics.MetricRegistry
import io.ktor.server.application.Application
import io.ktor.server.application.ApplicationCallPipeline
import io.ktor.server.application.call
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import kotlinx.serialization.Serializable

/** Dropwizard meter of every HTTP request this process serves; one per app instance. */
class RequestMetrics(val registry: MetricRegistry = MetricRegistry()) {
    val requests: Meter = registry.meter("http.requests")
}

@Serializable
data class RequestRatesDto(val mean: Double, val oneMinute: Double, val fiveMinute: Double, val fifteenMinute: Double)

@Serializable
data class MetricsDto(val requestCount: Long, val requestsPerSecond: RequestRatesDto)

/** Marks the meter before routing, so every request (including 404s and /metrics itself) is counted. */
fun Application.countRequests(metrics: RequestMetrics) {
    intercept(ApplicationCallPipeline.Monitoring) { metrics.requests.mark() }
}

/** The 1/5/15-minute rates are Dropwizard's exponentially weighted averages; they update every 5 seconds, so they read 0 just after startup. */
fun Route.metricsRoute(metrics: RequestMetrics) {
    get("/metrics") {
        val m = metrics.requests
        call.respond(MetricsDto(m.count, RequestRatesDto(m.meanRate, m.oneMinuteRate, m.fiveMinuteRate, m.fifteenMinuteRate)))
    }
}
