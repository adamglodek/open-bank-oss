// SPDX-License-Identifier: Apache-2.0
// Copyright (c) OpenBank contributors. Licensed under the Apache License, Version 2.0.
// See LICENSE in the repository root or https://www.apache.org/licenses/LICENSE-2.0 for details.

package com.openbank.onboarding.infrastructure.scheduler

import com.openbank.libs.observability.DomainMetrics
import com.openbank.libs.observability.WorkflowLivenessRecorder
import com.openbank.onboarding.application.usecase.OnboardingDraftService
import io.quarkus.runtime.StartupEvent
import io.quarkus.scheduler.Scheduled
import jakarta.enterprise.context.ApplicationScoped
import jakarta.enterprise.event.Observes
import org.jboss.logging.Logger
import java.time.Duration

/** Deletes unfinished sign-ups after `openbank.onboarding.drafts.retention` without a change. */
@ApplicationScoped
class ExpiredDraftCleaner(private val drafts: OnboardingDraftService, private val domainMetrics: DomainMetrics) {

    private var liveness: WorkflowLivenessRecorder? = null

    fun registerLiveness(@Observes @Suppress("UNUSED_PARAMETER") event: StartupEvent) {
        liveness = domainMetrics.registerWorkflowLiveness(WORKFLOW_NAME, Duration.ofHours(1))
    }

    @Scheduled(cron = "{openbank.onboarding.drafts.cleanup-cron}", identity = WORKFLOW_NAME)
    suspend fun deleteExpired() {
        val deleted = drafts.deleteExpired()
        liveness?.recordSuccess()
        if (deleted > 0) LOG.infof("Deleted %d expired onboarding drafts", deleted)
    }

    private companion object {
        val LOG: Logger = Logger.getLogger(ExpiredDraftCleaner::class.java)
        const val WORKFLOW_NAME = "onboarding-expired-draft-cleanup"
    }
}
