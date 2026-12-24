package org.teenpatti.server.publictable.bots.muflis

import org.teenpatti.server.common.RandomSource
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.sqrt

/**
 * Cryptographically-seeded random sampler (backed by [org.teenpatti.server.common.AppRandomSource] /
 * `java.security.SecureRandom` in production) with zero-mean Box-Muller noise.
 */
internal class MuflisRandomSelector(
    private val randomSource: RandomSource,
) {
    fun centeredNoise(scale: Double): Double {
        val u1 = randomSource.nextDouble().coerceIn(1e-6, 1.0 - 1e-6)
        val u2 = randomSource.nextDouble()
        val gaussian = sqrt(-2.0 * ln(u1)) * cos(2.0 * Math.PI * u2)
        return gaussian.coerceIn(-2.5, 2.5) * scale
    }

    fun selectWeighted(probabilities: Map<String, Double>, fallbackLegal: List<String>): String {
        if (probabilities.isEmpty()) {
            return fallbackLegal.firstOrNull() ?: "pack"
        }
        val total = probabilities.values.sum()
        if (total <= 0.0) {
            return fallbackLegal[randomSource.nextInt(fallbackLegal.size)]
        }
        val roll = randomSource.nextDouble() * total
        var cumulative = 0.0
        var last = probabilities.keys.first()
        for ((action, weight) in probabilities) {
            last = action
            cumulative += weight
            if (roll <= cumulative) {
                return action
            }
        }
        return last
    }
}
