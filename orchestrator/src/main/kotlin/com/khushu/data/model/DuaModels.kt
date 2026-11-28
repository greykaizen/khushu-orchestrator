package com.khushu.data.model

/**
 * Typed block content for the rich dua fields. Empty lists mean the source
 * predates `blocks_json`; the host then falls back to the plain field.
 *
 * `arabic` is block-typed too: a multi-surah dua needs each basmala on its own
 * centered line. `title`, `post_title` and `repetition` remain plain strings.
 */
data class DuaBlocks(
    val arabic: List<ContentBlock> = emptyList(),
    val translation: List<ContentBlock> = emptyList(),
    val transliteration: List<ContentBlock> = emptyList(),
    val virtue: List<ContentBlock> = emptyList(),
    val explanation: List<ContentBlock> = emptyList(),
    val reference: List<ContentBlock> = emptyList(),
) {
    val isEmpty: Boolean
        get() = arabic.isEmpty() && translation.isEmpty() && transliteration.isEmpty() &&
            virtue.isEmpty() && explanation.isEmpty() && reference.isEmpty()

    fun field(name: String): List<ContentBlock> = when (name) {
        "arabic" -> arabic
        "translation" -> translation
        "transliteration" -> transliteration
        "virtue" -> virtue
        "explanation" -> explanation
        "reference" -> reference
        else -> emptyList()
    }
}

/**
 * One dua/dhikr entry from `assets/dua_dhikr/` (lifewithallah corpus,
 * 491 entries). Arabic + translation + transliteration are plain text;
 * `repetition` is the donor's display string (e.g. "(1x)", "(3x)").
 */
data class Dua(
    /** Stable entry id (1..491 in the canonical corpus). */
    val id: Int,
    /** Donor post id (lifewithallah.com scrape provenance). */
    val postId: Int,
    /** Category display title (e.g. "Morning & Evening"). */
    val postTitle: String,
    /** Top-level category key: `main-adhkar` or `other-adhkar`. */
    val category: String,
    /** Subcategory slug (e.g. `morning-evening`, `marriage-and-children`). */
    val subcategory: String,
    val title: String,
    val arabic: String,
    val repetition: String,
    val translation: String,
    val transliteration: String,
    val virtue: String,
    val explanation: String,
    /** Remote recitation URL (donor CDN); null for 2 entries. Local `.opus` mirrors exist as `dua_{id}.opus`. */
    val audioUrl: String?,
    /** Donor citation (e.g. "Abū Dāwūd 2130"). */
    val reference: String?,
    /**
     * Typed blocks for arabic/translation/transliteration/virtue/explanation/
     * reference. Defaults to empty for the JSON fallback and pre-v2026.11 packs.
     */
    val blocks: DuaBlocks = DuaBlocks(),
)

/** A dua subcategory group: slug + localized display info. */
data class DuaCategory(
    val category: String,
    val subcategory: String,
    val postTitle: String,
    val count: Int,
)

/**
 * Vector calligraphy glyph geometry for one Name of Allah (`names_mprea_meta`).
 */
data class AsmaGlyph(
    val viewportWidth: Float,
    val viewportHeight: Float,
    val pathData: List<String>,
)

/**
 * One of the 99 Names of Allah (`assets/asma_ul_husna/asma_data_{lang}.json`).
 */
data class AsmaName(
    val number: Int,
    val name: String,
    val transliteration: String,
    val translation: String,
    val meaning: String,
    /** Remote recitation URL for this name. */
    val audio: String?,
    /** Scholarly diacritized transliteration (e.g. "Ar-Raḥmān"), when present. */
    val transliterationDiacritic: String? = null,
    /** Distinct alternate English glosses beyond [translation]. */
    val alternateMeanings: List<String> = emptyList(),
    /** Arabic calligraphy vector paths for this name, when present in `content.db`. */
    val glyph: AsmaGlyph? = null,
)

/** Language pack of the 99 Names. */
data class AsmaPack(
    val langCode: String,
    val title: String,
    val description: String?,
    val hadith: String?,
    val recitationBenefits: String?,
    val total: Int,
    val names: List<AsmaName>,
    val arabicTitle: String? = null,
)

/** Index entry for a dua/dhikr reading article (HTML content). */
data class DuaArticleInfo(
    val id: Int,
    val title: String,
    val slug: String,
    /** Donor source link (lifewithallah.com). */
    val link: String?,
    /** Repo-relative path of the JSON wrapper (under `assets/dua_dhikr/`). */
    val filePath: String,
)

/** One article category from `articles_index.json`. */
data class DuaArticleCategory(
    val id: Int,
    val name: String,
    val slug: String,
    val count: Int,
    val articles: List<DuaArticleInfo>,
)

/** A reading article: metadata + RAW HTML content (host renders natively). */
data class DuaArticle(
    val id: Int,
    val title: String,
    val slug: String,
    val link: String?,
    /** Raw HTML body — the host's markup stack renders it (passthrough contract). */
    val contentHtml: String,
)

/** Taxonomy mapping from an article category slug to its Read domains. */
data class CategoryDomainMapping(
    val categorySlug: String,
    val primaryDomain: String,
    val secondaryDomains: List<String>,
    val sortWeight: Int,
)

/** Weighted taxonomy tag binding on any reading entity. */
data class TaggedReadingItem(
    val itemType: String,
    val itemId: String,
    val score: Double,
    val tag: String,
)

/** Unified FTS5 reading search result across articles, science, curated sets, and adhkar. */
data class ReadingSearchHit(
    val docId: Int,
    val itemType: String,
    val itemKey: String,
    val title: String,
    val subtitle: String,
    val categorySlug: String,
    val domain: String,
    val excerpt: String,
    val rank: Double,
)
