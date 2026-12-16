package org.teenpatti.server.platform

import jakarta.annotation.PostConstruct
import jakarta.annotation.PreDestroy
import org.springframework.stereotype.Component
import org.teenpatti.server.common.GameEventLog
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

@Component
internal class PlatformCreditRetryScheduler(
    private val platformWalletService: PlatformWalletService,
    private val scheduledExecutorService: ScheduledExecutorService,
) {
    private var retryFuture: ScheduledFuture<*>? = null

    @PostConstruct
    fun start() {
        if (!platformWalletService.enabled()) {
            return
        }
        retryFuture =
            scheduledExecutorService.scheduleWithFixedDelay(
                {
                    try {
                        platformWalletService.retryPendingCredits(25)
                    } catch (error: Exception) {
                        GameEventLog.error("wallet_pending_credit_worker_failed", error)
                    }
                },
                RETRY_INTERVAL_SECONDS,
                RETRY_INTERVAL_SECONDS,
                TimeUnit.SECONDS,
            )
    }

    @PreDestroy
    fun stop() {
        retryFuture?.cancel(false)
        retryFuture = null
    }

    private companion object {
        const val RETRY_INTERVAL_SECONDS = 15L
    }
}
