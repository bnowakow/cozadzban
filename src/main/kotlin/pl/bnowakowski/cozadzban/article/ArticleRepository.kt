// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 https://bnowakowski.pl

package pl.bnowakowski.cozadzban.article

import org.springframework.data.repository.CrudRepository
import org.springframework.jdbc.core.RowMapper
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate
import org.springframework.stereotype.Repository
import java.sql.Timestamp
import java.time.Instant

interface ArticleRepository : CrudRepository<Article, Long>, ArticleRepositoryCustom {
    fun existsByUrl(url: String): Boolean
    fun findByUrl(url: String): Article?
}

interface ArticleRepositoryCustom {
    /**
     * Returns a page of articles sorted by [sortField] (validated against [SORT_COLUMN_MAP])
     * and [sortDirection] ("asc" or "desc", case-insensitive), with optional filters.
     *
     * @throws IllegalArgumentException if [sortField] is not in the allowlist or
     *   [sortDirection] is not "asc"/"desc" — caller should return 400.
     */
    fun findPage(
        page: Int,
        size: Int,
        sortField: String,
        sortDirection: String,
        language: String? = null,
        publishedFrom: Instant? = null,
        publishedTo: Instant? = null,
        createdFrom: Instant? = null,
        createdTo: Instant? = null,
        dzban: String? = null,
    ): List<Article>

    /** Counts articles matching the same filter criteria used in [findPage]. */
    fun countFiltered(
        language: String? = null,
        publishedFrom: Instant? = null,
        publishedTo: Instant? = null,
        createdFrom: Instant? = null,
        createdTo: Instant? = null,
        dzban: String? = null,
    ): Long

    /**
     * Returns articles for RSS ordered by created_at DESC, optionally filtered by language.
     */
    fun findForRss(language: String?): List<Article>

    /** Returns the distinct normalized language codes currently stored in the article table, sorted alphabetically. */
    fun findDistinctLanguages(): List<String>

    /** Returns the most frequently used normalized language codes, most-used first. */
    fun findTopLanguages(limit: Int): List<String>

    /** Returns articles whose favicon still needs to be downloaded into the local cache. */
    fun findFaviconBackfillCandidates(limit: Int): List<Article>

    /** Updates only the favicon field for a single article. */
    fun updateFavicon(id: Long, favicon: String): Boolean

    /** Records import/source attribution for an article created from a Facebook proposal. */
    fun updateImportSource(
        id: Long,
        sourceImportType: String,
        sourceImportRunId: String,
        sourceFacebookProposalId: Long,
    ): Boolean

    /** Returns Facebook articles published at the same instant with optional cached content for duplicate checks. */
    fun findFacebookDuplicateCandidatesByPublishedAt(publishedAt: Instant): List<ArticleDuplicateCandidate>

    companion object {
        /**
         * Allowlist mapping from API sort field name to SQL column name (BR-26).
         * Raw user input MUST NOT be interpolated into SQL directly.
         */
        val SORT_COLUMN_MAP: Map<String, String> = mapOf(
            "id"          to "id",
            "createdAt"   to "created_at",
            "publishedAt" to "published_at",
            "language"    to "language",
            "title"       to "title",
            "url"         to "url",
        )
    }
}

data class ArticleDuplicateCandidate(
    val article: Article,
    val content: String?,
)

@Repository
class ArticleRepositoryCustomImpl(
    private val jdbc: NamedParameterJdbcTemplate,
) : ArticleRepositoryCustom {

    override fun findPage(
        page: Int,
        size: Int,
        sortField: String,
        sortDirection: String,
        language: String?,
        publishedFrom: Instant?,
        publishedTo: Instant?,
        createdFrom: Instant?,
        createdTo: Instant?,
        dzban: String?,
    ): List<Article> {
        val column = ArticleRepositoryCustom.SORT_COLUMN_MAP[sortField]
            ?: throw IllegalArgumentException(
                "Invalid sort field '$sortField'. Allowed: ${ArticleRepositoryCustom.SORT_COLUMN_MAP.keys}"
            )
        val direction = when (sortDirection.uppercase()) {
            "ASC"  -> "ASC"
            "DESC" -> "DESC"
            else   -> throw IllegalArgumentException(
                "Invalid sort direction '$sortDirection'. Allowed: asc, desc"
            )
        }
        val (whereClause, params) = buildWhereClause(language, publishedFrom, publishedTo, createdFrom, createdTo, dzban)
        params["limit"] = size
        params["offset"] = page * size
        val tieBreaker = if (sortField == "publishedAt") " NULLS LAST, created_at DESC" else ""
        // column and direction are from a closed allowlist — safe to interpolate
        val sql = """
            SELECT id, url, language, title, thumbnail, favicon, lead, quote, dzban, ai_summary, publisher_url,
                   created_by_user_id, source_import_type, source_import_run_id, source_facebook_proposal_id, created_at, published_at
              FROM article
             $whereClause
             ORDER BY $column $direction$tieBreaker
             LIMIT :limit OFFSET :offset
        """.trimIndent()
        return jdbc.query(sql, params, ARTICLE_ROW_MAPPER)
    }

    override fun countFiltered(
        language: String?,
        publishedFrom: Instant?,
        publishedTo: Instant?,
        createdFrom: Instant?,
        createdTo: Instant?,
        dzban: String?,
    ): Long {
        val (whereClause, params) = buildWhereClause(language, publishedFrom, publishedTo, createdFrom, createdTo, dzban)
        val sql = "SELECT COUNT(*) FROM article $whereClause"
        return jdbc.queryForObject(sql, params, Long::class.java) ?: 0L
    }

    override fun findForRss(language: String?): List<Article> {
        val hasLanguageFilter = !language.isNullOrBlank()
        val sql = if (hasLanguageFilter) {
            """
                SELECT id, url, language, title, thumbnail, favicon, lead, quote, dzban, ai_summary, publisher_url,
                       created_by_user_id, source_import_type, source_import_run_id, source_facebook_proposal_id, created_at, published_at
                  FROM article
                 WHERE language = :language
                 ORDER BY created_at DESC
            """.trimIndent()
        } else {
            """
                SELECT id, url, language, title, thumbnail, favicon, lead, quote, dzban, ai_summary, publisher_url,
                       created_by_user_id, source_import_type, source_import_run_id, source_facebook_proposal_id, created_at, published_at
                  FROM article
                 ORDER BY created_at DESC
            """.trimIndent()
        }
        val params = if (hasLanguageFilter) {
            mapOf("language" to language)
        } else {
            emptyMap<String, Any>()
        }
        return jdbc.query(sql, params, ARTICLE_ROW_MAPPER)
    }

    override fun findDistinctLanguages(): List<String> =
        jdbc.queryForList(
            "SELECT DISTINCT language FROM article WHERE language IS NOT NULL ORDER BY language",
            emptyMap<String, Any>(),
            String::class.java,
        ).filterNotNull()

    override fun findTopLanguages(limit: Int): List<String> =
        jdbc.queryForList(
            """
                SELECT language
                  FROM article
                 WHERE language IS NOT NULL
                 GROUP BY language
                 ORDER BY COUNT(*) DESC, language ASC
                 LIMIT :limit
            """.trimIndent(),
            mapOf("limit" to limit.coerceAtLeast(0)),
            String::class.java,
        ).filterNotNull()

    override fun findFaviconBackfillCandidates(limit: Int): List<Article> =
        jdbc.query(
            """
                SELECT id, url, language, title, thumbnail, favicon, lead, quote, dzban, ai_summary, publisher_url,
                       created_by_user_id, source_import_type, source_import_run_id, source_facebook_proposal_id, created_at, published_at
                  FROM article
                 WHERE favicon IS NULL
                    OR TRIM(favicon) = ''
                    OR favicon NOT LIKE '/favicons/%'
                 ORDER BY id ASC
                 LIMIT :limit
            """.trimIndent(),
            mapOf("limit" to limit.coerceAtLeast(0)),
            ARTICLE_ROW_MAPPER,
        )

    override fun updateFavicon(id: Long, favicon: String): Boolean {
        val updated = jdbc.update(
            """
                UPDATE article
                   SET favicon = :favicon
                 WHERE id = :id
            """.trimIndent(),
            mapOf("id" to id, "favicon" to favicon),
        )
        return updated > 0
    }

    override fun updateImportSource(
        id: Long,
        sourceImportType: String,
        sourceImportRunId: String,
        sourceFacebookProposalId: Long,
    ): Boolean {
        val updated = jdbc.update(
            """
                UPDATE article
                   SET source_import_type = :sourceImportType,
                       source_import_run_id = :sourceImportRunId,
                       source_facebook_proposal_id = :sourceFacebookProposalId
                 WHERE id = :id
            """.trimIndent(),
            mapOf(
                "id" to id,
                "sourceImportType" to sourceImportType,
                "sourceImportRunId" to sourceImportRunId,
                "sourceFacebookProposalId" to sourceFacebookProposalId,
            ),
        )
        return updated > 0
    }

    override fun findFacebookDuplicateCandidatesByPublishedAt(publishedAt: Instant): List<ArticleDuplicateCandidate> =
        jdbc.query(
            """
                SELECT a.id, a.url, a.language, a.title, a.thumbnail, a.favicon, a.lead, a.quote, a.dzban, a.ai_summary, a.publisher_url,
                       a.created_by_user_id, a.source_import_type, a.source_import_run_id, a.source_facebook_proposal_id, a.created_at, a.published_at, c.content
                  FROM article a
                  LEFT JOIN article_content c ON c.article_id = a.id
                 WHERE a.published_at = :publishedAt
                   AND (
                       a.url LIKE 'https://www.facebook.com/%'
                       OR a.url LIKE 'https://facebook.com/%'
                       OR a.url LIKE 'http://www.facebook.com/%'
                       OR a.url LIKE 'http://facebook.com/%'
                   )
                 ORDER BY a.created_at DESC
            """.trimIndent(),
            mapOf("publishedAt" to Timestamp.from(publishedAt)),
            ARTICLE_DUPLICATE_CANDIDATE_ROW_MAPPER,
        )

    /**
     * Builds a parameterised WHERE clause from the given filters.
     * Column names are hardcoded — only parameter values come from user input (BR-09).
     */
    private fun buildWhereClause(
        language: String?,
        publishedFrom: Instant?,
        publishedTo: Instant?,
        createdFrom: Instant?,
        createdTo: Instant?,
        dzban: String?,
    ): Pair<String, MutableMap<String, Any?>> {
        val conditions = mutableListOf<String>()
        val params = mutableMapOf<String, Any?>()

        if (!language.isNullOrBlank()) {
            conditions += "language = :language"
            params["language"] = language
        }
        if (!dzban.isNullOrBlank()) {
            conditions += "lower(btrim(regexp_replace(dzban, '[[:space:]]+', ' ', 'g'))) = lower(:dzban)"
            params["dzban"] = dzban
        }
        if (publishedFrom != null) {
            conditions += "published_at >= :publishedFrom"
            params["publishedFrom"] = Timestamp.from(publishedFrom)
        }
        if (publishedTo != null) {
            conditions += "published_at <= :publishedTo"
            params["publishedTo"] = Timestamp.from(publishedTo)
        }
        if (createdFrom != null) {
            conditions += "created_at >= :createdFrom"
            params["createdFrom"] = Timestamp.from(createdFrom)
        }
        if (createdTo != null) {
            conditions += "created_at <= :createdTo"
            params["createdTo"] = Timestamp.from(createdTo)
        }

        val whereClause = if (conditions.isEmpty()) "" else "WHERE " + conditions.joinToString(" AND ")
        return Pair(whereClause, params)
    }

    private companion object {
        val ARTICLE_ROW_MAPPER = RowMapper<Article> { rs, _ ->
            Article(
                id              = rs.getLong("id"),
                url             = rs.getString("url"),
                language        = rs.getString("language"),
                title           = rs.getString("title"),
                thumbnail       = rs.getString("thumbnail"),
                favicon         = rs.getString("favicon"),
                lead            = rs.getString("lead"),
                quote           = rs.getString("quote"),
                dzban           = rs.getString("dzban"),
                aiSummary       = rs.getString("ai_summary"),
                createdByUserId = rs.getLong("created_by_user_id"),
                sourceImportType = rs.getString("source_import_type"),
                sourceImportRunId = rs.getString("source_import_run_id"),
                sourceFacebookProposalId = rs.getLongOrNull("source_facebook_proposal_id"),
                publishedAt     = rs.getTimestamp("published_at")?.toInstant(),
                createdAt       = rs.getTimestamp("created_at")?.toInstant() ?: Instant.EPOCH,
                publisherUrl    = rs.getString("publisher_url"),
            )
        }

        fun java.sql.ResultSet.getLongOrNull(column: String): Long? {
            val value = getLong(column)
            return if (wasNull()) null else value
        }

        val ARTICLE_DUPLICATE_CANDIDATE_ROW_MAPPER = RowMapper<ArticleDuplicateCandidate> { rs, rowNum ->
            ArticleDuplicateCandidate(
                article = ARTICLE_ROW_MAPPER.mapRow(rs, rowNum)!!,
                content = rs.getString("content"),
            )
        }
    }
}
