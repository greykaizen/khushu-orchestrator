package com.khushu.data.dua

import com.khushu.data.markup.ContentBlockParser
import com.khushu.data.model.CategoryDomainMapping
import com.khushu.data.model.Dua
import com.khushu.data.model.DuaArticle
import com.khushu.data.model.DuaArticleCategory
import com.khushu.data.model.DuaArticleInfo
import com.khushu.data.model.DuaBlocks
import com.khushu.data.model.DuaCategory
import com.khushu.data.model.ReadingSearchHit
import com.khushu.data.model.TaggedReadingItem
import com.khushu.data.store.AssetResolver
import com.khushu.data.store.Row
import com.khushu.data.store.SqlStore
import java.util.concurrent.ConcurrentHashMap

/**
 * SQL-backed dua/dhikr over the `khushu-content` DB / `content` pack. Returns the same
 * [Dua]/[DuaCategory] models the JSON `DuaSource` produced, so the aggregate can flip to
 * it without touching callers. `audioUrl` resolves the local GH mirror (assets kind
 * `dua-audio`) rather than the donor CDN — the mirror is the canonical, licensed,
 * self-hosted copy; the donor url is preserved only in the archive.
 */
class SqlDuaSource(private val content: SqlStore, private val assets: AssetResolver? = null) {

    @Volatile private var hasBlocksColumn: Boolean? = null
    private val tableExistsCache = ConcurrentHashMap<String, Boolean>()

    private suspend fun hasTable(name: String): Boolean = tableExistsCache[name] ?: run {
        val exists = runCatching {
            content.query(
                "SELECT 1 FROM sqlite_master WHERE type='table' AND name=? LIMIT 1",
                listOf(name),
            ).isNotEmpty()
        }.getOrDefault(false)
        tableExistsCache[name] = exists
        exists
    }

    /**
     * Pre-v2026.11 packs have no `blocks_json`; probe once and fall back to the
     * plain fields. Never fail the whole read because a pack is older than the
     * app's renderer.
     */
    private suspend fun hasBlocks(): Boolean {
        hasBlocksColumn?.let { return it }
        val exists = runCatching { content.query("SELECT blocks_json FROM dua_items LIMIT 1") }.isSuccess
        hasBlocksColumn = exists
        return exists
    }

    private fun projection(withBlocks: Boolean): String =
        "d.id, d.post_id, p.post_title, d.category, d.subcategory, d.title, d.arabic, " +
            "d.repetition, d.translation, d.transliteration, d.virtue, d.explanation, d.reference, d.audio_asset_id" +
            if (withBlocks) ", d.blocks_json" else ", NULL"

    private fun selectSql(withBlocks: Boolean, tail: String): String =
        "SELECT " + projection(withBlocks) +
            " FROM dua_items d LEFT JOIN dua_posts p ON p.post_id = d.post_id " + tail

    suspend fun duas(): List<Dua> {
        val withBlocks = hasBlocks()
        return content.query(selectSql(withBlocks, "ORDER BY d.id")).map { mapDua(it, withBlocks) }
    }

    suspend fun dua(id: Int): Dua? {
        val withBlocks = hasBlocks()
        val canonical = content.query(selectSql(withBlocks, "WHERE d.id=?"), listOf(id))
            .firstOrNull()?.let { mapDua(it, withBlocks) }
        if (canonical != null) return canonical
        if (id >= 10_000 && hasTable("dua_extra_items")) {
            return content.query(
                "SELECT id, collection_slug, post_title, category, title, arabic, repetition, " +
                    "translation, transliteration, virtue, explanation, reference, audio_url " +
                    "FROM dua_extra_items WHERE id=? LIMIT 1",
                listOf(id),
            ).firstOrNull()?.let(::mapExtraDua)
        }
        return null
    }

    suspend fun categories(): List<DuaCategory> = content.query(
        "SELECT category, subcategory, post_title, dua_count FROM dua_posts ORDER BY category, post_id",
    ).map { r -> DuaCategory(r.stringAt(0) ?: "", r.stringAt(1) ?: "", r.stringAt(2) ?: "", r.intAt(3) ?: 0) }

    /** Canonical 30 collections plus curated MPREA collections (`al-mathurat`, `essential-dhikr`, `hisn-*`). */
    suspend fun allCategories(): List<DuaCategory> {
        val base = categories()
        if (!hasTable("dua_extra_collections")) return base
        val extra = runCatching {
            content.query(
                "SELECT category, slug, title, item_count FROM dua_extra_collections ORDER BY category, slug",
            ).map { r ->
                DuaCategory(
                    category = r.stringAt(0) ?: "other-adhkar",
                    subcategory = r.stringAt(1) ?: "",
                    postTitle = r.stringAt(2) ?: "",
                    count = r.intAt(3) ?: 0,
                )
            }
        }.getOrDefault(emptyList())
        return base + extra
    }

    suspend fun bySubcategory(subcategory: String): List<Dua> {
        val withBlocks = hasBlocks()
        val canonical = content.query(
            selectSql(withBlocks, "WHERE d.subcategory=? ORDER BY d.id"),
            listOf(subcategory),
        ).map { mapDua(it, withBlocks) }
        if (canonical.isNotEmpty() || !hasTable("dua_extra_items")) return canonical
        return runCatching {
            content.query(
                "SELECT id, collection_slug, post_title, category, title, arabic, repetition, " +
                    "translation, transliteration, virtue, explanation, reference, audio_url " +
                    "FROM dua_extra_items WHERE collection_slug=? ORDER BY id",
                listOf(subcategory),
            ).map(::mapExtraDua)
        }.getOrDefault(emptyList())
    }

    /**
     * Full-text search across every dua — title, Arabic, translation,
     * transliteration, virtue, explanation, reference — through the pack's
     * `dua_fts` index, joined back to the rows it indexes.
     *
     * The user's words become prefix terms ("wear clothes" matches "After
     * Wearing Clothes"); punctuation is dropped rather than passed through,
     * because FTS5 treats it as syntax and one stray quote is a query error.
     * Best matches first (bm25), stable for equal scores.
     */
    suspend fun search(query: String, limit: Int = 40): List<Dua> {
        val match = ftsQuery(query) ?: return emptyList()
        val withBlocks = hasBlocks()
        return content.query(
            "SELECT " + projection(withBlocks) +
                " FROM dua_fts f JOIN dua_items d ON d.id = f.rowid " +
                "LEFT JOIN dua_posts p ON p.post_id = d.post_id " +
                "WHERE dua_fts MATCH ? ORDER BY rank, d.id LIMIT ?",
            listOf(match, limit),
        ).map { r -> mapDua(r, withBlocks) }
    }

    /** "wear clothes" -> "wear* clothes*"; null when nothing searchable is left. */
    internal fun ftsQuery(raw: String): String? {
        val terms = raw
            .map { ch -> if (ch.isLetterOrDigit()) ch else ' ' }
            .joinToString("")
            .split(' ')
            .filter { it.isNotBlank() }
        if (terms.isEmpty()) return null
        return terms.joinToString(" ") { "$it*" }
    }

    // ── reading articles (raw HTML passthrough) ──────────────────────────

    /**
     * Article index from the content pack: categories with their member articles.
     * Membership is kept (rather than distinct articles) because the donor index
     * intentionally lists some readings under two categories.
     */
    suspend fun articleCategories(): List<DuaArticleCategory> {
        val rows = content.query(
            // Unique labels: the row abstraction is keyed by column label, so a
            // second bare `id`/`slug` would overwrite the category's value.
            "SELECT c.id AS cat_id,c.name AS cat_name,c.slug AS cat_slug,c.count AS cat_count," +
                "a.id AS article_id,a.title AS article_title,a.slug AS article_slug," +
                "a.link AS article_link,a.body_path AS article_path " +
                "FROM article_categories c " +
                "LEFT JOIN article_members m ON m.category_id=c.id " +
                "LEFT JOIN article_items a ON a.id=m.article_id AND a.has_body=1 " +
                // member rowids preserve donor order (category ids are not ordered,
                // and `c.rowid` aliases the INTEGER PRIMARY KEY id).
                "ORDER BY (SELECT MIN(m2.rowid) FROM article_members m2 " +
                "WHERE m2.category_id=c.id),m.rowid",
        )
        return rows.groupBy { it.longAt(0)?.toInt() ?: 0 }.map { (_, group) ->
            val head = group.first()
            DuaArticleCategory(
                id = head.longAt(0)?.toInt() ?: 0,
                name = head.stringAt(1).orEmpty(),
                slug = head.stringAt(2).orEmpty(),
                count = head.longAt(3)?.toInt() ?: 0,
                articles = group.mapNotNull { r ->
                    val id = r.longAt(4)?.toInt() ?: return@mapNotNull null
                    val path = r.stringAt(8).orEmpty()
                    if (path.isBlank()) return@mapNotNull null
                    DuaArticleInfo(
                        id = id,
                        title = r.stringAt(5).orEmpty(),
                        slug = r.stringAt(6).orEmpty(),
                        link = r.stringAt(7),
                        filePath = path,
                    )
                },
            )
        }
    }

    /** Flat article list across all categories (membership order). */
    suspend fun articles(): List<DuaArticleInfo> =
        articleCategories().flatMap { it.articles }

    /** One article by its `body_path`; body is RAW HTML passthrough. */
    suspend fun article(filePath: String): DuaArticle? {
        if (filePath.startsWith("mprea/") && hasTable("reading_extra_articles")) {
            return content.query(
                "SELECT id,title,slug,NULL,content_html FROM reading_extra_articles WHERE body_path=? LIMIT 1",
                listOf(filePath),
            ).firstOrNull()?.let { r ->
                DuaArticle(
                    id = r.longAt(0)?.toInt() ?: 0,
                    title = r.stringAt(1).orEmpty(),
                    slug = r.stringAt(2).orEmpty(),
                    link = null,
                    contentHtml = r.stringAt(4).orEmpty(),
                )
            }
        }
        if (!filePath.startsWith("articles/") && !filePath.startsWith("related-articles/")) return null
        return content.query(
            "SELECT id,title,slug,link,content_html FROM article_items " +
                "WHERE body_path=? AND has_body=1 LIMIT 1",
            listOf(filePath),
        ).firstOrNull()?.let { r ->
            DuaArticle(
                id = r.longAt(0)?.toInt() ?: 0,
                title = r.stringAt(1).orEmpty(),
                slug = r.stringAt(2).orEmpty(),
                link = r.stringAt(3),
                contentHtml = r.stringAt(4).orEmpty(),
            )
        }
    }

    /** Dynamic category -> domain mappings stored in `category_domains` (safe fallback on older packs). */
    suspend fun categoryDomains(): List<CategoryDomainMapping> {
        if (!hasTable("category_domains")) return emptyList()
        return runCatching {
            content.query(
                "SELECT category_slug, primary_domain, secondary_domains, sort_weight " +
                    "FROM category_domains ORDER BY sort_weight, category_slug",
            ).map { r ->
                CategoryDomainMapping(
                    categorySlug = r.stringAt(0).orEmpty(),
                    primaryDomain = r.stringAt(1).orEmpty(),
                    secondaryDomains = r.stringAt(2)
                        .orEmpty()
                        .split(',')
                        .map { it.trim() }
                        .filter { it.isNotEmpty() },
                    sortWeight = r.intAt(3) ?: 100,
                )
            }
        }.getOrDefault(emptyList())
    }

    /** Ranked reading entities sharing taxonomy tags with [domain]. */
    suspend fun relatedByDomain(domain: String, limit: Int = 24): List<TaggedReadingItem> {
        if (!hasTable("item_tags") || !hasTable("content_tags")) return emptyList()
        return runCatching {
            content.query(
                "SELECT t.item_type, t.item_id, MAX(t.weight) AS score, t.tag " +
                    "FROM item_tags t JOIN content_tags c ON c.tag = t.tag " +
                    "WHERE c.domain_hint=? " +
                    "GROUP BY t.item_type, t.item_id " +
                    "ORDER BY score DESC, t.item_id LIMIT ?",
                listOf(domain, limit),
            ).map { r ->
                TaggedReadingItem(
                    itemType = r.stringAt(0).orEmpty(),
                    itemId = r.stringAt(1).orEmpty(),
                    score = r.stringAt(2)?.toDoubleOrNull() ?: r.intAt(2)?.toDouble() ?: 0.5,
                    tag = r.stringAt(3).orEmpty(),
                )
            }
        }.getOrDefault(emptyList())
    }

    /** Full-text FTS5 search across stripped articles, science pages, curated verse sets, and adhkar. */
    suspend fun searchReadings(
        query: String,
        domainFilter: String? = null,
        limit: Int = 40,
    ): List<ReadingSearchHit> {
        val match = ftsQuery(query) ?: return emptyList()
        if (!hasTable("reading_fts") || !hasTable("reading_search_docs")) return emptyList()
        return runCatching {
            val sql = buildString {
                append(
                    "SELECT d.doc_id, d.item_type, d.item_key, d.title, d.subtitle, " +
                        "d.category_slug, d.domain, d.excerpt, bm25(reading_fts, 4.0, 2.0, 1.0) AS score " +
                        "FROM reading_fts f " +
                        "JOIN reading_search_docs d ON d.doc_id = f.rowid " +
                        "WHERE reading_fts MATCH ?",
                )
                if (!domainFilter.isNullOrBlank()) append(" AND d.domain = ?")
                append(" ORDER BY score, d.doc_id LIMIT ?")
            }
            val args: List<Any?> = if (!domainFilter.isNullOrBlank()) {
                listOf(match, domainFilter, limit)
            } else {
                listOf(match, limit)
            }
            content.query(sql, args).map { r ->
                ReadingSearchHit(
                    docId = r.intAt(0) ?: 0,
                    itemType = r.stringAt(1).orEmpty(),
                    itemKey = r.stringAt(2).orEmpty(),
                    title = r.stringAt(3).orEmpty(),
                    subtitle = r.stringAt(4).orEmpty(),
                    categorySlug = r.stringAt(5).orEmpty(),
                    domain = r.stringAt(6).orEmpty(),
                    excerpt = r.stringAt(7).orEmpty(),
                    rank = r.stringAt(8)?.toDoubleOrNull() ?: 0.0,
                )
            }
        }.getOrDefault(emptyList())
    }

    /** Subcategory slugs present, with dua counts (for a picker). */
    suspend fun subcategoryCounts(): Map<String, Int> = content.query(
        "SELECT subcategory, COUNT(*) FROM dua_items GROUP BY subcategory ORDER BY subcategory",
    ).associate { it.stringAt(0)!! to (it.intAt(1) ?: 0) }

    private fun mapDua(r: Row, withBlocks: Boolean): Dua = Dua(
        id = r.intAt(0) ?: 0, postId = r.intAt(1) ?: 0, postTitle = r.stringAt(2) ?: "",
        category = r.stringAt(3) ?: "", subcategory = r.stringAt(4) ?: "", title = r.stringAt(5) ?: "",
        arabic = r.stringAt(6) ?: "", repetition = r.stringAt(7) ?: "", translation = r.stringAt(8) ?: "",
        transliteration = r.stringAt(9) ?: "", virtue = r.stringAt(10) ?: "", explanation = r.stringAt(11) ?: "",
        audioUrl = r.stringAt(13)?.let { if (assets != null) assets.url("dua-audio", it) else it },
        reference = r.stringAt(12),
        blocks = if (withBlocks) {
            r.stringAt(14)?.let(ContentBlockParser::parseDuaBlocks) ?: DuaBlocks()
        } else {
            DuaBlocks()
        },
    )

    private fun mapExtraDua(r: Row): Dua = Dua(
        id = r.intAt(0) ?: 0,
        postId = -(r.intAt(0) ?: 0),
        postTitle = r.stringAt(2) ?: "",
        category = r.stringAt(3) ?: "other-adhkar",
        subcategory = r.stringAt(1) ?: "",
        title = r.stringAt(4) ?: "",
        arabic = r.stringAt(5) ?: "",
        repetition = r.stringAt(6) ?: "",
        translation = r.stringAt(7) ?: "",
        transliteration = r.stringAt(8) ?: "",
        virtue = r.stringAt(9) ?: "",
        explanation = r.stringAt(10) ?: "",
        audioUrl = r.stringAt(12)?.takeIf { it.isNotBlank() },
        reference = r.stringAt(11)?.takeIf { it.isNotBlank() },
        blocks = DuaBlocks(),
    )
}
