package io.initialcapacity.househack.alerts

import io.initialcapacity.househack.db.DatabaseTemplate
import java.sql.ResultSet
import java.time.Instant

/** An alert event joined with the listing facts a notification needs. */
data class Alert(
    val id: Long,
    val profileId: Long,
    val listingId: Long,
    val kind: String,
    val createdAt: Instant,
    val deliveredAt: Instant?,
    val address: String,
    val city: String?,
    val price: Double,
    val netMonthlyCost: Double?,
) {
    fun message(): String {
        val cost = netMonthlyCost?.let { "about $%,.0f/month after rent".format(it) } ?: "cost not yet analysed"
        val where = listOfNotNull(address, city).joinToString(", ")
        return when (kind) {
            AlertKinds.ENTERED_TOP_TEN -> "New top-10 house hack: $where, listed at ${"$%,.0f".format(price)}, $cost."
            else -> "HouseHack alert ($kind): $where, $cost."
        }
    }
}

object AlertKinds {
    const val ENTERED_TOP_TEN = "entered_top_10"
}

/**
 * The event log between the analyzer (publisher) and the notifier (consumer). Postgres is the message store:
 * events are durable, published at most once per (profile, listing, kind), and claimed by a conditional update
 * so two notifier threads or processes never deliver the same event.
 */
class AlertEventRepository(private val db: DatabaseTemplate) {

    /** Returns true when this is a new event, false when it was already published. */
    fun publish(profileId: Long, listingId: Long, kind: String): Boolean = db.update(
        "insert into alert_events (profile_id, listing_id, kind) values (?, ?, ?) on conflict (profile_id, listing_id, kind) do nothing",
        profileId, listingId, kind,
    ) == 1

    fun findUndelivered(limit: Int = 50): List<Alert> = db.query(
        "$SELECT where e.delivered_at is null order by e.id limit ?", limit, mapper = ::map,
    )

    fun recentForProfile(profileId: Long, limit: Int = 20): List<Alert> = db.query(
        "$SELECT where e.profile_id = ? order by e.id desc limit ?", profileId, limit, mapper = ::map,
    )

    /** Claims an event for delivery; returns false if another worker already has it. */
    fun claim(id: Long, at: Instant): Boolean =
        db.update("update alert_events set delivered_at = ? where id = ? and delivered_at is null", at, id) == 1

    /** Puts a claimed event back on the queue after a failed delivery so the next poll retries it. */
    fun release(id: Long): Int = db.update("update alert_events set delivered_at = null where id = ?", id)

    private fun map(rs: ResultSet) = Alert(
        id = rs.getLong("id"),
        profileId = rs.getLong("profile_id"),
        listingId = rs.getLong("listing_id"),
        kind = rs.getString("kind"),
        createdAt = rs.getTimestamp("created_at").toInstant(),
        deliveredAt = rs.getTimestamp("delivered_at")?.toInstant(),
        address = rs.getString("address"),
        city = rs.getString("city"),
        price = rs.getDouble("price"),
        netMonthlyCost = rs.getBigDecimal("net_monthly_cost")?.toDouble(),
    )

    private companion object {
        const val SELECT = """
            select e.id, e.profile_id, e.listing_id, e.kind, e.created_at, e.delivered_at,
                   l.address, l.city, l.price, a.net_monthly_cost
            from alert_events e
            join listings l on l.id = e.listing_id
            left join analyses a on a.listing_id = e.listing_id and a.profile_id = e.profile_id
        """
    }
}
