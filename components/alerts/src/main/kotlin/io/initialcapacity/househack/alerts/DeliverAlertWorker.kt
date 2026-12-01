package io.initialcapacity.househack.alerts

import io.initialcapacity.workflow.WorkFinder
import io.initialcapacity.workflow.Worker
import org.slf4j.LoggerFactory
import java.time.Clock

/** Consumer side: the notifier's queue is the undelivered rows in alert_events. */
class PendingAlertWorkFinder(private val events: AlertEventRepository) : WorkFinder<Alert> {
    private val logger = LoggerFactory.getLogger(this.javaClass)

    override fun findRequested(name: String): List<Alert> = events.findUndelivered()

    override fun markCompleted(info: Alert) {
        logger.debug("alert {} handled", info.id)
    }
}

/**
 * Claims each event before sending, so overlapping polls or a second notifier process can't send it twice.
 * A failed send releases the claim and the next poll retries it (at-least-once on failure, never duplicated on success).
 */
class DeliverAlertWorker(
    private val events: AlertEventRepository,
    private val sender: AlertSender,
    private val clock: Clock = Clock.systemUTC(),
    override val name: String = "alert-notifier",
) : Worker<Alert> {
    private val logger = LoggerFactory.getLogger(this.javaClass)

    override fun execute(task: Alert) {
        if (!events.claim(task.id, clock.instant())) return
        try {
            sender.send(task)
            logger.info("delivered alert {} for listing {}", task.id, task.listingId)
        } catch (e: Exception) {
            events.release(task.id)
            throw e
        }
    }
}
