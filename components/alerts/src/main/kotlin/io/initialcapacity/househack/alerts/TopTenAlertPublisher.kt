package io.initialcapacity.househack.alerts

import io.initialcapacity.househack.listings.Analysis
import io.initialcapacity.househack.listings.AnalysisRepository
import org.slf4j.LoggerFactory

/**
 * Publisher side of the event collaboration. The analyzer calls [onAnalyzed] after saving each analysis; when the
 * listing now ranks in the profile's top [topN], an event goes on the log. The analyzer never knows who consumes it.
 */
class TopTenAlertPublisher(
    private val analyses: AnalysisRepository,
    private val events: AlertEventRepository,
    private val topN: Int = 10,
) {
    private val logger = LoggerFactory.getLogger(this.javaClass)

    fun onAnalyzed(analysis: Analysis) {
        val top = analyses.rankedForProfile(analysis.profileId).take(topN).map { (a, _) -> a.listingId }
        if (analysis.listingId in top && events.publish(analysis.profileId, analysis.listingId, AlertKinds.ENTERED_TOP_TEN)) {
            logger.info("published {} for listing {}", AlertKinds.ENTERED_TOP_TEN, analysis.listingId)
        }
    }
}
