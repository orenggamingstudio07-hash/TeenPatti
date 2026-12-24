package org.teenpatti.server.publictable.bots.jhandu

import org.teenpatti.server.game.Engine
import org.teenpatti.server.game.RoundState
import org.teenpatti.server.game.SeatState

/**
 * Dedicated legal-action validator for Jhandu bot decisions.
 * Enforces Jhandu's `showUnlocked`, `showRequiresAllSeen`, and `sideshow` legality rules.
 */
internal object JhanduLegalActionValidator {
    fun filterLegalTurnActions(
        round: RoundState,
        seat: SeatState,
        actorIndex: Int,
        reportedLegal: List<String>,
    ): List<String> {
        val activeSeats = Engine.getActiveSeats(round)
        val activeCount = activeSeats.size
        val showUnlocked = round.variantState?.showUnlocked != false
        val allSeenHeadsUp = activeCount == 2 && activeSeats.all { it.seen }

        return reportedLegal.distinct().filter { action ->
            when (action) {
                "show" -> seat.seen && showUnlocked && allSeenHeadsUp
                "sideshow" -> seat.seen && showUnlocked && activeCount >= 3 && Engine.canRequestSideshow(round, seat, actorIndex)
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
