package org.teenpatti.server.publictable.bots.muflis

import org.teenpatti.server.game.Engine
import org.teenpatti.server.game.RoundState
import org.teenpatti.server.game.SeatState

/**
 * Dedicated legal-action validator for Muflis bot decisions.
 * Guarantees the selected action is always strictly legal under current table & Muflis rules.
 */
internal object MuflisLegalActionValidator {
    fun filterLegalTurnActions(
        round: RoundState,
        seat: SeatState,
        actorIndex: Int,
        reportedLegal: List<String>,
    ): List<String> {
        val activeSeats = Engine.getActiveSeats(round)
        val activeCount = activeSeats.size
        val bothSeenHeadsUp = activeCount == 2 && activeSeats.all { it.seen }
        return reportedLegal.distinct().filter { action ->
            when (action) {
                "show" -> bothSeenHeadsUp && seat.seen
                "sideshow" -> seat.seen && activeCount >= 3 && Engine.canRequestSideshow(round, seat, actorIndex)
                "see" -> !seat.seen
                "blind" -> !seat.seen
                "chaal" -> seat.seen
                "raise" -> seat.seen
                "pack" -> true
                else -> false
            }
        }
    }

    fun ensureLegal(chosen: String, legalActions: List<String>): String {
        if (legalActions.contains(chosen)) {
            return chosen
        }
        return listOf("chaal", "blind", "see", "show", "sideshow", "raise", "pack")
            .firstOrNull { legalActions.contains(it) }
            ?: legalActions.firstOrNull()
            ?: "pack"
    }
}
