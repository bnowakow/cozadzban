// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 https://bnowakowski.pl

package pl.bnowakowski.cozadzban.facebookimport

import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.springframework.context.ApplicationEventPublisher
import org.springframework.transaction.annotation.Propagation
import org.springframework.transaction.annotation.Transactional
import pl.bnowakowski.cozadzban.article.Article
import pl.bnowakowski.cozadzban.article.ArticleInput
import pl.bnowakowski.cozadzban.article.ArticleService
import pl.bnowakowski.cozadzban.article.ArticleUrlConflictException
import pl.bnowakowski.cozadzban.enrichment.EnrichmentException
import pl.bnowakowski.cozadzban.security.MachineToMachineProperties
import pl.bnowakowski.cozadzban.user.AppUser
import pl.bnowakowski.cozadzban.user.AppUserRepository
import pl.bnowakowski.cozadzban.user.Role
import java.time.Duration
import java.time.Instant

class FacebookArticleProposalServiceTest {
    private val proposalRepository: FacebookArticleProposalRepository = mock()
    private val runRepository: FacebookImportRunRepository = mock()
    private val articleService: ArticleService = mock()
    private val appUserRepository: AppUserRepository = mock()
    private val service = proposalService()

    private fun proposalService(eventPublisher: ApplicationEventPublisher? = null) = FacebookArticleProposalService(
        proposalRepository,
        runRepository,
        articleService,
        appUserRepository,
        MachineToMachineProperties(
            enabled = true,
            apiKey = "machine-key",
            principalEmail = "facebook-import-bot@cozadzban.pl",
        ),
        eventPublisher,
    )

    @Test
    fun `worker-facing write methods commit outside the long batch transaction`() {
        assertRequiresNew("submitBatch", FacebookProposalBatchRequest::class.java)
        assertRequiresNew("recordProgress", String::class.java, FacebookImportProgressRequest::class.java)
        assertRequiresNew("completeRun", String::class.java, FacebookImportRunCompletionRequest::class.java)
        assertRequiresNew("recordLoginRequired", String::class.java, FacebookImportLoginRequiredRequest::class.java)
        assertRequiresNew("terminateTimedOutRun", String::class.java, Duration::class.java, Instant::class.java)
        assertRequiresNew("terminateTimedOutRuns", Duration::class.java, Instant::class.java)
        assertRequiresNew("terminateAbandonedRunsOnStartup", Instant::class.java)
    }

    @Test
    fun `gzip text codec round trips proposal logs`() {
        val compressed = GzipTextCodec.compress("line one\nline two")

        assertFalse(compressed!!.toString(Charsets.UTF_8).contains("line one"))
        assertEquals("line one\nline two", GzipTextCodec.decompress(compressed))
    }

    @Test
    fun `submit batch skips articles that already exist`() {
        whenever(articleService.existsByUrl("https://example.com/existing")).thenReturn(true)

        val response = service.submitBatch(
            FacebookProposalBatchRequest(
                importRunId = "run-1",
                passIndex = 1,
                passCount = 1,
                proposals = listOf(
                    FacebookProposalSubmission(
                        candidateId = "candidate-1",
                        articleUrl = "https://example.com/existing",
                        facebookPostUrl = "https://www.facebook.com/source/posts/1",
                        language = "PL",
                        logs = "candidate logs",
                    ),
                ),
            ),
        )

        assertEquals(0, response.submitted)
        assertEquals(1, response.skippedExisting)
        verify(proposalRepository, never()).insert(any(), any(), any(), any(), any(), any(), any(), any(), anyOrNull())
        verify(runRepository).recordBatch("run-1", 1, 0, 1, null, 1, 1, FacebookImportType.SELENIUM)
    }

    @Test
    fun `submit batch updates seen timestamp for existing proposal without resetting decision`() {
        val existing = proposal(
            status = FacebookArticleProposalStatus.REJECTED,
            logsCompressed = GzipTextCodec.compress("old logs"),
        )
        whenever(articleService.existsByUrl("https://example.com/story")).thenReturn(false)
        whenever(proposalRepository.findByCanonicalArticleUrl("https://example.com/story")).thenReturn(existing)

        val response = service.submitBatch(
            FacebookProposalBatchRequest(
                importRunId = "run-2",
                passIndex = 1,
                passCount = 2,
                proposals = listOf(
                    FacebookProposalSubmission(
                        candidateId = "candidate-2",
                        articleUrl = "https://example.com/story",
                        facebookPostUrl = "https://www.facebook.com/source/posts/2",
                        language = "en",
                        logs = "new logs",
                    ),
                ),
            ),
        )

        assertEquals(0, response.submitted)
        assertEquals(1, response.skippedExisting)
        val logsCaptor = argumentCaptor<ByteArray>()
        verify(proposalRepository).updateSeen(
            eq(existing.id),
            eq("run-2"),
            eq("https://example.com/story"),
            eq("en"),
            eq("https://www.facebook.com/source/posts/2"),
            logsCaptor.capture(),
            eq(FacebookImportType.SELENIUM),
        )
        val logs = GzipTextCodec.decompress(logsCaptor.firstValue)
        assertTrue(logs.contains("old logs"))
        assertTrue(logs.contains("new logs"))
    }

    @Test
    fun `submit batch publishes event when new proposals are accepted`() {
        val publisher: ApplicationEventPublisher = mock()
        val eventingService = proposalService(publisher)
        whenever(articleService.existsByUrl("https://example.com/new-story")).thenReturn(false)
        whenever(proposalRepository.findByCanonicalArticleUrl("https://example.com/new-story")).thenReturn(null)
        whenever(proposalRepository.insert(any(), any(), any(), any(), any(), any(), any(), any(), anyOrNull())).thenReturn(
            proposal(status = null, logsCompressed = GzipTextCodec.compress("candidate logs")),
        )

        eventingService.submitBatch(
            FacebookProposalBatchRequest(
                importRunId = "run-event",
                passIndex = 2,
                passCount = 3,
                proposals = listOf(
                    FacebookProposalSubmission(
                        candidateId = "candidate-event",
                        articleUrl = "https://example.com/new-story",
                        facebookPostUrl = "https://www.facebook.com/source/posts/event",
                        language = "pl",
                        logs = "candidate logs",
                    ),
                ),
            ),
        )

        val eventCaptor = argumentCaptor<Any>()
        verify(publisher).publishEvent(eventCaptor.capture())
        val event = eventCaptor.firstValue as FacebookProposalBatchSubmittedEvent
        assertEquals("run-event", event.importRunId)
        assertEquals(2, event.passIndex)
        assertEquals(3, event.passCount)
        assertEquals(1, event.submitted)
        assertEquals(0, event.skippedExisting)
    }

    @Test
    fun `submit batch does not publish proposal event when all proposals are skipped`() {
        val publisher: ApplicationEventPublisher = mock()
        val eventingService = proposalService(publisher)
        whenever(articleService.existsByUrl("https://example.com/existing")).thenReturn(true)

        eventingService.submitBatch(
            FacebookProposalBatchRequest(
                importRunId = "run-skip",
                passIndex = 1,
                passCount = 1,
                proposals = listOf(
                    FacebookProposalSubmission(
                        candidateId = "candidate-skip",
                        articleUrl = "https://example.com/existing",
                        facebookPostUrl = "https://www.facebook.com/source/posts/skip",
                        language = "pl",
                        logs = "candidate logs",
                    ),
                ),
            ),
        )

        verify(publisher, never()).publishEvent(any<Any>())
    }

    @Test
    fun `recordProgress stores worker progress`() {
        val occurredAt = Instant.parse("2026-05-24T10:00:00Z")
        val request = FacebookImportProgressRequest(
            phase = "Sending proposals",
            phaseIndex = 8,
            phaseCount = 8,
            passIndex = 2,
            passCount = 3,
            matchedPostCount = 5,
            submittedCount = 2,
            skippedExistingCount = 1,
            failedCount = 0,
            occurredAt = occurredAt,
        )

        service.recordProgress("run-progress", request)

        verify(runRepository).recordProgress("run-progress", request)
    }

    @Test
    fun `apify progress requests serialize to remote-compatible api import type`() {
        val objectMapper = ObjectMapper().registerModule(JavaTimeModule())
        val json = objectMapper.writeValueAsString(
            FacebookImportProgressRequest(
                importType = FacebookImportType.APIFY,
                phase = "Collecting posts",
                phaseIndex = 6,
                phaseCount = 8,
            ),
        )

        assertTrue(json.contains("\"importType\":\"API\""))
        assertEquals("API", objectMapper.readTree(json).get("importType").asText())
    }

    @Test
    fun `completeRun publishes run completed event`() {
        val publisher: ApplicationEventPublisher = mock()
        val eventingService = proposalService(publisher)

        eventingService.completeRun(
            "run-complete",
            FacebookImportRunCompletionRequest(
                status = FacebookImportRunStatus.TERMINATED,
                discoveredCount = 7,
                submittedCount = 3,
                autoApprovedCount = 2,
                skippedExistingCount = 2,
                failedCount = 1,
                logs = "terminated by admin",
            ),
        )

        val eventCaptor = argumentCaptor<Any>()
        verify(publisher).publishEvent(eventCaptor.capture())
        val event = eventCaptor.firstValue as FacebookImportRunCompletedEvent
        assertEquals("run-complete", event.importRunId)
        assertEquals(FacebookImportRunStatus.TERMINATED, event.status)
        assertEquals(7, event.discoveredCount)
        assertEquals(3, event.submittedCount)
        assertEquals(2, event.autoApprovedCount)
        assertEquals(2, event.skippedExistingCount)
        assertEquals(1, event.failedCount)
    }

    @Test
    fun `completeRun publishes a credits exhausted event when Apify ran out of credit`() {
        val publisher: ApplicationEventPublisher = mock()

        proposalService(publisher).completeRun(
            "run-credits",
            FacebookImportRunCompletionRequest(
                status = FacebookImportRunStatus.FAILED,
                importType = FacebookImportType.APIFY,
                trigger = FacebookImportTrigger.SCHEDULED,
                failedCount = 1,
                statusDetail = "Facebook Apify import failed: Apify credits are exhausted",
                apifyCreditsExhausted = true,
                apifyRemainingUsd = java.math.BigDecimal("0.05"),
                apifyUsageCycleEndAt = Instant.parse("2026-11-26T23:59:59.999Z"),
            ),
        )

        val events = argumentCaptor<Any>()
        verify(publisher, org.mockito.kotlin.times(2)).publishEvent(events.capture())
        val event = events.allValues.filterIsInstance<FacebookApifyCreditsExhaustedEvent>().single()
        assertEquals("run-credits", event.importRunId)
        assertEquals(FacebookImportTrigger.SCHEDULED, event.trigger)
        assertEquals(java.math.BigDecimal("0.05"), event.remainingUsd)
        assertEquals(Instant.parse("2026-11-26T23:59:59.999Z"), event.cycleEndAt)
    }

    @Test
    fun `terminateTimedOutRun marks a single running import terminated`() {
        val timedOutAt = Instant.parse("2026-05-24T11:00:00Z")
        whenever(runRepository.terminateTimedOutRunningRun(any(), any(), any())).thenReturn(true)

        val terminated = service.terminateTimedOutRun("run-timeout", Duration.ofHours(1), timedOutAt)

        assertTrue(terminated)
        verify(runRepository).terminateTimedOutRunningRun(
            "run-timeout",
            timedOutAt,
            "Timed out after PT1H",
        )
    }

    @Test
    fun `terminateTimedOutRuns marks stale running imports terminated`() {
        val timedOutAt = Instant.parse("2026-05-24T11:00:00Z")
        whenever(runRepository.terminateTimedOutRunningRuns(any(), any(), any())).thenReturn(listOf("run-timeout"))

        val terminated = service.terminateTimedOutRuns(Duration.ofHours(1), timedOutAt)

        assertEquals(listOf("run-timeout"), terminated)
        verify(runRepository).terminateTimedOutRunningRuns(
            Instant.parse("2026-05-24T10:00:00Z"),
            timedOutAt,
            "Timed out after PT1H",
        )
    }

    @Test
    fun `terminateAbandonedRunsOnStartup marks orphaned running imports terminated`() {
        val startedAt = Instant.parse("2026-05-24T11:00:00Z")
        whenever(runRepository.terminateAbandonedRunningRuns(any(), any())).thenReturn(listOf("run-abandoned"))

        val terminated = service.terminateAbandonedRunsOnStartup(startedAt)

        assertEquals(listOf("run-abandoned"), terminated)
        verify(runRepository).terminateAbandonedRunningRuns(
            startedAt,
            "Interrupted by application restart before startup cleanup",
        )
    }

    @Test
    fun `recordLoginRequired publishes first login required event`() {
        val publisher: ApplicationEventPublisher = mock()
        val eventingService = proposalService(publisher)
        whenever(
            runRepository.recordLoginRequired(
                eq("run-login"),
                eq(FacebookImportTrigger.SCHEDULED),
                eq("https://www.facebook.com/profile"),
                any(),
            ),
        ).thenReturn(true)

        eventingService.recordLoginRequired(
            "run-login",
            FacebookImportLoginRequiredRequest(
                trigger = FacebookImportTrigger.SCHEDULED,
                profileUrl = "https://www.facebook.com/profile",
                detectedAt = Instant.parse("2026-05-24T10:00:00Z"),
            ),
        )

        val eventCaptor = argumentCaptor<Any>()
        verify(publisher).publishEvent(eventCaptor.capture())
        val event = eventCaptor.firstValue as FacebookImportLoginRequiredEvent
        assertEquals("run-login", event.importRunId)
        assertEquals(FacebookImportTrigger.SCHEDULED, event.trigger)
        assertEquals("https://www.facebook.com/profile", event.profileUrl)
    }

    @Test
    fun `recordLoginRequired suppresses duplicate login required event for same run`() {
        val publisher: ApplicationEventPublisher = mock()
        val eventingService = proposalService(publisher)
        whenever(runRepository.recordLoginRequired(any(), any(), any(), any())).thenReturn(false)

        eventingService.recordLoginRequired(
            "run-login",
            FacebookImportLoginRequiredRequest(
                trigger = FacebookImportTrigger.SCHEDULED,
                profileUrl = "https://www.facebook.com/profile",
            ),
        )

        verify(publisher, never()).publishEvent(any<Any>())
    }

    @Test
    fun `recordLoginRequired publishes timeout event under login required flow`() {
        val publisher: ApplicationEventPublisher = mock()
        val eventingService = proposalService(publisher)
        whenever(runRepository.recordLoginRequired(any(), any(), any(), any())).thenReturn(false)

        eventingService.recordLoginRequired(
            "run-login",
            FacebookImportLoginRequiredRequest(
                trigger = FacebookImportTrigger.SCHEDULED,
                profileUrl = "https://www.facebook.com/profile",
                detectedAt = Instant.parse("2026-05-24T10:03:00Z"),
                timedOut = true,
                timeoutMessage = "Facebook login was not detected within PT3M",
            ),
        )

        val eventCaptor = argumentCaptor<Any>()
        verify(publisher).publishEvent(eventCaptor.capture())
        val event = eventCaptor.firstValue as FacebookImportLoginTimedOutEvent
        assertEquals("run-login", event.importRunId)
        assertEquals(FacebookImportTrigger.SCHEDULED, event.trigger)
        assertEquals("https://www.facebook.com/profile", event.profileUrl)
        assertEquals("Facebook login was not detected within PT3M", event.timeoutMessage)
        assertEquals(Instant.parse("2026-05-24T10:03:00Z"), event.timedOutAt)
    }

    @Test
    fun `accept creates article as import bot and marks proposal accepted`() {
        val pending = proposal(status = null)
        val accepted = pending.copy(status = FacebookArticleProposalStatus.ACCEPTED, articleId = 99L)
        whenever(proposalRepository.findById(1L)).thenReturn(pending, accepted)
        whenever(appUserRepository.findByEmail("facebook-import-bot@cozadzban.pl")).thenReturn(
            AppUser(7L, "facebook-import-bot@cozadzban.pl", Role.USER),
        )
        whenever(articleService.create(any(), eq(7L))).thenReturn(
            Article(
                id = 99L,
                url = pending.canonicalArticleUrl,
                language = "pl",
                createdByUserId = 7L,
            ),
        )

        service.accept(1L, "PL", decidedByUserId = 3L)

        val inputCaptor = argumentCaptor<ArticleInput>()
        verify(articleService).create(inputCaptor.capture(), eq(7L))
        assertEquals(pending.canonicalArticleUrl, inputCaptor.firstValue.url)
        assertEquals("pl", inputCaptor.firstValue.language)
        verify(proposalRepository).markAccepted(eq(1L), eq(99L), eq(3L), eq("pl"), any(), eq("USER:3"), eq("manual_review"))
    }

    @Test
    fun `apify submit batch auto accepts a newly inserted proposal`() {
        whenever(articleService.existsByUrl("https://example.com/apify-story")).thenReturn(false, false)
        whenever(proposalRepository.findByCanonicalArticleUrl("https://example.com/apify-story")).thenReturn(null)
        whenever(proposalRepository.insert(any(), any(), any(), any(), any(), any(), any(), any(), anyOrNull())).thenReturn(
            proposal(status = null, importType = FacebookImportType.APIFY, importRunId = "run-apify"),
        )
        whenever(appUserRepository.findByEmail("facebook-import-bot@cozadzban.pl")).thenReturn(
            AppUser(7L, "facebook-import-bot@cozadzban.pl", Role.USER),
        )
        whenever(articleService.create(any(), eq(7L))).thenReturn(
            Article(
                id = 101L,
                url = "https://example.com/story",
                language = "pl",
                createdByUserId = 7L,
            ),
        )

        val response = service.submitBatch(
            FacebookProposalBatchRequest(
                importRunId = "run-apify",
                importType = FacebookImportType.APIFY,
                passIndex = 1,
                passCount = 1,
                proposals = listOf(
                    FacebookProposalSubmission(
                        candidateId = "candidate-apify",
                        articleUrl = "https://example.com/apify-story",
                        facebookPostUrl = "https://www.facebook.com/source/posts/apify",
                        language = "PL",
                        logs = "apify logs",
                    ),
                ),
            ),
        )

        assertEquals(1, response.submitted)
        assertEquals(0, response.skippedExisting)
        verify(proposalRepository).markAccepted(
            eq(1L),
            eq(101L),
            eq(7L),
            eq("pl"),
            any(),
            eq("APIFY_AUTO_ACCEPT"),
            eq("new_apify_proposal"),
        )
    }

    @Test
    fun `apify keeps other proposals when one article cannot be enriched`() {
        val blockedUrl = "https://www.telegraph.co.uk/story"
        val goodUrl = "https://example.com/story"
        whenever(proposalRepository.insert(any(), any(), any(), any(), any(), any(), any(), any(), anyOrNull()))
            .thenReturn(
                proposal(status = null, importType = FacebookImportType.APIFY, importRunId = "run-apify")
                    .copy(articleUrl = blockedUrl, canonicalArticleUrl = blockedUrl, guessedLanguage = "en"),
                proposal(status = null, importType = FacebookImportType.APIFY, importRunId = "run-apify")
                    .copy(id = 2L, articleUrl = goodUrl, canonicalArticleUrl = goodUrl, guessedLanguage = "en"),
            )
        whenever(appUserRepository.findByEmail("facebook-import-bot@cozadzban.pl")).thenReturn(
            AppUser(7L, "facebook-import-bot@cozadzban.pl", Role.USER),
        )
        whenever(articleService.create(any(), eq(7L)))
            .thenThrow(EnrichmentException("target returned HTTP 402", EnrichmentException.Reason.NON_2XX, 402))
            .thenReturn(Article(id = 102L, url = goodUrl, language = "en", createdByUserId = 7L))

        val response = service.submitBatch(
            FacebookProposalBatchRequest(
                importRunId = "run-apify",
                importType = FacebookImportType.APIFY,
                passIndex = 1,
                passCount = 1,
                proposals = listOf(
                    FacebookProposalSubmission("candidate-blocked", blockedUrl, "https://www.facebook.com/source/posts/blocked", "en", null),
                    FacebookProposalSubmission("candidate-good", goodUrl, "https://www.facebook.com/source/posts/good", "en", null),
                ),
            ),
        )

        assertEquals(2, response.submitted)
        assertEquals(1, response.failed)
        assertEquals(1, response.autoApproved)
        verify(proposalRepository).markFailed(eq(1L), eq(7L), eq("en"), any())
        verify(proposalRepository).markAccepted(eq(2L), eq(102L), eq(7L), eq("en"), any(), eq("APIFY_AUTO_ACCEPT"), eq("new_apify_proposal"))
    }

    @Test
    fun `apify submit batch auto accepts matching pending selenium proposal`() {
        val existing = proposal(status = null, importType = FacebookImportType.SELENIUM)
        whenever(articleService.existsByUrl("https://example.com/story")).thenReturn(false, false)
        whenever(proposalRepository.findByCanonicalArticleUrl("https://example.com/story")).thenReturn(existing)
        whenever(appUserRepository.findByEmail("facebook-import-bot@cozadzban.pl")).thenReturn(
            AppUser(7L, "facebook-import-bot@cozadzban.pl", Role.USER),
        )
        whenever(articleService.create(any(), eq(7L))).thenReturn(
            Article(
                id = 102L,
                url = "https://example.com/story",
                language = "en",
                createdByUserId = 7L,
            ),
        )

        val response = service.submitBatch(
            FacebookProposalBatchRequest(
                importRunId = "run-apify-match",
                importType = FacebookImportType.APIFY,
                passIndex = 1,
                passCount = 1,
                proposals = listOf(
                    FacebookProposalSubmission(
                        candidateId = "candidate-match",
                        articleUrl = "https://example.com/story",
                        facebookPostUrl = "https://www.facebook.com/source/posts/apify-match",
                        language = "EN",
                        logs = "apify match logs",
                    ),
                ),
            ),
        )

        assertEquals(0, response.submitted)
        assertEquals(1, response.skippedExisting)
        verify(proposalRepository).updateSeen(
            eq(existing.id),
            eq("run-apify-match"),
            eq("https://example.com/story"),
            eq("en"),
            eq("https://www.facebook.com/source/posts/apify-match"),
            any(),
            eq(FacebookImportType.APIFY),
        )
        verify(proposalRepository).markAccepted(
            eq(1L),
            eq(102L),
            eq(7L),
            eq("en"),
            any(),
            eq("APIFY_AUTO_ACCEPT"),
            eq("matched_pending_selenium_proposal"),
        )
    }

    @Test
    fun `apify submit batch does not auto accept previously rejected proposal`() {
        val existing = proposal(status = FacebookArticleProposalStatus.REJECTED, importType = FacebookImportType.SELENIUM)
        whenever(articleService.existsByUrl("https://example.com/story")).thenReturn(false)
        whenever(proposalRepository.findByCanonicalArticleUrl("https://example.com/story")).thenReturn(existing)

        val response = service.submitBatch(
            FacebookProposalBatchRequest(
                importRunId = "run-apify-rejected",
                importType = FacebookImportType.APIFY,
                passIndex = 1,
                passCount = 1,
                proposals = listOf(
                    FacebookProposalSubmission(
                        candidateId = "candidate-rejected",
                        articleUrl = "https://example.com/story",
                        facebookPostUrl = "https://www.facebook.com/source/posts/apify-rejected",
                        language = "EN",
                        logs = "apify rejected logs",
                    ),
                ),
            ),
        )

        assertEquals(0, response.submitted)
        assertEquals(1, response.skippedExisting)
        verify(proposalRepository).updateSeen(
            eq(existing.id),
            eq("run-apify-rejected"),
            eq("https://example.com/story"),
            eq("en"),
            eq("https://www.facebook.com/source/posts/apify-rejected"),
            any(),
            eq(FacebookImportType.APIFY),
        )
        verify(proposalRepository, never()).markAccepted(any(), any(), any(), any(), any(), any(), any())
    }

    @Test
    fun `apify retries a failed proposal after one day`() {
        val existing = proposal(status = FacebookArticleProposalStatus.FAILED, importType = FacebookImportType.APIFY)
            .copy(decidedAt = Instant.now().minus(Duration.ofHours(25)))
        whenever(articleService.existsByUrl(existing.canonicalArticleUrl)).thenReturn(false, false)
        whenever(proposalRepository.findByCanonicalArticleUrl(existing.canonicalArticleUrl)).thenReturn(existing)
        whenever(appUserRepository.findByEmail("facebook-import-bot@cozadzban.pl")).thenReturn(
            AppUser(7L, "facebook-import-bot@cozadzban.pl", Role.USER),
        )
        whenever(articleService.create(any(), eq(7L))).thenReturn(
            Article(id = 103L, url = existing.canonicalArticleUrl, language = "pl", createdByUserId = 7L),
        )

        val response = service.submitBatch(
            FacebookProposalBatchRequest(
                importRunId = "run-apify-retry",
                importType = FacebookImportType.APIFY,
                passIndex = 1,
                passCount = 1,
                proposals = listOf(
                    FacebookProposalSubmission("candidate-retry", existing.articleUrl, existing.facebookPostUrl, "pl", null),
                ),
            ),
        )

        assertEquals(0, response.submitted)
        assertEquals(0, response.skippedExisting)
        assertEquals(1, response.autoApproved)
        verify(proposalRepository).markAccepted(
            eq(existing.id), eq(103L), eq(7L), eq("pl"), any(), eq("APIFY_AUTO_ACCEPT"), eq("retry_failed_proposal"),
        )
    }

    @Test
    fun `apify waits one day before retrying a failed proposal`() {
        val existing = proposal(status = FacebookArticleProposalStatus.FAILED, importType = FacebookImportType.APIFY)
            .copy(decidedAt = Instant.now().minus(Duration.ofHours(1)))
        whenever(articleService.existsByUrl(existing.canonicalArticleUrl)).thenReturn(false)
        whenever(proposalRepository.findByCanonicalArticleUrl(existing.canonicalArticleUrl)).thenReturn(existing)

        val response = service.submitBatch(
            FacebookProposalBatchRequest(
                importRunId = "run-apify-too-soon",
                importType = FacebookImportType.APIFY,
                passIndex = 1,
                passCount = 1,
                proposals = listOf(
                    FacebookProposalSubmission("candidate-retry", existing.articleUrl, existing.facebookPostUrl, "pl", null),
                ),
            ),
        )

        assertEquals(1, response.skippedExisting)
        assertEquals(0, response.failed)
        verify(articleService, never()).create(any(), any())
    }

    @Test
    fun `failed accept marks proposal failed`() {
        val pending = proposal(status = null)
        whenever(proposalRepository.findById(1L)).thenReturn(pending)
        whenever(appUserRepository.findByEmail("facebook-import-bot@cozadzban.pl")).thenReturn(
            AppUser(7L, "facebook-import-bot@cozadzban.pl", Role.USER),
        )
        whenever(articleService.create(any(), eq(7L))).thenThrow(IllegalArgumentException("boom"))

        val failure = runCatching { service.accept(1L, "en", decidedByUserId = 3L) }.exceptionOrNull()

        assertTrue(failure is IllegalArgumentException)
        verify(proposalRepository).markFailed(eq(1L), eq(3L), eq("en"), any())
    }

    @Test
    fun `bulk retry cannot accept a proposal that is no longer failed`() {
        whenever(proposalRepository.findById(1L)).thenReturn(proposal(status = FacebookArticleProposalStatus.REJECTED))

        val failure = runCatching { service.retryFailed(1L, decidedByUserId = 3L) }.exceptionOrNull()

        assertTrue(failure is IllegalArgumentException)
        verify(articleService, never()).create(any(), any())
    }

    @Test
    fun `retry of stale Apify preview link uses the accepted link from the same Facebook post`() {
        val failedPreview = proposal(
            status = FacebookArticleProposalStatus.FAILED,
            importType = FacebookImportType.APIFY,
        ).copy(articleUrl = "https://patreon.com/coffeezilla", canonicalArticleUrl = "https://patreon.com/coffeezilla")
        val acceptedVideo = failedPreview.copy(
            id = 2L,
            articleUrl = "https://youtu.be/W4PIkmjwGsQ",
            canonicalArticleUrl = "https://youtu.be/W4PIkmjwGsQ",
            status = FacebookArticleProposalStatus.ACCEPTED,
            articleId = 755L,
        )
        val resolved = failedPreview.copy(status = FacebookArticleProposalStatus.ALREADY_EXISTS)
        whenever(proposalRepository.findById(1L)).thenReturn(failedPreview, resolved)
        whenever(proposalRepository.findAcceptedFromSamePost(1L, "run-1", failedPreview.facebookPostUrl!!))
            .thenReturn(acceptedVideo)
        whenever(articleService.existsByUrl(acceptedVideo.canonicalArticleUrl)).thenReturn(true)

        val result = service.retryFailed(1L, decidedByUserId = 3L)

        assertEquals(FacebookArticleProposalStatus.ALREADY_EXISTS, result.status)
        verify(proposalRepository).markAlreadyExists(eq(1L), eq(3L), eq("pl"), any())
        verify(articleService, never()).create(any(), any())
    }

    @Test
    fun acceptMarksProposalAlreadyExistsWhenArticleUrlAlreadyExists() {
        val pending = proposal(status = null)
        val alreadyExists = pending.copy(status = FacebookArticleProposalStatus.ALREADY_EXISTS)
        whenever(proposalRepository.findById(1L)).thenReturn(pending, alreadyExists)
        whenever(articleService.existsByUrl(pending.canonicalArticleUrl)).thenReturn(true)

        val updated = service.accept(1L, "pl", decidedByUserId = 3L)

        assertEquals(FacebookArticleProposalStatus.ALREADY_EXISTS, updated.status)
        verify(articleService, never()).create(any(), any())
        verify(proposalRepository).markAlreadyExists(eq(1L), eq(3L), eq("pl"), any())
        verify(proposalRepository, never()).markFailed(any(), any(), any(), any())
    }

    @Test
    fun acceptMarksProposalAlreadyExistsWhenArticleCreateFindsDuplicateContent() {
        val pending = proposal(status = null)
        val alreadyExists = pending.copy(status = FacebookArticleProposalStatus.ALREADY_EXISTS)
        whenever(proposalRepository.findById(1L)).thenReturn(pending, alreadyExists)
        whenever(articleService.existsByUrl(pending.canonicalArticleUrl)).thenReturn(false)
        whenever(appUserRepository.findByEmail("facebook-import-bot@cozadzban.pl")).thenReturn(
            AppUser(7L, "facebook-import-bot@cozadzban.pl", Role.USER),
        )
        whenever(articleService.create(any(), eq(7L))).thenThrow(
            ArticleUrlConflictException("https://www.facebook.com/photo/?fbid=1034426882475669&set=a.233575262560839"),
        )

        val updated = service.accept(1L, "pl", decidedByUserId = 3L)

        assertEquals(FacebookArticleProposalStatus.ALREADY_EXISTS, updated.status)
        verify(proposalRepository).markAlreadyExists(eq(1L), eq(3L), eq("pl"), any())
        verify(proposalRepository, never()).markFailed(any(), any(), any(), any())
    }

    private fun proposal(
        status: FacebookArticleProposalStatus?,
        logsCompressed: ByteArray? = null,
        importType: FacebookImportType = FacebookImportType.SELENIUM,
        importRunId: String = "run-1",
    ): FacebookArticleProposal =
        FacebookArticleProposal(
            id = 1L,
            candidateId = "candidate-1",
            importRunId = importRunId,
            importType = importType,
            articleUrl = "https://example.com/story",
            canonicalArticleUrl = "https://example.com/story",
            facebookPostUrl = "https://www.facebook.com/source/posts/1",
            guessedLanguage = "pl",
            correctedLanguage = null,
            status = status,
            articleId = null,
            decidedByUserId = null,
            decidedAt = null,
            acceptedBy = null,
            acceptedAt = null,
            acceptedReason = null,
            submittedAt = Instant.parse("2026-05-24T10:00:00Z"),
            lastSeenAt = Instant.parse("2026-05-24T10:00:00Z"),
            logsCompressed = logsCompressed,
        )

    private fun assertRequiresNew(methodName: String, vararg parameterTypes: Class<*>) {
        val transactional = FacebookArticleProposalService::class.java
            .getDeclaredMethod(methodName, *parameterTypes)
            .getAnnotation(Transactional::class.java)

        assertEquals(Propagation.REQUIRES_NEW, transactional?.propagation)
    }
}
