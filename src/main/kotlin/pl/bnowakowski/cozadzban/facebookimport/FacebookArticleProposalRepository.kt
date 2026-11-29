// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 https://bnowakowski.pl

package pl.bnowakowski.cozadzban.facebookimport

import org.springframework.jdbc.core.RowMapper
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate
import org.springframework.stereotype.Repository
import java.sql.Timestamp
import java.math.BigDecimal
import java.time.Instant

@Repository
class FacebookImportRunRepository(
    private val jdbc: NamedParameterJdbcTemplate,
) {
    fun apifyCostSummarySince(since: Instant): ApifyCostSummary =
        jdbc.queryForObject(
            """
                SELECT COUNT(*) AS run_count,
                       COALESCE(SUM(apify_cost_usd), 0) AS total_cost_usd,
                       COUNT(*) FILTER (WHERE import_trigger IN ('SCHEDULED', 'WORKER_STARTUP')) AS automatic_run_count,
                       COALESCE(SUM(apify_cost_usd) FILTER (WHERE import_trigger IN ('SCHEDULED', 'WORKER_STARTUP')), 0)
                           AS automatic_cost_usd
                  FROM facebook_import_run
                 WHERE import_type = :importType
                   AND started_at >= :since
                   AND apify_cost_usd IS NOT NULL
            """.trimIndent(),
            mapOf("importType" to FacebookImportType.APIFY.name, "since" to Timestamp.from(since)),
        ) { rs, _ ->
            ApifyCostSummary(
                runCount = rs.getInt("run_count"),
                totalCostUsd = rs.getBigDecimal("total_cost_usd"),
                automaticRunCount = rs.getInt("automatic_run_count"),
                automaticCostUsd = rs.getBigDecimal("automatic_cost_usd"),
            )
        } ?: ApifyCostSummary()

    fun recordBatch(
        importRunId: String,
        discoveredCount: Int,
        submittedCount: Int,
        skippedExistingCount: Int,
        logsCompressed: ByteArray?,
        passIndex: Int = 0,
        passCount: Int = 0,
        importType: FacebookImportType = FacebookImportType.SELENIUM,
        trigger: FacebookImportTrigger = FacebookImportTrigger.MANUAL,
    ) {
        jdbc.update(
            """
                INSERT INTO facebook_import_run(
                    import_run_id, import_type, import_trigger, status, discovered_count, submitted_count,
                    skipped_existing_count, current_pass_index, pass_count,
                    phase, status_detail, phase_index, phase_count, last_status_at, summary_logs_compressed
                )
                VALUES (
                    :importRunId, :importType, :trigger, 'RUNNING', :discoveredCount, :submittedCount,
                    :skippedExistingCount, :passIndex, :passCount, :phase, NULL, :phaseIndex, :phaseCount, now(), :logsCompressed
                )
                ON CONFLICT (import_run_id) DO UPDATE
                   SET import_type = :importType,
                       import_trigger = COALESCE(facebook_import_run.import_trigger, :trigger),
                       discovered_count = facebook_import_run.discovered_count + :discoveredCount,
                       submitted_count = facebook_import_run.submitted_count + :submittedCount,
                       skipped_existing_count = facebook_import_run.skipped_existing_count + :skippedExistingCount,
                       current_pass_index = CASE
                           WHEN facebook_import_run.finished_at IS NULL THEN :passIndex
                           ELSE facebook_import_run.current_pass_index
                       END,
                       pass_count = CASE
                           WHEN facebook_import_run.finished_at IS NULL THEN :passCount
                           ELSE facebook_import_run.pass_count
                       END,
                       phase = CASE
                           WHEN facebook_import_run.finished_at IS NULL THEN :phase
                           ELSE facebook_import_run.phase
                       END,
                       status_detail = CASE
                           WHEN facebook_import_run.finished_at IS NULL THEN NULL
                           ELSE facebook_import_run.status_detail
                       END,
                       phase_index = CASE
                           WHEN facebook_import_run.finished_at IS NULL THEN :phaseIndex
                           ELSE facebook_import_run.phase_index
                       END,
                       phase_count = CASE
                           WHEN facebook_import_run.finished_at IS NULL THEN :phaseCount
                           ELSE facebook_import_run.phase_count
                       END,
                       last_status_at = CASE
                           WHEN facebook_import_run.finished_at IS NULL THEN now()
                           ELSE facebook_import_run.last_status_at
                       END,
                       summary_logs_compressed = COALESCE(:logsCompressed, facebook_import_run.summary_logs_compressed)
            """.trimIndent(),
            MapSqlParameterSource()
                .addValue("importRunId", importRunId)
                .addValue("importType", importType.name)
                .addValue("trigger", trigger.name)
                .addValue("discoveredCount", discoveredCount.coerceAtLeast(0))
                .addValue("submittedCount", submittedCount.coerceAtLeast(0))
                .addValue("skippedExistingCount", skippedExistingCount.coerceAtLeast(0))
                .addValue("passIndex", passIndex.coerceAtLeast(0))
                .addValue("passCount", passCount.coerceAtLeast(0))
                .addValue("phase", FacebookImportProgressPhase.SENDING_PROPOSALS.label)
                .addValue("phaseIndex", FacebookImportProgressPhase.SENDING_PROPOSALS.phaseIndex)
                .addValue("phaseCount", FACEBOOK_IMPORT_PROGRESS_PHASE_COUNT)
                .addValue("logsCompressed", logsCompressed),
        )
    }

    fun recordProgress(importRunId: String, request: FacebookImportProgressRequest) {
        jdbc.update(
            """
                INSERT INTO facebook_import_run(
                    import_run_id, import_type, import_trigger, status, discovered_count, submitted_count,
                    skipped_existing_count, failed_count, current_pass_index, pass_count,
                    phase, status_detail, phase_index, phase_count, last_status_at
                )
                VALUES (
                    :importRunId, :importType, :trigger, 'RUNNING', :matchedPostCount, :submittedCount,
                    :skippedExistingCount, :failedCount, :passIndex, :passCount,
                    :phase, :statusDetail, :phaseIndex, :phaseCount, :occurredAt
                )
                ON CONFLICT (import_run_id) DO UPDATE
                   SET import_type = :importType,
                       import_trigger = COALESCE(facebook_import_run.import_trigger, :trigger),
                       status = CASE
                           WHEN facebook_import_run.finished_at IS NULL THEN 'RUNNING'
                           ELSE facebook_import_run.status
                       END,
                       discovered_count = GREATEST(facebook_import_run.discovered_count, :matchedPostCount),
                       submitted_count = GREATEST(facebook_import_run.submitted_count, :submittedCount),
                       skipped_existing_count = GREATEST(facebook_import_run.skipped_existing_count, :skippedExistingCount),
                       failed_count = GREATEST(facebook_import_run.failed_count, :failedCount),
                       current_pass_index = CASE
                           WHEN facebook_import_run.finished_at IS NULL THEN :passIndex
                           ELSE facebook_import_run.current_pass_index
                       END,
                       pass_count = CASE
                           WHEN facebook_import_run.finished_at IS NULL THEN :passCount
                           ELSE facebook_import_run.pass_count
                       END,
                       phase = CASE
                           WHEN facebook_import_run.finished_at IS NULL THEN :phase
                           ELSE facebook_import_run.phase
                       END,
                       status_detail = CASE
                           WHEN facebook_import_run.finished_at IS NULL THEN :statusDetail
                           ELSE facebook_import_run.status_detail
                       END,
                       phase_index = CASE
                           WHEN facebook_import_run.finished_at IS NULL THEN :phaseIndex
                           ELSE facebook_import_run.phase_index
                       END,
                       phase_count = CASE
                           WHEN facebook_import_run.finished_at IS NULL THEN :phaseCount
                           ELSE facebook_import_run.phase_count
                       END,
                       last_status_at = CASE
                           WHEN facebook_import_run.finished_at IS NULL THEN :occurredAt
                           ELSE facebook_import_run.last_status_at
                       END
            """.trimIndent(),
            MapSqlParameterSource()
                .addValue("importRunId", importRunId)
                .addValue("importType", request.importType.name)
                .addValue("trigger", request.trigger.name)
                .addValue("matchedPostCount", request.matchedPostCount.coerceAtLeast(0))
                .addValue("submittedCount", request.submittedCount.coerceAtLeast(0))
                .addValue("skippedExistingCount", request.skippedExistingCount.coerceAtLeast(0))
                .addValue("failedCount", request.failedCount.coerceAtLeast(0))
                .addValue("passIndex", request.passIndex.coerceAtLeast(0))
                .addValue("passCount", request.passCount.coerceAtLeast(0))
                .addValue("phase", request.phase.trim().ifBlank { "Running" })
                .addValue("statusDetail", request.detail?.trim()?.takeIf { it.isNotEmpty() })
                .addValue("phaseIndex", request.phaseIndex.coerceAtLeast(0))
                .addValue("phaseCount", request.phaseCount.coerceAtLeast(0))
                .addValue("occurredAt", Timestamp.from(request.occurredAt)),
        )
    }

    fun complete(
        importRunId: String,
        status: FacebookImportRunStatus,
        discoveredCount: Int,
        submittedCount: Int,
        skippedExistingCount: Int,
        failedCount: Int,
        statusDetail: String?,
        logsCompressed: ByteArray?,
        importType: FacebookImportType = FacebookImportType.SELENIUM,
        trigger: FacebookImportTrigger = FacebookImportTrigger.MANUAL,
        apifyActorRunId: String? = null,
        apifyCostUsd: BigDecimal? = null,
    ) {
        require(apifyCostUsd == null || apifyCostUsd >= BigDecimal.ZERO) { "Apify cost must be nonnegative" }
        jdbc.update(
            """
                INSERT INTO facebook_import_run(
                    import_run_id, import_type, import_trigger, status, finished_at, discovered_count, submitted_count,
                    skipped_existing_count, failed_count, phase, status_detail, phase_index,
                    phase_count, last_status_at, summary_logs_compressed, apify_actor_run_id, apify_cost_usd
                )
                VALUES (
                    :importRunId, :importType, :trigger, :status, now(), :discoveredCount, :submittedCount,
                    :skippedExistingCount, :failedCount, :phase, :statusDetail, :phaseIndex,
                    :phaseCount, now(), :logsCompressed, :apifyActorRunId, :apifyCostUsd
                )
                ON CONFLICT (import_run_id) DO UPDATE
                   SET import_type = :importType,
                       import_trigger = COALESCE(facebook_import_run.import_trigger, :trigger),
                       status = CASE
                           WHEN facebook_import_run.finished_at IS NULL THEN :status
                           ELSE facebook_import_run.status
                       END,
                       finished_at = COALESCE(facebook_import_run.finished_at, now()),
                       discovered_count = GREATEST(facebook_import_run.discovered_count, :discoveredCount),
                       submitted_count = GREATEST(facebook_import_run.submitted_count, :submittedCount),
                       skipped_existing_count = GREATEST(facebook_import_run.skipped_existing_count, :skippedExistingCount),
                       failed_count = GREATEST(facebook_import_run.failed_count, :failedCount),
                       phase = CASE
                           WHEN facebook_import_run.finished_at IS NULL THEN :phase
                           ELSE facebook_import_run.phase
                       END,
                       status_detail = CASE
                           WHEN facebook_import_run.finished_at IS NULL THEN :statusDetail
                           ELSE facebook_import_run.status_detail
                       END,
                       phase_index = CASE
                           WHEN facebook_import_run.finished_at IS NULL THEN :phaseIndex
                           ELSE facebook_import_run.phase_index
                       END,
                       phase_count = CASE
                           WHEN facebook_import_run.finished_at IS NULL THEN :phaseCount
                           ELSE facebook_import_run.phase_count
                       END,
                       last_status_at = CASE
                           WHEN facebook_import_run.finished_at IS NULL THEN now()
                           ELSE facebook_import_run.last_status_at
                       END,
                       summary_logs_compressed = COALESCE(:logsCompressed, facebook_import_run.summary_logs_compressed),
                       apify_actor_run_id = COALESCE(:apifyActorRunId, facebook_import_run.apify_actor_run_id),
                       apify_cost_usd = COALESCE(:apifyCostUsd, facebook_import_run.apify_cost_usd)
            """.trimIndent(),
            MapSqlParameterSource()
                .addValue("importRunId", importRunId)
                .addValue("importType", importType.name)
                .addValue("trigger", trigger.name)
                .addValue("status", status.name)
                .addValue("discoveredCount", discoveredCount.coerceAtLeast(0))
                .addValue("submittedCount", submittedCount.coerceAtLeast(0))
                .addValue("skippedExistingCount", skippedExistingCount.coerceAtLeast(0))
                .addValue("failedCount", failedCount.coerceAtLeast(0))
                .addValue("statusDetail", statusDetail?.trim()?.takeIf { it.isNotEmpty() })
                .addValue("phase", terminalPhase(status))
                .addValue("phaseIndex", FACEBOOK_IMPORT_PROGRESS_PHASE_COUNT)
                .addValue("phaseCount", FACEBOOK_IMPORT_PROGRESS_PHASE_COUNT)
                .addValue("logsCompressed", logsCompressed)
                .addValue("apifyActorRunId", apifyActorRunId)
                .addValue("apifyCostUsd", apifyCostUsd),
        )
    }

    fun recordLoginRequired(
        importRunId: String,
        trigger: FacebookImportTrigger,
        profileUrl: String,
        detectedAt: Instant,
    ): Boolean {
        val updated = jdbc.queryForObject(
            """
                INSERT INTO facebook_import_run(
                    import_run_id, status, login_required_first_at, login_required_last_at,
                    login_required_count, login_required_trigger, login_required_profile_url,
                    phase, status_detail, phase_index, phase_count, last_status_at
                )
                VALUES (
                    :importRunId, 'RUNNING', :detectedAt, :detectedAt,
                    1, :trigger, :profileUrl,
                    :phase, NULL, :phaseIndex, :phaseCount, :detectedAt
                )
                ON CONFLICT (import_run_id) DO UPDATE
                   SET login_required_first_at = COALESCE(facebook_import_run.login_required_first_at, :detectedAt),
                       login_required_last_at = :detectedAt,
                       login_required_count = facebook_import_run.login_required_count + 1,
                       login_required_trigger = :trigger,
                       login_required_profile_url = :profileUrl,
                       phase = CASE
                           WHEN facebook_import_run.finished_at IS NULL THEN :phase
                           ELSE facebook_import_run.phase
                       END,
                       status_detail = CASE
                           WHEN facebook_import_run.finished_at IS NULL THEN NULL
                           ELSE facebook_import_run.status_detail
                       END,
                       phase_index = CASE
                           WHEN facebook_import_run.finished_at IS NULL THEN :phaseIndex
                           ELSE facebook_import_run.phase_index
                       END,
                       phase_count = CASE
                           WHEN facebook_import_run.finished_at IS NULL THEN :phaseCount
                           ELSE facebook_import_run.phase_count
                       END,
                       last_status_at = CASE
                           WHEN facebook_import_run.finished_at IS NULL THEN :detectedAt
                           ELSE facebook_import_run.last_status_at
                       END
                RETURNING login_required_count
            """.trimIndent(),
            MapSqlParameterSource()
                .addValue("importRunId", importRunId)
                .addValue("trigger", trigger.name)
                .addValue("profileUrl", profileUrl)
                .addValue("phase", "Waiting for Facebook login")
                .addValue("phaseIndex", FacebookImportProgressPhase.CHECKING_LOGIN.phaseIndex)
                .addValue("phaseCount", FACEBOOK_IMPORT_PROGRESS_PHASE_COUNT)
                .addValue("detectedAt", Timestamp.from(detectedAt)),
            Int::class.java,
        ) ?: 0
        return updated == 1
    }

    fun terminateTimedOutRunningRun(
        importRunId: String,
        timedOutAt: Instant,
        statusDetail: String,
    ): Boolean =
        jdbc.query(
            """
                INSERT INTO facebook_import_run(
                    import_run_id, status, finished_at, phase, status_detail,
                    phase_index, phase_count, last_status_at
                )
                VALUES (
                    :importRunId, 'TERMINATED', :timedOutAt, :phase, :statusDetail,
                    :phaseIndex, :phaseCount, :timedOutAt
                )
                ON CONFLICT (import_run_id) DO UPDATE
                   SET status = 'TERMINATED',
                       finished_at = :timedOutAt,
                       phase = :phase,
                       status_detail = :statusDetail,
                       phase_index = :phaseIndex,
                       phase_count = :phaseCount,
                       last_status_at = :timedOutAt
                 WHERE facebook_import_run.status = 'RUNNING'
                   AND facebook_import_run.finished_at IS NULL
                RETURNING import_run_id
            """.trimIndent(),
            timeoutParameters(timedOutAt, statusDetail)
                .addValue("importRunId", importRunId)
        ) { rs, _ -> rs.getString("import_run_id") }
            .isNotEmpty()

    fun terminateTimedOutRunningRuns(
        startedBefore: Instant,
        timedOutAt: Instant,
        statusDetail: String,
    ): List<String> =
        jdbc.query(
            """
                UPDATE facebook_import_run
                   SET status = 'TERMINATED',
                       finished_at = :timedOutAt,
                       phase = :phase,
                       status_detail = :statusDetail,
                       phase_index = :phaseIndex,
                       phase_count = :phaseCount,
                       last_status_at = :timedOutAt
                 WHERE status = 'RUNNING'
                   AND finished_at IS NULL
                   AND started_at <= :startedBefore
                RETURNING import_run_id
            """.trimIndent(),
            timeoutParameters(timedOutAt, statusDetail)
                .addValue("startedBefore", Timestamp.from(startedBefore))
        ) { rs, _ -> rs.getString("import_run_id") }

    fun terminateTimedOutRunningRuns(
        importType: FacebookImportType,
        startedBefore: Instant,
        timedOutAt: Instant,
        statusDetail: String,
    ): List<String> =
        jdbc.query(
            """
                UPDATE facebook_import_run
                   SET status = 'TERMINATED',
                       finished_at = :timedOutAt,
                       phase = :phase,
                       status_detail = :statusDetail,
                       phase_index = :phaseIndex,
                       phase_count = :phaseCount,
                       last_status_at = :timedOutAt
                 WHERE status = 'RUNNING'
                   AND finished_at IS NULL
                   AND import_type = :importType
                   AND started_at <= :startedBefore
                RETURNING import_run_id
            """.trimIndent(),
            timeoutParameters(timedOutAt, statusDetail)
                .addValue("startedBefore", Timestamp.from(startedBefore))
                .addValue("importType", importType.name)
        ) { rs, _ -> rs.getString("import_run_id") }

    fun terminateAbandonedRunningRuns(
        abandonedAt: Instant,
        statusDetail: String,
    ): List<String> =
        jdbc.query(
            """
                UPDATE facebook_import_run
                   SET status = 'TERMINATED',
                       finished_at = :abandonedAt,
                       phase = :phase,
                       status_detail = :statusDetail,
                       phase_index = :phaseIndex,
                       phase_count = :phaseCount,
                       last_status_at = :abandonedAt
                 WHERE status = 'RUNNING'
                   AND finished_at IS NULL
                RETURNING import_run_id
            """.trimIndent(),
            terminalParameters(abandonedAt, statusDetail)
        ) { rs, _ -> rs.getString("import_run_id") }

    fun findLatestRunningProgress(): FacebookImportProgressSnapshot? =
        jdbc.query(
            """
                SELECT import_run_id, import_type, status, started_at, last_status_at, phase, status_detail, phase_index,
                       phase_count, current_pass_index, pass_count, discovered_count,
                       submitted_count, skipped_existing_count, failed_count
                  FROM facebook_import_run
                 WHERE status = 'RUNNING'
                 ORDER BY last_status_at DESC, started_at DESC
                 LIMIT 1
            """.trimIndent(),
            emptyMap<String, Any>(),
            PROGRESS_ROW_MAPPER,
        ).firstOrNull()

    fun findLatestProgress(): FacebookImportProgressSnapshot? =
        jdbc.query(
            """
                SELECT import_run_id, import_type, status, started_at, last_status_at, phase, status_detail, phase_index,
                       phase_count, current_pass_index, pass_count, discovered_count,
                       submitted_count, skipped_existing_count, failed_count
                  FROM facebook_import_run
                 ORDER BY last_status_at DESC, started_at DESC
                 LIMIT 1
            """.trimIndent(),
            emptyMap<String, Any>(),
            PROGRESS_ROW_MAPPER,
        ).firstOrNull()

    fun findLatestRunTimestamp(importType: FacebookImportType): Instant? =
        jdbc.query(
            """
                SELECT COALESCE(finished_at, last_status_at, started_at) AS last_run_at
                  FROM facebook_import_run
                 WHERE import_type = :importType
                 ORDER BY COALESCE(finished_at, last_status_at, started_at) DESC
                 LIMIT 1
            """.trimIndent(),
            mapOf("importType" to importType.name),
        ) { rs, _ -> rs.getTimestamp("last_run_at")?.toInstant() }.firstOrNull()

    fun findLatestRunTimestamp(importType: FacebookImportType, trigger: FacebookImportTrigger): Instant? =
        findLatestRunTimestamp(importType, setOf(trigger))

    fun findLatestRunTimestamp(importType: FacebookImportType, triggers: Set<FacebookImportTrigger>): Instant? {
        if (triggers.isEmpty()) return null
        return jdbc.query(
            """
                SELECT COALESCE(finished_at, last_status_at, started_at) AS last_run_at
                  FROM facebook_import_run
                 WHERE import_type = :importType
                   AND import_trigger IN (:importTriggers)
                 ORDER BY COALESCE(finished_at, last_status_at, started_at) DESC
                 LIMIT 1
            """.trimIndent(),
            mapOf(
                "importType" to importType.name,
                "importTriggers" to triggers.map { it.name },
            ),
        ) { rs, _ -> rs.getTimestamp("last_run_at")?.toInstant() }.firstOrNull()
    }

    private fun timeoutParameters(timedOutAt: Instant, statusDetail: String): MapSqlParameterSource =
        terminalParameters(timedOutAt, statusDetail)

    private fun terminalParameters(finishedAt: Instant, statusDetail: String): MapSqlParameterSource =
        MapSqlParameterSource()
            .addValue("timedOutAt", Timestamp.from(finishedAt))
            .addValue("abandonedAt", Timestamp.from(finishedAt))
            .addValue("statusDetail", statusDetail)
            .addValue("phase", terminalPhase(FacebookImportRunStatus.TERMINATED))
            .addValue("phaseIndex", FACEBOOK_IMPORT_PROGRESS_PHASE_COUNT)
            .addValue("phaseCount", FACEBOOK_IMPORT_PROGRESS_PHASE_COUNT)

    private fun terminalPhase(status: FacebookImportRunStatus): String =
        when (status) {
            FacebookImportRunStatus.FINISHED -> "Finished"
            FacebookImportRunStatus.FAILED -> "Failed"
            FacebookImportRunStatus.TERMINATED -> "Terminated"
            FacebookImportRunStatus.RUNNING -> "Running"
        }

    private companion object {
        val PROGRESS_ROW_MAPPER = RowMapper { rs, _ ->
            FacebookImportProgressSnapshot(
                importRunId = rs.getString("import_run_id"),
                importType = FacebookImportType.valueOf(rs.getString("import_type")),
                status = FacebookImportRunStatus.valueOf(rs.getString("status")),
                startedAt = rs.getTimestamp("started_at").toInstant(),
                lastUpdatedAt = rs.getTimestamp("last_status_at").toInstant(),
                phase = rs.getString("phase"),
                detail = rs.getString("status_detail"),
                phaseIndex = rs.getInt("phase_index"),
                phaseCount = rs.getInt("phase_count"),
                passIndex = rs.getInt("current_pass_index"),
                passCount = rs.getInt("pass_count"),
                matchedPostCount = rs.getInt("discovered_count"),
                submittedCount = rs.getInt("submitted_count"),
                skippedExistingCount = rs.getInt("skipped_existing_count"),
                failedCount = rs.getInt("failed_count"),
            )
        }
    }
}

data class ApifyCostSummary(
    val runCount: Int = 0,
    val totalCostUsd: BigDecimal = BigDecimal.ZERO,
    val automaticRunCount: Int = 0,
    val automaticCostUsd: BigDecimal = BigDecimal.ZERO,
)

@Repository
class FacebookArticleProposalRepository(
    private val jdbc: NamedParameterJdbcTemplate,
) {
    fun existsByCanonicalArticleUrl(canonicalArticleUrl: String): Boolean =
        jdbc.queryForObject(
            """
                SELECT EXISTS(
                    SELECT 1
                      FROM facebook_article_proposal
                     WHERE canonical_article_url = :canonicalArticleUrl
                )
            """.trimIndent(),
            mapOf("canonicalArticleUrl" to canonicalArticleUrl),
            Boolean::class.java,
        ) == true

    fun findByCanonicalArticleUrl(canonicalArticleUrl: String): FacebookArticleProposal? =
        jdbc.query(
            SELECT_PROPOSAL_SQL + " WHERE canonical_article_url = :canonicalArticleUrl",
            mapOf("canonicalArticleUrl" to canonicalArticleUrl),
            PROPOSAL_ROW_MAPPER,
        ).firstOrNull()

    fun findById(id: Long): FacebookArticleProposal? =
        jdbc.query(
            SELECT_PROPOSAL_SQL + " WHERE id = :id",
            mapOf("id" to id),
            PROPOSAL_ROW_MAPPER,
        ).firstOrNull()

    fun findAcceptedFromSamePost(id: Long, importRunId: String, facebookPostUrl: String): FacebookArticleProposal? =
        jdbc.query(
            """SELECT id, candidate_id, import_run_id, import_type, article_url, canonical_article_url,
                      facebook_post_url, guessed_language, corrected_language, dzban, status, article_id,
                      decided_by_user_id, decided_at, accepted_by, accepted_at, accepted_reason,
                      submitted_at, last_seen_at, logs_compressed
                 FROM facebook_article_proposal
                 WHERE id <> :id AND import_run_id = :importRunId
                   AND facebook_post_url = :facebookPostUrl AND status = :status
                 ORDER BY id LIMIT 1""",
            mapOf("id" to id, "importRunId" to importRunId, "facebookPostUrl" to facebookPostUrl,
                "status" to FacebookArticleProposalStatus.ACCEPTED.name),
            PROPOSAL_ROW_MAPPER,
        ).firstOrNull()

    fun insert(
        candidateId: String,
        importRunId: String,
        articleUrl: String,
        canonicalArticleUrl: String,
        facebookPostUrl: String?,
        guessedLanguage: String,
        logsCompressed: ByteArray?,
        importType: FacebookImportType = FacebookImportType.SELENIUM,
        dzban: String? = null,
    ): FacebookArticleProposal =
        jdbc.query(
            """
                INSERT INTO facebook_article_proposal(
                    candidate_id, import_run_id, import_type, article_url, canonical_article_url,
                    facebook_post_url, guessed_language, logs_compressed, dzban
                )
                VALUES (
                    :candidateId, :importRunId, :importType, :articleUrl, :canonicalArticleUrl,
                    :facebookPostUrl, :guessedLanguage, :logsCompressed, :dzban
                )
                RETURNING id, candidate_id, import_run_id, import_type, article_url, canonical_article_url,
                          facebook_post_url, guessed_language, corrected_language, dzban, status, article_id,
                          decided_by_user_id, decided_at, accepted_by, accepted_at, accepted_reason,
                          submitted_at, last_seen_at, logs_compressed
            """.trimIndent(),
            MapSqlParameterSource()
                .addValue("candidateId", candidateId)
                .addValue("importRunId", importRunId)
                .addValue("importType", importType.name)
                .addValue("articleUrl", articleUrl)
                .addValue("canonicalArticleUrl", canonicalArticleUrl)
                .addValue("facebookPostUrl", facebookPostUrl)
                .addValue("guessedLanguage", guessedLanguage)
                .addValue("logsCompressed", logsCompressed)
                .addValue("dzban", dzban),
            PROPOSAL_ROW_MAPPER,
        ).single()

    fun saveReviewedDzban(id: Long, dzban: String?): Boolean =
        jdbc.update(
            """
                UPDATE facebook_article_proposal
                   SET dzban = :dzban
                 WHERE id = :id AND (status IS NULL OR status <> :accepted)
            """.trimIndent(),
            mapOf("id" to id, "dzban" to dzban, "accepted" to FacebookArticleProposalStatus.ACCEPTED.name),
        ) == 1

    fun updateSeen(
        id: Long,
        importRunId: String,
        articleUrl: String,
        guessedLanguage: String,
        facebookPostUrl: String?,
        logsCompressed: ByteArray?,
        importType: FacebookImportType = FacebookImportType.SELENIUM,
    ) {
        jdbc.update(
            """
                UPDATE facebook_article_proposal
                   SET last_seen_at = now(),
                       import_run_id = :importRunId,
                       import_type = :importType,
                       article_url = :articleUrl,
                       guessed_language = :guessedLanguage,
                       facebook_post_url = COALESCE(:facebookPostUrl, facebook_post_url),
                       logs_compressed = COALESCE(:logsCompressed, logs_compressed)
                 WHERE id = :id
            """.trimIndent(),
            MapSqlParameterSource()
                .addValue("id", id)
                .addValue("importRunId", importRunId)
                .addValue("importType", importType.name)
                .addValue("articleUrl", articleUrl)
                .addValue("guessedLanguage", guessedLanguage)
                .addValue("facebookPostUrl", facebookPostUrl)
                .addValue("logsCompressed", logsCompressed),
        )
    }

    fun findPage(statusFilter: FacebookArticleProposalStatusFilter, page: Int, size: Int): List<FacebookArticleProposal> {
        val (whereClause, params) = statusWhereClause(statusFilter)
        params.addValue("limit", size.coerceAtLeast(1))
        params.addValue("offset", page.coerceAtLeast(0) * size.coerceAtLeast(1))
        return jdbc.query(
            """
                $SELECT_PROPOSAL_SQL
                $whereClause
                ORDER BY submitted_at DESC, id DESC
                LIMIT :limit OFFSET :offset
            """.trimIndent(),
            params,
            PROPOSAL_ROW_MAPPER,
        )
    }

    fun count(statusFilter: FacebookArticleProposalStatusFilter): Long {
        val (whereClause, params) = statusWhereClause(statusFilter)
        return jdbc.queryForObject(
            "SELECT COUNT(*) FROM facebook_article_proposal $whereClause",
            params,
            Long::class.java,
        ) ?: 0L
    }

    fun findFailedIds(): List<Long> =
        jdbc.queryForList(
            "SELECT id FROM facebook_article_proposal WHERE status = :status ORDER BY submitted_at ASC, id ASC",
            mapOf("status" to FacebookArticleProposalStatus.FAILED.name),
            Long::class.java,
        ).map { requireNotNull(it) { "Facebook article proposal id cannot be null" } }

    fun markAccepted(
        id: Long,
        articleId: Long,
        decidedByUserId: Long,
        correctedLanguage: String,
        logsCompressed: ByteArray?,
        acceptedBy: String,
        acceptedReason: String,
    ) {
        markDecision(
            id = id,
            status = FacebookArticleProposalStatus.ACCEPTED,
            articleId = articleId,
            decidedByUserId = decidedByUserId,
            correctedLanguage = correctedLanguage,
            logsCompressed = logsCompressed,
            acceptedBy = acceptedBy,
            acceptedReason = acceptedReason,
        )
    }

    fun markRejected(id: Long, decidedByUserId: Long, correctedLanguage: String, logsCompressed: ByteArray?) {
        markDecision(
            id = id,
            status = FacebookArticleProposalStatus.REJECTED,
            articleId = null,
            decidedByUserId = decidedByUserId,
            correctedLanguage = correctedLanguage,
            logsCompressed = logsCompressed,
            acceptedBy = null,
            acceptedReason = null,
        )
    }

    fun markFailed(id: Long, decidedByUserId: Long, correctedLanguage: String, logsCompressed: ByteArray?) {
        markDecision(
            id = id,
            status = FacebookArticleProposalStatus.FAILED,
            articleId = null,
            decidedByUserId = decidedByUserId,
            correctedLanguage = correctedLanguage,
            logsCompressed = logsCompressed,
            acceptedBy = null,
            acceptedReason = null,
        )
    }

    fun markAlreadyExists(id: Long, decidedByUserId: Long, correctedLanguage: String, logsCompressed: ByteArray?) {
        markDecision(
            id = id,
            status = FacebookArticleProposalStatus.ALREADY_EXISTS,
            articleId = null,
            decidedByUserId = decidedByUserId,
            correctedLanguage = correctedLanguage,
            logsCompressed = logsCompressed,
            acceptedBy = null,
            acceptedReason = null,
        )
    }

    private fun markDecision(
        id: Long,
        status: FacebookArticleProposalStatus,
        articleId: Long?,
        decidedByUserId: Long,
        correctedLanguage: String,
        logsCompressed: ByteArray?,
        acceptedBy: String?,
        acceptedReason: String?,
    ) {
        jdbc.update(
            """
                UPDATE facebook_article_proposal
                   SET status = :status,
                       article_id = :articleId,
                       decided_by_user_id = :decidedByUserId,
                       decided_at = now(),
                       accepted_by = :acceptedBy,
                       accepted_at = CASE WHEN :markAcceptedAt THEN now() ELSE accepted_at END,
                       accepted_reason = :acceptedReason,
                       corrected_language = :correctedLanguage,
                       logs_compressed = COALESCE(:logsCompressed, logs_compressed)
                 WHERE id = :id
            """.trimIndent(),
            MapSqlParameterSource()
                .addValue("id", id)
                .addValue("status", status.name)
                .addValue("articleId", articleId)
                .addValue("decidedByUserId", decidedByUserId)
                .addValue("acceptedBy", acceptedBy)
                .addValue("markAcceptedAt", acceptedBy != null)
                .addValue("acceptedReason", acceptedReason)
                .addValue("correctedLanguage", correctedLanguage)
                .addValue("logsCompressed", logsCompressed),
        )
    }

    private fun statusWhereClause(statusFilter: FacebookArticleProposalStatusFilter): Pair<String, MapSqlParameterSource> {
        val params = MapSqlParameterSource()
        return when (statusFilter) {
            FacebookArticleProposalStatusFilter.PENDING -> "WHERE status IS NULL" to params
            FacebookArticleProposalStatusFilter.ACCEPTED,
            FacebookArticleProposalStatusFilter.REJECTED,
            FacebookArticleProposalStatusFilter.FAILED,
            FacebookArticleProposalStatusFilter.ALREADY_EXISTS -> {
                params.addValue("status", statusFilter.name)
                "WHERE status = :status" to params
            }
            FacebookArticleProposalStatusFilter.ALL -> "" to params
        }
    }

    private companion object {
        const val SELECT_PROPOSAL_SQL = """
            SELECT id, candidate_id, import_run_id, import_type, article_url, canonical_article_url,
                   facebook_post_url, guessed_language, corrected_language, dzban, status, article_id,
                   decided_by_user_id, decided_at, accepted_by, accepted_at, accepted_reason,
                   submitted_at, last_seen_at, logs_compressed
              FROM facebook_article_proposal
        """

        val PROPOSAL_ROW_MAPPER = RowMapper<FacebookArticleProposal> { rs, _ ->
            FacebookArticleProposal(
                id = rs.getLong("id"),
                candidateId = rs.getString("candidate_id"),
                importRunId = rs.getString("import_run_id"),
                importType = parseImportType(rs.getString("import_type")),
                articleUrl = rs.getString("article_url"),
                canonicalArticleUrl = rs.getString("canonical_article_url"),
                facebookPostUrl = rs.getString("facebook_post_url"),
                guessedLanguage = rs.getString("guessed_language"),
                correctedLanguage = rs.getString("corrected_language"),
                dzban = rs.getString("dzban"),
                status = rs.getString("status")?.let(FacebookArticleProposalStatus::valueOf),
                articleId = rs.getLongOrNull("article_id"),
                decidedByUserId = rs.getLongOrNull("decided_by_user_id"),
                decidedAt = rs.getTimestamp("decided_at")?.toInstant(),
                acceptedBy = rs.getString("accepted_by"),
                acceptedAt = rs.getTimestamp("accepted_at")?.toInstant(),
                acceptedReason = rs.getString("accepted_reason"),
                submittedAt = rs.getTimestamp("submitted_at")?.toInstant() ?: Instant.EPOCH,
                lastSeenAt = rs.getTimestamp("last_seen_at")?.toInstant() ?: Instant.EPOCH,
                logsCompressed = rs.getBytes("logs_compressed"),
            )
        }

        fun java.sql.ResultSet.getLongOrNull(column: String): Long? {
            val value = getLong(column)
            return if (wasNull()) null else value
        }

        fun parseImportType(value: String?): FacebookImportType =
            value?.let { runCatching { FacebookImportType.valueOf(it) }.getOrNull() } ?: FacebookImportType.SELENIUM

        @Suppress("unused")
        fun timestamp(value: Instant?): Timestamp? = value?.let(Timestamp::from)
    }
}
