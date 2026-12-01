package io.initialcapacity.househack.wiring

import io.initialcapacity.househack.alerts.Alert
import io.initialcapacity.househack.alerts.AlertSender
import io.initialcapacity.househack.alerts.AlertSenders
import io.initialcapacity.househack.alerts.DeliverAlertWorker
import io.initialcapacity.househack.alerts.PendingAlertWorkFinder
import io.initialcapacity.househack.alerts.TopTenAlertPublisher
import io.initialcapacity.househack.analyzer.AnalyzeListingTask
import io.initialcapacity.househack.analyzer.AnalyzeListingWorker
import io.initialcapacity.househack.analyzer.ListingAnalyzer
import io.initialcapacity.househack.analyzer.ProgramRuleEngine
import io.initialcapacity.househack.analyzer.StaleAnalysisWorkFinder
import io.initialcapacity.househack.collector.CollectListingsWorker
import io.initialcapacity.househack.collector.FetchRentEstimatesWorker
import io.initialcapacity.househack.parcels.FloridaCadastralClient
import io.initialcapacity.househack.parcels.ImportParcelsWorker
import io.initialcapacity.househack.parcels.ParcelSource
import io.initialcapacity.househack.rentcast.RentCastClient
import io.initialcapacity.workflow.CollectorTask
import io.initialcapacity.workflow.DailyWorkFinder
import io.initialcapacity.workflow.SequentialWorker
import io.initialcapacity.workflow.WorkScheduler
import io.initialcapacity.workflow.Worker
import java.time.Clock
import java.time.ZoneOffset

/**
 * Builds the schedulers each process runs. Locally each app runs one set; on Render the web process runs all three
 * (RUN_WORKERS=collector,analyzer,notifier) so the free tier needs a single service.
 *
 * Event collaboration: the analyzer publishes "entered top 10" events to alert_events; the notifier consumes them.
 * Neither knows about the other; the event log is the only contract between them.
 */
object Workers {
    const val COLLECTOR = "collector"
    const val ANALYZER = "analyzer"
    const val NOTIFIER = "notifier"
    const val COUNTY = "Brevard"

    fun start(
        deps: Dependencies,
        names: Set<String>,
        rentCast: RentCastClient,
        clock: Clock = Clock.systemUTC(),
        parcelSource: ParcelSource = FloridaCadastralClient(),
        alertSender: AlertSender = AlertSenders.fromEnv(),
    ): List<WorkScheduler<*>> = names.map { name ->
        when (name) {
            COLLECTOR -> collector(deps, rentCast, clock, parcelSource)
            ANALYZER -> analyzer(deps, clock)
            NOTIFIER -> notifier(deps, alertSender, clock)
            else -> throw IllegalArgumentException("unknown worker set '$name'; expected $COLLECTOR, $ANALYZER or $NOTIFIER")
        }.also { it.start() }
    }

    /**
     * One daily pipeline, in dependency order: listings → parcel links (unit counts) → rent estimates → the slow
     * county-wide parcel sweep. Polled every 5 minutes; DailyWorkFinder runs it once per day and leases an in-flight run.
     */
    fun collector(deps: Dependencies, rentCast: RentCastClient, clock: Clock, parcelSource: ParcelSource): WorkScheduler<CollectorTask> {
        val pipeline: Worker<CollectorTask> = SequentialWorker(
            "daily-pipeline",
            listOf(
                CollectListingsWorker(rentCast, deps.listings, deps.budget, deps.profiles, clock),
                ImportParcelsWorker(parcelSource, deps.parcels, deps.listings, deps.profiles, link = true, sweep = false, name = "link-parcels"),
                FetchRentEstimatesWorker(rentCast, deps.listings, deps.rents, deps.parcels, deps.budget, clock),
                ImportParcelsWorker(parcelSource, deps.parcels, deps.listings, deps.profiles, link = false, sweep = true, name = "sweep-parcels"),
            ),
        )
        return WorkScheduler(DailyWorkFinder(clock), mutableListOf(pipeline), delay = 300)
    }

    fun analyzer(deps: Dependencies, clock: Clock): WorkScheduler<AnalyzeListingTask> {
        val year = clock.instant().atZone(ZoneOffset.UTC).year
        val engine = ProgramRuleEngine(deps.programRules.forYear(year, COUNTY).ifEmpty { deps.programRules.forYear(2026, COUNTY) })
        val publisher = TopTenAlertPublisher(deps.analyses, deps.alerts)
        val worker = AnalyzeListingWorker(
            ListingAnalyzer(engine), deps.listings, deps.parcels, deps.rents, deps.profiles, deps.analyses, publisher::onAnalyzed,
        )
        return WorkScheduler(StaleAnalysisWorkFinder(deps.listings, deps.profiles), mutableListOf(worker), delay = 60)
    }

    /** Consumes alert events every 30 seconds and delivers them (webhook if ALERT_WEBHOOK_URL is set, else the log). */
    fun notifier(deps: Dependencies, sender: AlertSender, clock: Clock): WorkScheduler<Alert> =
        WorkScheduler(PendingAlertWorkFinder(deps.alerts), mutableListOf(DeliverAlertWorker(deps.alerts, sender, clock)), delay = 30)
}
