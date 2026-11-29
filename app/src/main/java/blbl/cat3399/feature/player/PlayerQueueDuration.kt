package blbl.cat3399.feature.player

import kotlin.math.ceil

internal data class QueueTimeEstimate(
    val totalSec: Long,
    val remainingSec: Long,
    val totalIncomplete: Boolean,
    val remainingIncomplete: Boolean,
    val speed: Float,
)

internal class PlayerQueueDuration(
    durationsSec: List<Int>,
    index: Int,
) {
    private val currentSec = durationsSec[index]
    private val before = durationsSec.subList(0, index)
    private val after = durationsSec.subList(index + 1, durationsSec.size)
    private val beforeSec = before.sumOf { it.coerceAtLeast(0).toLong() }
    private val afterSec = after.sumOf { it.coerceAtLeast(0).toLong() }
    private val missingBefore = before.any { it <= 0 }
    private val missingAfter = after.any { it <= 0 }

    fun estimate(durationMs: Long, positionMs: Long, playbackSpeed: Float, hasMore: Boolean): QueueTimeEstimate {
        val currentMs = durationMs.takeIf { it > 0 } ?: currentSec.coerceAtLeast(0) * 1000L
        val position = positionMs.coerceAtLeast(0)
        val remainingMs = (currentMs - position).coerceAtLeast(0) + afterSec * 1000L
        // Keep a fully listed queue's total stable across episodes. Stream lengths can
        // differ slightly from the catalog and are authoritative for time still to play.
        val totalCurrentSec = currentSec.takeIf { it > 0 }?.toLong()
            ?: (if (currentMs > 0) currentMs else position) / 1000
        val speed = playbackSpeed.takeIf { it.isFinite() && it > 0 } ?: 1f
        val incomplete = currentMs <= 0 || missingAfter || hasMore
        return QueueTimeEstimate(
            totalSec = beforeSec + afterSec + totalCurrentSec,
            remainingSec = ceil(remainingMs / (1000.0 * speed)).toLong(),
            totalIncomplete = missingBefore || incomplete,
            remainingIncomplete = incomplete,
            speed = speed,
        )
    }
}
