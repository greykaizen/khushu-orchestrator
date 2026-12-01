package com.khushu.orchestrator

import com.khushu.data.model.AsmaName
import com.khushu.data.model.AsmaPack
import com.khushu.data.model.CategoryDomainMapping
import com.khushu.data.model.Dua
import com.khushu.data.model.DuaArticle
import com.khushu.data.model.DuaArticleCategory
import com.khushu.data.model.DuaArticleInfo
import com.khushu.data.model.DuaCategory
import com.khushu.data.model.ReadingSearchHit
import com.khushu.data.model.TaggedReadingItem

/**
 * Read-only delegation over data-api retrieval — the host's content surface.
 *
 * DOCTRINE: delegation only, one line per call, never add logic here. Any
 * function needing domain knowledge belongs in data-api; any composite of
 * fetch+math belongs in a namespace. Data-api fetches are cheap by design
 * (CachingFetcher disk cache + source memoization) — direct content reads
 * through this surface carry no recomputation risk.
 *
 * This surface mirrors the full retrieval capability of KhushuContent so the
 * wall never blocks a host feature: quran (text/pages/atlases/search/mutashabihat),
 * mushaf addressing, recitations, adhan, dua/asma, sunnah books, islamic events,
 * catalogs (+ sync tracking), topics, similar-verse, wbw, chapter info.
 * (v1.6.0 closed the last gaps: quran FTS search, ayah words, mushafScript,
 * mutashabihat occurrences, topic relations, adhan.standard, catalog tracking.)
 */
class ContentNamespace internal constructor(private val o: KhushuOrchestrator) {

    // ── dua & dhikr ────────────────────────────────────────────────────────

    suspend fun duas(): List<Dua> = o.data.dua.duas()
    suspend fun dua(id: Int): Dua? = o.data.dua.dua(id)
    suspend fun duaCategories(): List<DuaCategory> = o.data.dua.categories()
    suspend fun allDuaCategories(): List<DuaCategory> = o.data.dua.allCategories()
    suspend fun duasBySubcategory(subcategory: String): List<Dua> =
        o.data.dua.bySubcategory(subcategory)
    suspend fun duaSearch(query: String, limit: Int = 40): List<Dua> =
        o.data.dua.search(query, limit)
    suspend fun readingCategoryDomains(): List<CategoryDomainMapping> =
        o.data.dua.categoryDomains()
    suspend fun relatedReadingsByDomain(domain: String, limit: Int = 24): List<TaggedReadingItem> =
        o.data.dua.relatedByDomain(domain, limit)
    suspend fun searchReadings(
        query: String,
        domainFilter: String? = null,
        limit: Int = 40,
    ): List<ReadingSearchHit> = o.data.dua.searchReadings(query, domainFilter, limit)

    suspend fun duaArticleCategories(): List<DuaArticleCategory> = o.data.dua.articleCategories()
    suspend fun duaArticles(): List<DuaArticleInfo> = o.data.dua.articles()
    suspend fun duaArticle(filePath: String): DuaArticle? = o.data.dua.article(filePath)

    /** Dua recitation audio (bytes of `assets/dua_dhikr/dua_{id}.opus`). */
    suspend fun duaAudio(id: Int): ByteArray? = o.data.dua.audio(id)

    /** Repo-relative mirror path for a dua's audio, or null (3 mirrorless entries). */
    suspend fun duaLocalAudioPath(id: Int): String? = o.data.dua.localAudioPath(id)

    // ── asma ul husna ──────────────────────────────────────────────────────

    val asmaLanguages: List<String> get() = o.data.dua.asmaLanguages
    suspend fun asmaPack(lang: String): AsmaPack? = o.data.dua.asmaPack(lang)
    suspend fun asmaName(lang: String, number: Int): AsmaName? = o.data.dua.asmaName(lang, number)

    // ── sunnah (per-book online read; offline .db via sunnah.attach) ───────

    suspend fun sunnahBookIndex(collectionId: String) = o.data.sunnahBooks.bookIndex(collectionId)
    suspend fun sunnahBook(collectionId: String, bookId: String, lang: String = "en") =
        o.data.sunnahBooks.book(collectionId, bookId, lang)

    // ── quran — text & metadata ────────────────────────────────────────────

    suspend fun surahs() = o.data.quran.surahs()
    suspend fun surah(number: Int) = o.data.quran.surah(number)
    suspend fun ayahTexts(surahNo: Int, script: String = "uthmani", includeAyahMarker: Boolean = false) =
        o.data.quran.ayahTexts(surahNo, script, includeAyahMarker)
    suspend fun ayahMeta(surahNo: Int) = o.data.quran.ayahMeta(surahNo)
    suspend fun ayahMeta(surahNo: Int, ayahNo: Int) = o.data.quran.ayahMeta(surahNo, ayahNo)
    suspend fun ayahBundle(surahNo: Int, ayahNo: Int) = o.data.quran.ayahBundle(surahNo, ayahNo)
    suspend fun navigation(type: com.khushu.data.model.NavigationType? = null) =
        o.data.quran.navigation(type)
    suspend fun searchAliases(surahNo: Int, langCode: String? = null) =
        o.data.quran.searchAliases(surahNo, langCode)

    /** Word-level ayah data (`kind` flags ayah-end marker glyphs). */
    suspend fun ayahWords(surahNo: Int, script: String = "uthmani", includeAyahMarker: Boolean = true) =
        o.data.quran.words(surahNo, script, includeAyahMarker)

    /**
     * Arabic full-text Quran search (FTS5, diacritic-stripped). Index builds
     * on first call on the single SQLite thread; pass [indexDb] on the FIRST
     * call to persist it across runs. Was unexposed pre-v1.6.0 — the wall
     * blocked Quran search while SunnahNamespace served hadith search.
     */
    suspend fun quranSearch(
        query: String,
        limit: Int = 20,
        offset: Int = 0,
        indexDb: java.io.File? = null,
    ): List<com.khushu.data.model.QuranSearchHit> =
        o.data.quran.search(query, limit, offset, indexDb)

    /** Rendering-script registry (ayah_words coverage). */
    suspend fun scripts() = o.data.quran.scripts()

    /** Available mushaf layouts (page-line map sources). */
    suspend fun mushafs() = o.data.quran.mushafs()

    /** Canonical word registry for a script — 1-based running word ids. */
    suspend fun wordRegistry(script: String) = o.data.quran.wordRegistry(script)

    /** Rendering script for a mushaf code (delegates; no corpus read). */
    fun mushafScript(mushafCode: String): String = o.data.quran.mushafScript(mushafCode)

    // ── quran — mushaf page addressing ─────────────────────────────────────

    suspend fun pageLines(mushaf: String, page: Int) = o.data.quran.pageLines(mushaf, page)
    suspend fun linesOfAyah(mushaf: String, surahNo: Int, ayahNo: Int) =
        o.data.quran.linesOfAyah(mushaf, surahNo, ayahNo)
    suspend fun pageOfAyah(mushaf: String, surahNo: Int, ayahNo: Int) =
        o.data.quran.pageOfAyah(mushaf, surahNo, ayahNo)

    // ── quran — glyph atlas ────────────────────────────────────────────────

    /** Glyph texture table (rects + bearings at bundle ppem). */
    suspend fun atlasGlyphTable(bundleId: String, sizeLabel: String = "6x") =
        o.data.quran.atlas.glyphTable(bundleId, sizeLabel)

    /** Word text → glyph placements (font units). */
    suspend fun atlasPlacementsByWord(bundleId: String, sizeLabel: String = "6x") =
        o.data.quran.atlas.placementsByWord(bundleId, sizeLabel)

    /**
     * One glyph texture page (PNG bytes) — the raster the host decodes and
     * draws `PositionedGlyph` rects from. Pair with [MushafNamespace.renderablePage].
     */
    suspend fun atlasTexture(bundleId: String, textureIndex: Int, sizeLabel: String = "6x"): ByteArray =
        o.data.quran.atlas.textureBytes(bundleId, textureIndex, sizeLabel)

    /** Surah-header icon reference (decoration slot art source). */
    suspend fun surahIcon(surahNo: Int): String? = o.data.quran.surahIcon(surahNo)
    suspend fun juzIcon(juzNo: Int): String? = o.data.quran.juzIcon(juzNo)
    suspend fun ayahReference(surahNo: Int, ayahNo: Int): String =
        o.data.quran.ayahReference(surahNo, ayahNo)

    // ── quran — translations/tafsirs/wbw ───────────────────────────────────

    suspend fun translationPacks(langCode: String? = null) =
        o.data.quran.translationPacks(langCode)
    suspend fun translationText(packId: String, surahNo: Int? = null) =
        o.data.quran.translationText(packId, surahNo)

    /** One ayah's translation from a pack (the reader's per-ayah text). */
    suspend fun translationForAyah(packId: String, surahNo: Int, ayahNo: Int) =
        o.data.quran.translationForAyah(packId, surahNo, ayahNo)

    /** Footnote rows of one ayah in a translation pack. */
    suspend fun translationFootnotes(packId: String, surahNo: Int, ayahNo: Int) =
        o.data.quran.translationFootnotes(packId, surahNo, ayahNo)

    suspend fun tafsirForSurah(slug: String, surahNo: Int, lang: String = "en") =
        o.data.quran.tafsirForSurah(slug, surahNo, lang)

    /** The tafsir segments covering one ayah (segments span verse ranges). */
    suspend fun tafsirForAyah(slug: String, surahNo: Int, ayahNo: Int, lang: String = "en") =
        o.data.quran.tafsirForAyah(slug, surahNo, ayahNo, lang)

    suspend fun wbwLanguages(v2: Boolean = true) = o.data.quran.wbwLanguages(v2)
    suspend fun wbwForSurah(surahNo: Int, lang: String = "en", v2: Boolean = true) =
        o.data.quran.wbwForSurah(surahNo, lang, v2)
    suspend fun wbwWord(surahNo: Int, ayahNo: Int, wordIndex: Int, lang: String = "en", v2: Boolean = true) =
        o.data.quran.wbwWord(surahNo, ayahNo, wordIndex, lang, v2)

    /**
     * The WBW words of one ayah, joined to their Arabic text — the reader's
     * per-word view (word → transliteration → meaning).
     */
    suspend fun wbwWords(surahNo: Int, ayahNo: Int, lang: String = "en", v2: Boolean = true) =
        o.data.quran.wbwWords(surahNo, ayahNo, lang, v2)

    /**
     * The WBW rows of a WHOLE surah (ayah no → words) — one read for a reader
     * showing the surah.
     */
    suspend fun wbwWordsForSurah(surahNo: Int, lang: String = "en", v2: Boolean = true) =
        o.data.quran.wbwWordsForSurah(surahNo, lang, v2)

    // ── availability (the honest "is this content here?" probe) ─────────────

    /** Whether a translation pack is available (installed pack or remote corpus). */
    suspend fun translationAvailable(packId: String) = o.data.quran.hasPack("translation-$packId")

    /** Whether a tafsir book is available. */
    suspend fun tafsirAvailable(slug: String) = o.data.quran.hasPack("tafsir-$slug")

    /** Whether a word-by-word language pack is available. */
    suspend fun wbwAvailable(lang: String) = o.data.quran.hasPack("wbw-$lang")

    suspend fun chapterInfo(surahNo: Int, lang: String = "en") =
        o.data.quran.chapterInfo(surahNo, lang)
    suspend fun chapterInfoVariants(surahNo: Int, lang: String = "en") =
        o.data.quran.chapterInfoVariants(surahNo, lang)

    // ── quran — topics & similar verses ────────────────────────────────────

    suspend fun similarTo(ayahId: Int) = o.data.quran.similarTo(ayahId)

    /**
     * The ayahs the corpus records as similar to this one, with the evidence
     * behind every match (matched words, coverage %, score, word ranges) and
     * the matched ayah's text.
     */
    suspend fun similarVerses(surahNo: Int, ayahNo: Int, limit: Int = 20) =
        o.data.quran.similarVerses(surahNo, ayahNo, limit)

    suspend fun mutashabihatPhrases() = o.data.quran.mutashabihatPhrases()
    suspend fun mutashabihatOccurrences(phraseId: Int) =
        o.data.quran.mutashabihatOccurrences(phraseId)
    suspend fun topics(type: String? = null) = o.data.quran.topics(type)
    suspend fun topic(id: Int) = o.data.quran.topic(id)
    suspend fun topicBySlug(slug: String) = o.data.quran.topicBySlug(slug)
    suspend fun topicsForAyah(ayahId: Int) = o.data.quran.topicsForAyah(ayahId)
    suspend fun topicRelations(topicId: Int, type: String? = null) =
        o.data.quran.topicRelations(topicId, type)

    // ── recitations ────────────────────────────────────────────────────────

    suspend fun recitationReciters() = o.data.quran.reciters()
    suspend fun recitationReciter(id: String) = o.data.quran.reciter(id)
    suspend fun chapterTimings(reciterId: String, surahNo: Int) =
        o.data.quran.chapterTimings(reciterId, surahNo)
    suspend fun verseTimings(reciterId: String, surahNo: Int) =
        o.data.quran.verseTimings(reciterId, surahNo)

    // ── islamic events (display entries) ───────────────────────────────────

    suspend fun islamicEvents() = o.data.islamicEvents.all()
    suspend fun islamicEventsForHijriMonth(month: Int) =
        o.data.islamicEvents.forHijriMonth(month)
    suspend fun islamicEventPacks() = o.data.islamicEvents.packs()
    suspend fun islamicEventLocalizations() = o.data.islamicEvents.localizations()
    suspend fun hijriMonthNamesByLocale() = o.data.islamicEvents.monthNamesByLocale()
    suspend fun countryHijriDataset() = o.data.islamicEvents.countryDataset()

    // ── adhan catalog ──────────────────────────────────────────────────────

    suspend fun adhanEntries() = o.data.adhan.entries()
    suspend fun adhanReciters() = o.data.adhan.reciters()
    suspend fun adhanByReciter(name: String) = o.data.adhan.byReciter(name)
    suspend fun adhanEntry(id: String) = o.data.adhan.entry(id)

    /** Adhan audio bytes (donor-collected recordings). */
    suspend fun adhanAudio(id: String): ByteArray? = o.data.adhan.audio(id)

    /** Standard-style entries only (excludes Fajr-only / Eid-Takbir variants). */
    suspend fun adhanStandard() = o.data.adhan.standard()

    // ── catalogs (discovery manifests) ─────────────────────────────────────

    suspend fun catalogTranslations() = o.data.catalogs.translations()
    suspend fun catalogTafsirs() = o.data.catalogs.tafsirs()
    suspend fun catalogWbw(v2: Boolean = false) = o.data.catalogs.wbw(v2)
    suspend fun catalogFonts() = o.data.catalogs.fonts()
    suspend fun catalogWebLinks() = o.data.catalogs.webLinks()

    // ── catalog sync tracking (download-state bookkeeping) ─────────────────

    /** Which [catalogTranslations] entries are stale vs the installed versions. */
    fun catalogPendingUpdates(entries: List<com.khushu.data.model.CatalogEntry>): List<com.khushu.data.model.DownloadState> =
        o.data.catalogs.pendingUpdates(entries)

    /** Record that pack [packId] at [version] is now installed (after orch.downloads completes it). */
    fun catalogMarkDownloaded(packId: String, version: Long) =
        o.data.catalogs.markDownloaded(packId, version)

    // ── curated ────────────────────────────────────────────────────────────

    suspend fun curatedExclusiveVerses(set: com.khushu.data.content.VerseSet, lang: String = "en") =
        o.data.curated.exclusiveVerses(set, lang)
    suspend fun curatedExclusiveVerse(set: com.khushu.data.content.VerseSet, id: String, lang: String = "en") =
        o.data.curated.exclusiveVerse(set, id, lang)
    suspend fun curatedExclusiveVerseLanguages(set: com.khushu.data.content.VerseSet) =
        o.data.curated.exclusiveVerseLanguages(set)
    suspend fun curatedRecommendedRules() = o.data.curated.recommendedRules()
    suspend fun curatedRecommendedTexts(lang: String = "en") = o.data.curated.recommendedTexts(lang)
    suspend fun curatedScienceTopics() = o.data.curated.scienceTopics()
}
