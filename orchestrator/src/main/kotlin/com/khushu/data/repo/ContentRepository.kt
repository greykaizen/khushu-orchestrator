package com.khushu.data.repo

import com.khushu.data.atlas.AtlasBundleInfo
import com.khushu.data.atlas.AtlasBundleSource
import com.khushu.data.atlas.AtlasCatalogSource
import com.khushu.data.atlas.AtlasGlyphPlacement
import com.khushu.data.atlas.AtlasLayerRoot
import com.khushu.data.atlas.AtlasLayoutRoot
import com.khushu.data.atlas.AtlasMetaRoot
import com.khushu.data.catalog.CatalogSource
import com.khushu.data.catalog.SyncTracker
import com.khushu.data.content.CuratedContentSource
import com.khushu.data.content.RecommendedSource
import com.khushu.data.content.ScienceTopic
import com.khushu.data.content.ScienceTopicsSource
import com.khushu.data.content.SimilarVersesSource
import com.khushu.data.content.SqlScienceSource
import com.khushu.data.content.SqlSelectionSource
import com.khushu.data.content.SqlTopicsSource
import com.khushu.data.content.TopicsSource
import com.khushu.data.content.VerseSet
import com.khushu.data.model.AyahMeta
import com.khushu.data.model.AyahText
import com.khushu.data.model.AyahBundle
import com.khushu.data.model.AyahWord
import com.khushu.data.model.WordKind
import com.khushu.data.model.Book
import com.khushu.data.dua.DuaSource
import com.khushu.data.dua.AsmaSource
import com.khushu.data.dua.SqlDuaSource
import com.khushu.data.store.AssetResolver
import com.khushu.data.store.SqlEventsSource
import com.khushu.data.store.SqlStore
import com.khushu.data.store.SqlStoreResolver
import com.khushu.data.store.SqlWbwSource
import com.khushu.data.quran.SqlQuranSource
import com.khushu.data.quran.SqlTafsirSource
import com.khushu.data.quran.SqlTranslationSource
import com.khushu.data.sunnah.SunnahBookSource
import com.khushu.data.model.AdhanEntry
import com.khushu.data.model.AdhanReciter
import com.khushu.data.model.CategoryDomainMapping
import com.khushu.data.model.ReadingSearchHit
import com.khushu.data.model.TaggedReadingItem
import com.khushu.data.transport.CachingFetcher
import com.khushu.data.transport.DownloadedItemView
import com.khushu.data.transport.DownloadsSnapshot
import com.khushu.data.plans.CollectionPlan
import com.khushu.data.plans.PlanFactory
import com.khushu.data.plans.DownloadsLedger
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicLong
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import com.khushu.data.model.AsmaName
import com.khushu.data.model.AsmaPack
import com.khushu.data.adaptive.AdaptiveContext
import com.khushu.data.adaptive.AdaptiveDuaSection
import com.khushu.data.adaptive.DuaTimeSlot
import com.khushu.data.adaptive.SlotWindows
import com.khushu.data.model.Dua
import com.khushu.data.model.DuaArticle
import com.khushu.data.model.DuaArticleCategory
import com.khushu.data.model.DuaArticleInfo
import com.khushu.data.model.DuaCategory
import com.khushu.data.model.CatalogEntry
import com.khushu.data.model.Chapter
import com.khushu.data.model.DownloadState
import com.khushu.data.model.FontFileEntry
import com.khushu.data.model.FontPackEntry
import com.khushu.data.model.Grade
import com.khushu.data.model.Hadith
import com.khushu.data.model.HadithCollection
import com.khushu.data.model.MushafInfo
import com.khushu.data.model.NavigationType
import com.khushu.data.model.NavigationUnit
import com.khushu.data.model.PageLine
import com.khushu.data.model.QuranSearchHit
import com.khushu.data.model.RegistryWord
import com.khushu.data.model.ScriptInfo
import com.khushu.data.model.Scholar
import com.khushu.data.model.SearchResultRow
import com.khushu.data.model.SimilarVerse
import com.khushu.data.model.MutashabihatPhrase
import com.khushu.data.model.MutashabihatOccurrence
import com.khushu.data.model.Surah
import com.khushu.data.model.TafsirEntry
import com.khushu.data.model.Topic
import com.khushu.data.model.TopicRelation
import com.khushu.data.model.TranslatedAyah
import com.khushu.data.model.TranslationPackInfo
import com.khushu.data.model.WbwPackEntry
import com.khushu.data.model.ChapterInfo
import com.khushu.data.model.ChapterInfoVariant
import com.khushu.data.model.ChapterTimings
import com.khushu.data.model.QuranGlyphTable
import com.khushu.data.model.ReciterInfo
import com.khushu.data.model.TafsirSegment
import com.khushu.data.model.VerseTiming
import com.khushu.data.model.WbwWord
import com.khushu.data.model.WbwWordRow
import com.khushu.data.model.SimilarAyahMatch
import com.khushu.data.model.TranslationFootnote
import com.khushu.data.quran.ChapterInfoSource
import com.khushu.data.quran.MushafLayoutSource
import com.khushu.data.quran.SqlMushafLayoutSource
import com.khushu.data.quran.QuranMetadataSource
import com.khushu.data.quran.QuranGlyphSource
import com.khushu.data.quran.QuranScriptSource
import com.khushu.data.quran.QuranSearchIndex
import com.khushu.data.quran.RecitationSource
import com.khushu.data.quran.TafsirSource
import com.khushu.data.quran.TranslationCatalogSource
import com.khushu.data.quran.TranslationPackSource
import com.khushu.data.quran.WbwSource
import com.khushu.data.sunnah.HadithSearchRepository
import com.khushu.data.sunnah.IndexBuildSummary
import com.khushu.data.sunnah.LocalHadithRepository
import com.khushu.data.transport.ContentFetcher
import java.io.File

/** The script the SQL corpus carries (the one the reader renders). */
private const val UTHMANI_SCRIPT = "uthmani"

/**
 * Single entry point for khushu content — the retrieval half of the Khushu
 * stack (computation lives in khushu-engine; the two never depend on each
 * other).
 *
 * ```kotlin
 * val content = KhushuContent(fetcher)          // online or offline transport
 * val fatiha = content.quran.ayahTexts(1)       // suspend
 * val packs  = content.quran.translationPacks("en")
 * val duas   = content.dua.duas()               // 491 duas (lifewithallah corpus)
 *
 * // Sunnah needs local .db corpora (SQLite cannot stream from a URL):
 * val sunnah = content.attachSunnah(corporaRoot = File("inventory/hadiths"))
 * val hadith = sunnah.hadith("bukhari_urn_100010", lang = "en")
 * ```
 *
 * All Quran-side calls work through the injected [ContentFetcher] — a remote
 * GitHub-raw transport for streaming mode, or [com.khushu.data.transport.LocalFetcher]
 * against a checkout for offline mode.
 *
 * SQLITE CONFINEMENT (v1.6.0): every SQLite touch in this instance — the
 * sunnah corpora, their FTS side index, and the quran FTS index — runs on
 * [sqlDispatcher] (single-threaded). JDBC `Connection`s are not thread-safe
 * and are shared per repository; one executor serializes them all. [close]
 * also runs on it, so an in-flight query can never race the teardown.
 */
class KhushuContent(
    /**
     * Legacy JSON transport. Optional since v1.7.6: hosts going fully
     * pack/Turso-backed pass null — every domain must then be served by the
     * [resolver] or it throws. Non-null keeps the JSON fallback per domain.
     */
    fetcher: ContentFetcher?,
    /**
     * Host-provided SQL resolver (pack / Turso). When it yields a store for a
     * domain, that domain's Api serves SQL-backed reads and never touches the
     * JSON transport; null keeps the legacy JSON path. Resolver calls happen
     * per request — a pack installed (or deleted) later flips that domain
     * without a restart.
     */
    private val resolver: SqlStoreResolver? = null,
    /**
     * Scoped transport for the glyph-atlas bundle zips (v1.7.7). Atlas zips are
     * binary releases, not SQL — hosts going JSON-less download the bundle and
     * inject a file-backed fetcher here without reopening the JSON path for any
     * other domain. Null falls back to [fetcher] (legacy hosts unchanged).
     */
    atlasFetcher: ContentFetcher? = null,
) : AutoCloseable {

    /** True when a JSON fallback exists for domains the resolver doesn't cover. */
    internal val hasJson: Boolean = fetcher != null

    /** Stand-in transport for JSON-less construction: every JSON-only call fails
     *  fast with a clear message instead of a null-dereference deep in a source. */
    private val jsonLessFetcher = ContentFetcher { path ->
        throw IllegalStateException(
            "No ContentFetcher configured: '$path' is JSON-only. Provide a resolver store for this domain or pass a fetcher."
        )
    }

    /** The one thread every SQLite statement in this instance runs on. */
    @OptIn(ExperimentalCoroutinesApi::class)
    internal val sqlDispatcher: CoroutineDispatcher = Dispatchers.IO.limitedParallelism(1)

    val quran: QuranApi = QuranApi(fetcher ?: jsonLessFetcher, sqlDispatcher, resolver, atlasFetcher)
    val catalogs: CatalogApi = CatalogApi(fetcher ?: jsonLessFetcher)
    val curated: CuratedApi = CuratedApi(fetcher ?: jsonLessFetcher, packStore = { id -> resolver?.resolve(id) })
    val dua: DuaApi = DuaApi(fetcher ?: jsonLessFetcher, resolver, jsonAvailable = fetcher != null)
    val adhan: AdhanApi = AdhanApi(fetcher ?: jsonLessFetcher)
    val islamicEvents: IslamicEventsApi = IslamicEventsApi(fetcher, resolver)

    /** Download/space management — available only when the injected fetcher
     *  is (or wraps) a [com.khushu.data.transport.CachingFetcher]. */
    val downloads: DownloadsApi = DownloadsApi(fetcher ?: jsonLessFetcher)

    /** Per-book sunnah reading — ONLINE path over the sliced corpus
     *  (inventory/hadiths/{c}/books/{lang}/{c}_bNN.json), cached by the
     *  transport when it caches; works WITHOUT [attachSunnah]. The local .db
     *  surface ([attachSunnah]) remains the search-heavy offline path. */
    val sunnahBooks: SunnahBookSource = SunnahBookSource(fetcher ?: jsonLessFetcher)

    private var sunnahRepo: LocalHadithRepository? = null
    private var sunnahSearch: HadithSearchRepository? = null

    /**
     * Attach the hadith layer over locally-synced corpora
     * (`inventory/hadiths/{collection}.db` files after download).
     */
    fun attachSunnah(
        corporaRoot: File,
        scholarsDb: File? = File(corporaRoot, "scholars_info.db"),
        searchIndexDb: File? = null,
    ): SunnahApi {
        closeSunnah()
        val repo = LocalHadithRepository(corporaRoot, scholarsDb?.takeIf { it.exists() })
        val search = HadithSearchRepository(corporaRoot, searchIndexDb)
        sunnahRepo = repo
        sunnahSearch = search
        return SunnahApi(repo, search)
    }

    override fun close() {
        closeSunnah()
        quran.close()
    }

    /** Close the attached sunnah corpora without tearing down the content instance. */
    fun closeSunnahOnly() {
        closeSunnah()
    }

    private fun closeSunnah() {
        sunnahRepo?.close()
        sunnahSearch?.close()
        sunnahRepo = null
        sunnahSearch = null
    }
}

/** Quran surface: text, words, translations, metadata, navigation, layout, search, insight. */
class QuranApi internal constructor(
    private val fetcher: ContentFetcher,
    /** Single SQLite thread shared with the sunnah layer — see [KhushuContent]. */
    private val sqlDispatcher: CoroutineDispatcher,
    /** Pack/Turso resolver: layout + registry reads serve SQL when it yields the quran-core store (v1.7.7). */
    private val resolver: SqlStoreResolver? = null,
    /** Scoped transport for the glyph-atlas bundle zips — hosts going JSON-less inject a file-backed one (v1.7.7). */
    atlasFetcher: ContentFetcher? = null,
) : AutoCloseable {

    private val scriptSource = QuranScriptSource(fetcher)
    private val metadata = QuranMetadataSource(fetcher)
    private val glyphs = QuranGlyphSource(fetcher)
    private val layout = MushafLayoutSource(fetcher)

    /** Atlas zips ride their OWN transport: file-backed hosts pass [atlasFetcher]; the
     *  main fetcher stays the fallback so legacy hosts keep working unchanged. */
    val atlas = QuranAtlasApi(atlasFetcher ?: fetcher)

    // Single-slot memo: the resolver typically returns one stable quran-core store,
    // so one [SqlMushafLayoutSource] lives for the process (line/registry caches hold).
    private var sqlLayoutKey: com.khushu.data.store.SqlStore? = null
    private var sqlLayout: SqlMushafLayoutSource? = null

    private suspend fun sqlLayoutIfResolvable(): SqlMushafLayoutSource? {
        val store = resolver?.resolve("quran-core") ?: return null
        if (sqlLayoutKey !== store) {
            sqlLayout = SqlMushafLayoutSource(store)
            sqlLayoutKey = store
        }
        return sqlLayout
    }

    /**
     * The host-resolved store for a logical pack id ("quran-core",
     * "translation-<packId>", "tafsir-<slug>", "wbw-<lang>"), or null when the
     * host has neither an installed pack nor a remote corpus for it.
     *
     * Resolved per call on purpose: a pack installed (or deleted) later flips
     * the domain without a restart.
     */
    private suspend fun packStore(packId: String): SqlStore? = resolver?.resolve(packId)

    /**
     * Whether a pack-backed source exists for a logical pack id — the honest
     * "is this content available?" probe a host asks before it renders an
     * empty state (no exception, no fetch).
     */
    suspend fun hasPack(packId: String): Boolean = packStore(packId) != null
    private val translations = TranslationPackSource(fetcher, catalog = TranslationCatalogSource(fetcher))
    private val similar = SimilarVersesSource(fetcher)
    private val topics = TopicsSource(fetcher)
    private val chapterInfo = ChapterInfoSource(fetcher)
    private val wbw = WbwSource(fetcher)
    private val tafsir = TafsirSource(fetcher)
    private val recitations = RecitationSource(fetcher)

    /**
     * Quran FTS index — CREATED ON [sqlDispatcher] (the single SQLite thread)
     * at first [searchQuran] call: one instance, no lazy-init race (v1.6.0:
     * the old `?: create` could leak a second connection under concurrency).
     * The first call wins on [indexDb]; pass it on the FIRST search (host app
     * start) to persist the index across runs — later calls reuse whatever
     * exists (null → in-memory, rebuilt per process, ~1 s).
     */
    @Volatile
    private var searchIndex: QuranSearchIndex? = null

    internal suspend fun searchQuran(
        query: String,
        limit: Int = 20,
        offset: Int = 0,
        indexDb: File? = null,
    ): List<com.khushu.data.model.QuranSearchHit> = withContext(sqlDispatcher) {
        val idx = searchIndex ?: QuranSearchIndex(fetcher, indexDb = indexDb)
            .also { searchIndex = it }
        idx.search(query, limit, offset)
    }


    // ── metadata ────────────────────────────────────────────────────────────

    suspend fun surahs(): List<Surah> = metadata.surahs()
    suspend fun surah(number: Int): Surah? = metadata.surah(number)
    suspend fun ayahMeta(surahNo: Int): List<AyahMeta> = metadata.ayahMeta(surahNo)
    suspend fun ayahMeta(surahNo: Int, ayahNo: Int): AyahMeta? = metadata.ayahMeta(surahNo, ayahNo)
    suspend fun navigation(type: NavigationType? = null): Map<NavigationType, List<NavigationUnit>> =
        metadata.navigation(type)
    suspend fun mushafs(): List<MushafInfo> = metadata.registry().second
    suspend fun scripts(): List<ScriptInfo> = metadata.registry().first
    suspend fun searchAliases(surahNo: Int, langCode: String? = null): Map<String, List<String>> =
        metadata.searchAliases(surahNo, langCode)

    // ── decorative glyphs ──────────────────────────────────────────────────

    /**
     * PUA glyph table (surah icons, juz icons, bismillah, frames, markers,
     * reference decorations) — render with the `quran_icons` font pack
     * (`fonts/available_fonts_info.json`).
     */
    suspend fun glyphTable(): QuranGlyphTable = glyphs.table()

    /** Ready-to-render surah header icon: number glyph + prefix (donor RTL order). */
    suspend fun surahIcon(surahNo: Int): String? = glyphs.surahIcon(surahNo)

    /** Ready-to-render juz icon (render with `quran_common`). */
    suspend fun juzIcon(juzNo: Int): String? = glyphs.juzIcon(juzNo)

    /** Decorated inline ayah reference ﴿s:a﴾ with donor RLM guards. */
    suspend fun ayahReference(surahNo: Int, ayahNo: Int): String = glyphs.ayahReference(surahNo, ayahNo)

    // ── text & words ────────────────────────────────────────────────────────

    /**
     * Plain ayah texts for a surah.
     * Script keys: `uthmani`, `indopak`, `kfqpc_v1` (see `inventory/quran_scripts/`).
     */
    suspend fun ayahTexts(
        surahNo: Int,
        script: String = "uthmani",
        includeAyahMarker: Boolean = false,
    ): List<AyahText> = scriptSource.ayahTexts(script, surahNo, includeAyahMarker)

    /**
     * Word-level data; `kind` flags ayah-end marker glyphs.
     *
     * The `quran-core` pack serves the uthmani script (one query for the whole
     * surah); other scripts stay on the JSON path.
     */
    suspend fun words(
        surahNo: Int,
        script: String = "uthmani",
        includeAyahMarker: Boolean = true,
    ): List<AyahWord> {
        if (script == UTHMANI_SCRIPT) {
            val store = packStore("quran-core")
            if (store != null) {
                val sql = SqlQuranSource(store).surahWords(surahNo)
                if (sql.isNotEmpty()) {
                    return if (includeAyahMarker) sql else sql.filter { it.kind == WordKind.TEXT }
                }
            }
        }
        return scriptSource.words(script, surahNo, includeAyahMarker)
    }

    // ── grouped composite ──────────────────────────────────────────────────

    /**
     * EVERYTHING about one ayah in a single call (v-next): texts in any
     * scripts, any number of translations, word-by-word rows in any
     * languages, tafsir segments from any slugs covering this ayah, and
     * per-reciter word-timing anchors. Each selection list is independent —
     * the host iterates the returned maps to render side-by-side views
     * (e.g. two translations + Arabic + one tafsir).
     *
     * Cost note: this composes the per-surah sources, so it fetches at most
     * one pack per requested item — the same lazy granularity as individual
     * calls, just batched for the host.
     */
    suspend fun ayahBundle(
        surahNo: Int,
        ayahNo: Int,
        scripts: List<String> = listOf("uthmani"),
        translationPacks: List<String> = emptyList(),
        wbwLanguages: List<String> = emptyList(),
        tafsirSlugs: List<String> = emptyList(),
        reciters: List<String> = emptyList(),
        tafsirLang: String = "en",
    ): AyahBundle {
        val texts = scripts.associateWith { script ->
            scriptSource.ayahTexts(script, surahNo)
                .firstOrNull { it.ayahNo == ayahNo }?.text ?: ""
        }
        val translations = translationPacks.associateWith { pack ->
            translations.verses(pack, surahNo)
                .firstOrNull { it.ayahNo == ayahNo }?.text ?: ""
        }
        val wbw = wbwLanguages.associateWith { lang ->
            wbw.forSurah(surahNo, lang)[ayahNo] ?: emptyMap()
        }
        val tafsirs = tafsirSlugs.associateWith { slug ->
            tafsir.forSurah(slug, surahNo, tafsirLang)
                .filter { seg -> ayahNo >= seg.fromVerse && ayahNo <= seg.toVerse }
        }
        val timings = reciters.mapNotNull { reciterId ->
            val verse = recitations.verseTimings(reciterId, surahNo)
                .firstOrNull { it.verse == ayahNo } ?: return@mapNotNull null
            reciterId to verse
        }.toMap()
        return AyahBundle(
            surahNo = surahNo,
            ayahNo = ayahNo,
            texts = texts,
            translations = translations,
            wbw = wbw,
            tafsirs = tafsirs,
            recitationTimings = timings,
        )
    }

    // ── translations ────────────────────────────────────────────────────────

    suspend fun translationPacks(langCode: String? = null): List<TranslationPackInfo> =
        packStore("quran-core")?.let { SqlTranslationSource("", it).packs(langCode) }
            ?: translations.availablePacks(langCode)

    suspend fun translationText(packId: String, surahNo: Int? = null): List<TranslatedAyah> {
        val store = packStore("translation-$packId")
        if (store != null) {
            val src = SqlTranslationSource(packId, store)
            return if (surahNo == null) src.allAyahs() else src.ayahs(surahNo)
        }
        return translations.verses(packId, surahNo)
    }

    /**
     * One ayah's translation from a pack — the reader's per-ayah text.
     * The `translation-<packId>` pack serves it; the JSON corpus is the fallback.
     *
     * A pack that simply does not carry this ayah answers null — it never falls
     * through to the JSON path (an installed pack IS the truth).
     */
    suspend fun translationForAyah(packId: String, surahNo: Int, ayahNo: Int): TranslatedAyah? {
        val store = packStore("translation-$packId")
        return if (store != null) SqlTranslationSource(packId, store).ayah(surahNo, ayahNo)
        else translations.verses(packId, surahNo).firstOrNull { it.ayahNo == ayahNo }
    }

    /**
     * Footnote rows of one ayah in a translation pack (the donor keeps footnote
     * markers inline in the text; the rows carry the note bodies).
     */
    suspend fun translationFootnotes(packId: String, surahNo: Int, ayahNo: Int): List<TranslationFootnote> =
        packStore("translation-$packId")
            ?.let { SqlTranslationSource(packId, it).footnotes(surahNo, ayahNo) }
            .orEmpty()

    // ── tafsir ──────────────────────────────────────────────────────────────

    /** Tafsir books are listed via [CatalogApi.tafsirs]; here: content by slug. */
    suspend fun tafsirForSurah(slug: String, surahNo: Int, lang: String = "en"): List<TafsirSegment> =
        packStore("tafsir-$slug")?.let { SqlTafsirSource(slug, it).forSurah(surahNo) }
            ?: tafsir.forSurah(slug, surahNo, lang)

    /**
     * The tafsir segments covering ONE ayah (a segment spans a verse range, so
     * an ayah can fall inside a longer commentary). The `tafsir-<slug>` pack
     * serves it; the JSON corpus is the fallback.
     */
    suspend fun tafsirForAyah(
        slug: String,
        surahNo: Int,
        ayahNo: Int,
        lang: String = "en",
    ): List<TafsirSegment> {
        val store = packStore("tafsir-$slug")
        val segments = if (store != null) SqlTafsirSource(slug, store).forSurah(surahNo)
        else tafsir.forSurah(slug, surahNo, lang)
        return segments.filter { ayahNo >= it.fromVerse && ayahNo <= it.toVerse }
    }

    // ── word-by-word ────────────────────────────────────────────────────────

    suspend fun wbwLanguages(v2: Boolean = true): List<String> = wbw.availableLanguages(v2)

    /** WBW data of one surah: ayahNo → wordIndex (0-based) → [WbwWord]. */
    suspend fun wbwForSurah(surahNo: Int, lang: String = "en", v2: Boolean = true): Map<Int, Map<Int, WbwWord>> =
        packStore("wbw-$lang")?.let { store ->
            val src = SqlWbwSource(store)
            val version = if (v2) 2 else 1
            src.langPack(lang, version).forSurah(surahNo)
        } ?: wbw.forSurah(surahNo, lang, v2)

    suspend fun wbwWord(surahNo: Int, ayahNo: Int, wordIndex: Int, lang: String = "en", v2: Boolean = true): WbwWord? {
        val store = packStore("wbw-$lang")
        return if (store != null) {
            val src = SqlWbwSource(store)
            src.wordsForAyah(surahNo * 1000 + ayahNo, lang, if (v2) 2 else 1).getOrNull(wordIndex)
        } else {
            wbw.word(surahNo, ayahNo, wordIndex, lang, v2)
        }
    }

    /**
     * The WBW words of ONE ayah, joined to their Arabic text — the reader's
     * per-word view (word → transliteration → meaning).
     *
     * The `wbw-<lang>` pack serves the glosses and the `quran-core` pack the
     * Arabic words; both tokenize an ayah the same way, so the join is by
     * index. The pack's ordinals include the trailing ayah-end marker, which
     * carries no gloss of its own.
     */
    suspend fun wbwWords(
        surahNo: Int,
        ayahNo: Int,
        lang: String = "en",
        v2: Boolean = true,
    ): List<WbwWordRow> {
        val ayahId = surahNo * 1000 + ayahNo
        val store = packStore("wbw-$lang")
        val glosses: List<WbwWord?> = if (store != null) {
            val src = SqlWbwSource(store)
            val version = if (v2) 2 else 1
            val rows = src.wordsForAyah(ayahId, lang, version)
            if (rows.isEmpty() && version != 1) src.wordsForAyah(ayahId, lang, 1) else rows
        } else {
            // JSON corpus fallback: the same glosses, keyed by word index.
            wbw.forSurah(surahNo, lang, v2)[ayahNo]
                ?.toSortedMap()
                ?.map { it.value }
                ?: emptyList()
        }
        if (glosses.isEmpty()) return emptyList()
        val arabic = packStore("quran-core")
            ?.let { SqlQuranSource(it).uthmaniWords(surahNo, ayahNo).map { it.text } }
            .orEmpty()
        return glosses.mapIndexed { i, w ->
            WbwWordRow(
                index = i,
                arabic = arabic.getOrNull(i) ?: "",
                translation = w?.translation ?: "",
                transliteration = w?.transliteration,
            )
        }
    }

    /**
     * The WBW rows of a WHOLE surah, joined to their Arabic words — one read
     * for the reader's per-word view (a reader shows a surah, not one ayah at
     * a time). Ayah no → words, in reading order.
     */
    suspend fun wbwWordsForSurah(
        surahNo: Int,
        lang: String = "en",
        v2: Boolean = true,
    ): Map<Int, List<WbwWordRow>> {
        val store = packStore("wbw-$lang") ?: return emptyMap()
        val src = SqlWbwSource(store)
        val version = if (v2) 2 else 1
        var glosses = src.wordsForSurah(surahNo, lang, version)
        if (glosses.isEmpty() && version != 1) glosses = src.wordsForSurah(surahNo, lang, 1)
        if (glosses.isEmpty()) return emptyMap()
        val arabic = packStore("quran-core")
            ?.let { SqlQuranSource(it).wordsForSurah(surahNo) }
            .orEmpty()
        return glosses.mapValues { (ayahId, words) ->
            val ayahWords = arabic[ayahId].orEmpty()
            words.mapIndexed { i, w ->
                WbwWordRow(
                    index = i,
                    arabic = ayahWords.getOrNull(i) ?: "",
                    translation = w?.translation ?: "",
                    transliteration = w?.transliteration,
                )
            }
        }
    }

    // ── chapter info ────────────────────────────────────────────────────────

    suspend fun chapterInfo(
        surahNo: Int,
        lang: String = "en",
        variant: ChapterInfoVariant = ChapterInfoVariant.DEFAULT,
    ): ChapterInfo? = chapterInfo.info(surahNo, lang, variant)

    suspend fun chapterInfoVariants(surahNo: Int, lang: String = "en"): List<ChapterInfoVariant> =
        chapterInfo.availableVariants(surahNo, lang)

    // ── recitations ─────────────────────────────────────────────────────────

    /** Reciter catalog (audio stays on the external host via `urlTemplate`). */
    suspend fun reciters(): List<ReciterInfo> = recitations.reciters()

    suspend fun reciter(id: String): ReciterInfo? = recitations.reciter(id)

    /** Verse- and word-level audio timing anchors of one surah. */
    suspend fun chapterTimings(reciterId: String, surahNo: Int): ChapterTimings? =
        recitations.chapterTimings(reciterId, surahNo)

    suspend fun verseTimings(reciterId: String, surahNo: Int): List<VerseTiming> =
        recitations.verseTimings(reciterId, surahNo)

    // ── mushaf layout ───────────────────────────────────────────────────────

    suspend fun pageLines(mushaf: String, page: Int): List<PageLine> {
        val sql = sqlLayoutIfResolvable()
        val lines = sql?.pageLines(mushaf, page)
        if (lines != null && lines.isNotEmpty()) return lines
        return layout.pageLines(mushaf, page)
    }

    /** Rendering script for a mushaf code (atlas bundle + word registry addressing). */
    fun mushafScript(mushafCode: String): String = layout.mushafScriptOf(mushafCode)
    suspend fun linesOfAyah(mushaf: String, surahNo: Int, ayahNo: Int): List<PageLine> {
        val sql = sqlLayoutIfResolvable()
        val lines = sql?.linesOfAyah(mushaf, surahNo, ayahNo)
        if (lines != null && lines.isNotEmpty()) return lines
        return layout.linesOfAyah(mushaf, surahNo, ayahNo)
    }
    suspend fun pageOfAyah(mushaf: String, surahNo: Int, ayahNo: Int): Int? {
        val sql = sqlLayoutIfResolvable()
        sql?.pageOfAyah(mushaf, surahNo, ayahNo)?.let { return it }
        return layout.pageOfAyah(mushaf, surahNo, ayahNo)
    }

    /** Canonical word registry (ayah order) for a rendering script. */
    suspend fun wordRegistry(script: String): List<RegistryWord> {
        val sql = sqlLayoutIfResolvable()
        val words = sql?.words(script)
        if (words != null && words.isNotEmpty()) return words
        return layout.words(script)
    }

    // ── insight: similarity, mutashabihat, topics ───────────────────────────

    suspend fun similarTo(ayahId: Int): List<SimilarVerse> = similar.similarTo(ayahId)

    /**
     * The ayahs the corpus records as similar to this one, WITH the evidence
     * behind every match: matched word count, coverage %, score and the
     * matched word-index ranges (so a reader can see WHICH words repeat).
     *
     * The `quran-core` pack serves it; the JSON corpus is the fallback.
     */
    suspend fun similarVerses(surahNo: Int, ayahNo: Int, limit: Int = 20): List<SimilarAyahMatch> {
        val ayahId = surahNo * 1000 + ayahNo
        val store = packStore("quran-core")
        val rows = if (store != null) SqlSelectionSource(store).similarTo(ayahId)
        else similar.similarTo(ayahId)
        if (rows.isEmpty()) return emptyList()
        val texts = store?.let { SqlQuranSource(it).wordsForAyahs(rows.map { r -> r.matchedAyahId }) }
            .orEmpty()
        return rows.map { r ->
            val id = r.matchedAyahId
            val words = texts[id].orEmpty()
            SimilarAyahMatch(
                surahNo = id / 1000,
                ayahNo = id % 1000,
                text = words.joinToString(" "),
                words = words,
                matchedWords = r.matchedWordsCount,
                coverage = r.coverage,
                score = r.score,
                matchWordRanges = r.matchWords.map { (from, to) -> from..to },
            )
        }.take(limit)
    }
    suspend fun mutashabihatPhrases(): List<MutashabihatPhrase> = similar.phrases()
    suspend fun mutashabihatOccurrences(phraseId: Int): List<MutashabihatOccurrence> =
        similar.occurrencesOf(phraseId)
    /**
     * Topic reads serve the `quran-core` pack when the host resolved one, and
     * fall back to the JSON corpus. The app host is JSON-less, so without this
     * seam every topic call threw and callers saw "no topics in this pack".
     */
    private suspend fun sqlTopics(): SqlTopicsSource? = packStore("quran-core")?.let(::SqlTopicsSource)

    suspend fun topics(type: String? = null): List<Topic> {
        val sql = sqlTopics()
        if (sql != null) {
            val rows = runCatching { sql.topics(type) }.getOrNull()
            if (rows != null) return rows
        }
        return topics.topics(type)
    }

    suspend fun topic(id: Int): Topic? {
        val sql = sqlTopics()
        if (sql != null) {
            val row = runCatching { sql.topic(id) }.getOrNull()
            if (row != null) return row
        }
        return topics.topic(id)
    }

    suspend fun topicBySlug(slug: String): Topic? {
        val sql = sqlTopics()
        if (sql != null) {
            val row = runCatching { sql.topicBySlug(slug) }.getOrNull()
            if (row != null) return row
        }
        return topics.topicBySlug(slug)
    }

    suspend fun topicsForAyah(ayahId: Int): List<Topic> {
        val sql = sqlTopics()
        if (sql != null) {
            val rows = runCatching { sql.topicsForAyah(ayahId) }.getOrNull()
            if (rows != null) return rows
        }
        return topics.topicsForAyah(ayahId)
    }

    suspend fun topicRelations(topicId: Int, type: String? = null): List<TopicRelation> {
        val sql = sqlTopics()
        if (sql != null) {
            val rows = runCatching { sql.relations(topicId, type) }.getOrNull()
            if (rows != null) return rows
        }
        return topics.relations(topicId, type)
    }

    // ── search ──────────────────────────────────────────────────────────────

    /**
     * Arabic full-text search (FTS5 over the normalized text export). The
     * index is built single-threaded on [sqlDispatcher] at first call — see
     * [com.khushu.data.repo.searchQuran]'s contract for [indexDb] persistence.
     */
    suspend fun search(query: String, limit: Int = 20, offset: Int = 0, indexDb: File? = null): List<com.khushu.data.model.QuranSearchHit> =
        searchQuran(query, limit, offset, indexDb)

    override fun close() {
        // NOTE: only reached via KhushuContent.close(), which the orchestrator
        // runs on [sqlDispatcher] — never race an in-flight statement (v1.6.0).
        searchIndex?.close()
        searchIndex = null
        scriptSource.clearCache()
        layout.clearCache()
        atlas.clearCache()
        wbw.clearCache()
        recitations.clearCache()
    }
}

/** Sunnah surface over local corpora (attached via [KhushuContent.attachSunnah]). */
class SunnahApi internal constructor(
    private val repo: LocalHadithRepository,
    private val search: HadithSearchRepository,
) {
    fun collections(lang: String = "en"): List<HadithCollection> =
        repo.installedCollections.mapNotNull { repo.collection(it, lang) }

    fun books(collectionId: String, lang: String = "en"): List<Book> = repo.books(collectionId, lang)
    fun chapters(bookId: String, lang: String = "en"): List<Chapter> = repo.chapters(bookId, lang)
    fun hadith(id: String, lang: String): Hadith? = repo.byId(id, lang)
    fun hadiths(ids: List<String>, lang: String): List<Hadith> = repo.byIds(ids, lang)
    fun hadithsForBook(bookId: String, lang: String, limit: Int = 50, offset: Int = 0): List<Hadith> =
        repo.forBook(bookId, lang, limit, offset)

    fun random(lang: String, gradeFilter: String? = null): Hadith? = repo.random(lang, gradeFilter)
    fun grades(hadithId: String, lang: String? = null): List<Grade> = repo.grades(hadithId, lang)
    fun narratorsOf(hadithId: String): List<Scholar> = repo.narratorsOf(hadithId)
    fun related(hadithId: String, lang: String): List<Pair<String, Hadith?>> = repo.related(hadithId, lang)

    fun buildSearchIndex(lang: String, force: Boolean = false): IndexBuildSummary =
        search.buildIndex(lang, force)

    fun search(query: String, lang: String, limit: Int = 20, offset: Int = 0): List<SearchResultRow> =
        search.search(query, lang, limit, offset)
}

/** Catalog surface: discovery manifests + download-state tracking. */
class CatalogApi internal constructor(fetcher: ContentFetcher) {

    private val source = CatalogSource(fetcher)
    private val tracker = SyncTracker()

    suspend fun translations(): List<CatalogEntry> = source.translations()
    suspend fun tafsirs(): List<TafsirEntry> = source.tafsirs()
    suspend fun wbw(v2: Boolean = false): List<WbwPackEntry> = source.wbw(v2)

    /** Font packs (quran_icons, sunnah text fonts) — fetch files by [FontFileEntry.path]. */
    suspend fun fonts(): List<FontPackEntry> = source.fonts()

    /** Project web links (privacy policy, help, donation) from `inventory/other/urls.json`. */
    suspend fun webLinks(): Map<String, String> = source.webLinks()

    fun pendingUpdates(entries: List<CatalogEntry>): List<DownloadState> = tracker.pendingUpdates(entries)
    fun markDownloaded(packId: String, version: Long) = tracker.markDownloaded(packId, version)
}

/**
 * Dua & dhikr surface: the lifewithallah corpus (491 duas across 30
 * subcategories, 186 reading articles, 99 Names of Allah in 11 languages).
 * Structured fields are typed; article bodies are RAW HTML passthrough —
 * hosts render them with their own markup stack (chapter-info/tafsir
 * contract). Local recitation audio mirrors ship as
 * `assets/dua_dhikr/dua_{id}.opus`.
 */
class DuaApi internal constructor(
    fetcher: ContentFetcher,
    resolver: SqlStoreResolver? = null,
    /**
     * False when the host retired the JSON transport (v1.7.6) and passed the
     * fail-fast stand-in fetcher. With no pack installed there is then NO
     * source for this domain at all, and every read must degrade to "empty"
     * instead of throwing: a missing content pack is a normal first-launch
     * state, not a programming error, and it must not take down a caller that
     * only wanted prayer times.
     */
    private val jsonAvailable: Boolean = true,
) {

    /** Host resolver for the `content` pack; null → legacy JSON path. */
    private val resolver = resolver
    private val json = DuaSource(fetcher)
    private val asma = AsmaSource(fetcher)

    /** The SQL source for a request, when the host resolves a `content` store; per-call so a
     *  pack installed/deleted later flips this domain without a restart. Returns null → JSON. */
    private suspend fun sql(): SqlDuaSource? =
        resolver?.resolve("content")?.let { SqlDuaSource(it, AssetResolver()) }

    // ── duas & dhikr ──────────────────────────────────────────────────────

    /** All 491 duas (arabic + translation + transliteration + virtue + audio). */
    suspend fun duas(): List<Dua> = sql()?.duas() ?: if (jsonAvailable) json.duas() else emptyList()

    /** One dua by id (1..491). */
    suspend fun dua(id: Int): Dua? = sql()?.dua(id) ?: if (jsonAvailable) json.dua(id) else null

    /** The 30 subcategory groups (12 main-adhkar + 18 other-adhkar). */
    suspend fun categories(): List<DuaCategory> =
        sql()?.categories() ?: if (jsonAvailable) json.categories() else emptyList()

    /** Canonical 30 collections plus curated MPREA collections (`Al-Ma'thurat`, `Essential Adhkar`, `Hisn al-Muslim`). */
    suspend fun allCategories(): List<DuaCategory> =
        sql()?.allCategories() ?: categories()

    /** Category-to-Read-domain taxonomy mappings from the content pack (empty on pre-taxonomy packs). */
    suspend fun categoryDomains(): List<CategoryDomainMapping> =
        sql()?.categoryDomains() ?: emptyList()

    /** Tag-ranked reading entities matching a domain hint (`quran` / `sunnah` / `dua`). */
    suspend fun relatedByDomain(domain: String, limit: Int = 24): List<TaggedReadingItem> =
        sql()?.relatedByDomain(domain, limit) ?: emptyList()

    /** Unified FTS5 search over articles, science pages, curated verse sets, and adhkar collections. */
    suspend fun searchReadings(
        query: String,
        domainFilter: String? = null,
        limit: Int = 40,
    ): List<ReadingSearchHit> = sql()?.searchReadings(query, domainFilter, limit) ?: emptyList()

    /** Duas of one subcategory slug (e.g. `morning-evening`). */
    suspend fun bySubcategory(subcategory: String): List<Dua> =
        sql()?.bySubcategory(subcategory) ?: if (jsonAvailable) json.bySubcategory(subcategory) else emptyList()

    /**
     * Full-text search across every dua, best match first. The pack's FTS index
     * answers it; the JSON path (no pack installed) falls back to a scan, which
     * is what that path can honestly do.
     */
    suspend fun search(query: String, limit: Int = 40): List<Dua> =
        sql()?.search(query, limit) ?: run {
            val needle = query.trim()
            if (needle.isEmpty() || !jsonAvailable) {
                emptyList()
            } else {
                json.duas().filter { dua ->
                    listOf(dua.title, dua.arabic, dua.translation, dua.transliteration, dua.virtue, dua.explanation, dua.reference.orEmpty())
                        .any { it.contains(needle, ignoreCase = true) }
                }.take(limit)
            }
        }

    /**
     * Time-adaptive dua/adhkar sections — the "evening now, so give me evening
     * adhkar (+N action buttons)" surface. Deterministic: same [AdaptiveContext]
     * → same sections. Window math + slot table live in
     * [com.khushu.data.adaptive.SlotWindows]; rotation: strict time-slot matches
     * first (priority order), then ANYTIME backfill rotated by [AdaptiveContext.variant].
     *
     * Anchors are host-supplied (engine-derived, see khushu-orchestrator.dua.anchors);
     * null anchors → only ANYTIME sections (graceful no-location mode).
     */
    suspend fun adaptive(ctx: AdaptiveContext): List<AdaptiveDuaSection> =
        adaptiveImpl(ctx) { slug -> duas().filter { it.subcategory == slug } }

    /**
     * Batch-evaluator overload: callers holding a pre-indexed corpus
     * (slug → duas, e.g. orchestrator DayModel builds evaluating many probe
     * points) skip the per-call filter entirely.
     */
    suspend fun adaptive(
        ctx: AdaptiveContext,
        contentIndex: Map<String, List<Dua>>,
    ): List<AdaptiveDuaSection> =
        adaptiveImpl(ctx) { contentIndex[it].orEmpty() }

    private suspend fun adaptiveImpl(
        ctx: AdaptiveContext,
        forSlug: suspend (String) -> List<Dua>,
    ): List<AdaptiveDuaSection> {
        val active = SlotWindows.evaluate(ctx, forSlug)
        val sections = mutableListOf<AdaptiveDuaSection>()

        // Strict time-slot matches first, priority order.
        val used = mutableListOf<DuaTimeSlot>()
        for (eval in active) {
            if (sections.size >= ctx.maxSections) break
            if (eval.slot in used) continue
            used += eval.slot
            sections += AdaptiveDuaSection(
                slot = eval.slot,
                subcategory = eval.slot.subcategory,
                title = subcategoryTitle(eval.slot.subcategory),
                count = eval.duas.size,
                window = eval.window,
            )
        }

        // ANYTIME backfill, deterministic rotation by variant.
        if (sections.size < ctx.maxSections) {
            val usedSlugs = used.map { it.subcategory }
            val pool = ANYTIME_BACKFILL.filter { it !in usedSlugs }
            if (pool.isNotEmpty()) {
                val offset = ((ctx.variant % pool.size) + pool.size) % pool.size
                for (i in 0 until minOf(ctx.maxSections - sections.size, pool.size)) {
                    val slug = pool[(offset + i) % pool.size]
                    sections += AdaptiveDuaSection(
                        slot = DuaTimeSlot.ANYTIME,
                        subcategory = slug,
                        title = subcategoryTitle(slug),
                        count = forSlug(slug).size,
                        window = null,
                    )
                }
            }
        }
        return sections
    }

    /** ANYTIME backfill rotation pool — timeless subcategories (counts verified against corpus). */
    private val ANYTIME_BACKFILL = listOf(
        "istighfar", "salawat", "praises-of-allah", "quranic-duas", "sunnah-duas",
    )

    private fun subcategoryTitle(slug: String): String = when (slug) {
        "after-salah" -> "After Salah"
        "waking-up" -> "Waking Up"
        "before-sleep" -> "Before Sleep"
        "tahajjud" -> "Tahajjud & Night"
        "morning" -> "Morning Adhkar"
        "evening" -> "Evening Adhkar"
        "istighfar" -> "Istighfar"
        "salawat" -> "Salawat"
        "praises-of-allah" -> "Praises of Allah"
        "quranic-duas" -> "Quranic Duas"
        "sunnah-duas" -> "Sunnah Duas"
        else -> slug.split('-').joinToString(" ") { w -> w.replaceFirstChar { it.uppercase() } }
    }

    // ── reading articles (raw HTML passthrough) ───────────────────────────

    /** Article index from the content pack; JSON is only the no-pack fallback. */
    suspend fun articleCategories(): List<DuaArticleCategory> =
        sql()?.articleCategories() ?: if (jsonAvailable) json.articleCategories() else emptyList()

    /** Flat article list across all categories. */
    suspend fun articles(): List<DuaArticleInfo> =
        sql()?.articles() ?: if (jsonAvailable) json.articles() else emptyList()

    /** One article by its [DuaArticleInfo.filePath] — RAW HTML content. */
    suspend fun article(filePath: String): DuaArticle? =
        sql()?.article(filePath) ?: if (jsonAvailable) json.article(filePath) else null

    // ── asma ul husna ─────────────────────────────────────────────────────

    /** The 11 available language codes for the 99 Names packs. */
    val asmaLanguages: List<String> = asma.languages

    /** One 99-Names language pack, or null when only the pack transport exists. */
    suspend fun asmaPack(lang: String): AsmaPack? =
        if (jsonAvailable) asma.pack(lang) else null

    /** One Name by number (1..99) in a language, or null when only the pack transport exists. */
    suspend fun asmaName(lang: String, number: Int): AsmaName? =
        if (jsonAvailable) asma.name(lang, number) else null

    // ── local audio mirrors (byte-identical donor Opus; Media3 on Android 12+) ──

    /** Repo-relative mirror path (`assets/dua_dhikr/dua_{id}.opus`) or null. */
    suspend fun localAudioPath(id: Int): String? = json.localAudioPath(id)

    /** Opus bytes of the local mirror, or null for the 3 mirrorless entries. */
    suspend fun audio(id: Int): ByteArray? = json.audio(id)
}

/**
 * Adhan audio surface: 178 donor-collected recordings catalogued in
 * `assets/adhan/adhan_index.json` (reciter/region/style parsed from
 * filenames; sha256 per file). Per-reciter permissions per LICENSE-CONTENT.
 * Playback is host-side (Media3/ExoPlayer decodes Opus on Android 12+).
 */
class AdhanApi internal constructor(fetcher: ContentFetcher) {
    private val source = com.khushu.data.adhan.AdhanSource(fetcher)

    /** Full catalog (178 entries). */
    suspend fun entries(): List<AdhanEntry> = source.entries()

    /** Grouped by reciter (137 groups) with per-group byte sizing. */
    suspend fun reciters(): List<AdhanReciter> = source.reciters()

    /** One reciter's recordings. */
    suspend fun byReciter(name: String): List<AdhanEntry> = source.byReciter(name)

    /** One catalog entry by id. */
    suspend fun entry(id: String): AdhanEntry? = source.entry(id)

    /** Opus bytes for one entry (fetches the full file — typically 0.3–1.3 MB). */
    suspend fun audio(id: String): ByteArray? = source.audio(id)

    /** Standard-style entries only (excludes Fajr-only / Eid-Takbir variants). */
    suspend fun standard(): List<AdhanEntry> = source.standard()
}

/**
 * Download/space management over the injected fetcher. Tracking requires
 * `KhushuContent(CachingFetcher(dir, fetcher))`; with a bare fetcher the
 * surface reports empty and deletes nothing (no silent surprises).
 *
 * The host picks `dir` — on Android, `context.cacheDir` (auto-managed by OS)
 * or `getExternalFilesDir` (user-visible); desktop default suggestion:
 * `~/.khushu/content-cache`. The API records/deletes/verifies; it never
 * owns storage policy.
 */
class DownloadsApi internal constructor(private val fetcher: ContentFetcher) {

    private val caching: com.khushu.data.transport.CachingFetcher?
        get() = fetcher as? com.khushu.data.transport.CachingFetcher

    /** Everything persisted, with per-category byte totals. */
    fun summary(): DownloadsSnapshot =
        caching?.downloads() ?: DownloadsSnapshot(emptyList(), 0, emptyMap())

    /** Total bytes occupied. */
    fun totalBytes(): Long = summary().totalBytes

    /** Delete by category (e.g. "inventory/tafsirs") or any predicate. */
    fun deleteWhere(predicate: (DownloadedItemView) -> Boolean): Int =
        caching?.deleteWhere(predicate) ?: 0

    /** Delete every persisted download. Returns items removed. */
    fun clearAll(): Int = caching?.clearAll() ?: 0

    /** Drop manifest rows whose files vanished (manual user clears). */
    fun reconcile(): Int = caching?.reconcile() ?: 0

    /** True when the injected fetcher supports tracking. */
    val isTracking: Boolean get() = caching != null

    // ── batch collection downloads ─────────────────────────────────────────

    /**
     * Download every file of [plan] through the caching fetcher (fetch-through-
     * cache: resume = manifest hits skipped automatically). Progress callback
     * fires per completed file (done, total). [shaVerify] additionally checks
     * each fetched payload against the pipeline ledger's sha256 — a mismatch
     * throws (corrupt transport, never silently accepted).
     *
     * Returns [CollectionResult] with per-path outcomes; failed paths are
     * collected (and safe to retry — the same plan re-run skips successes).
     */
    suspend fun download(
        plan: CollectionPlan,
        shaVerify: Boolean = true,
        onProgress: (done: Int, total: Int) -> Unit = { _, _ -> },
    ): CollectionResult {
        val caching = caching
            ?: error("DownloadsApi.download requires a CachingFetcher (host injected a non-tracking transport)")
        val ledger = ledgerOrNull()
        check(plan.paths.isNotEmpty()) { "download: plan ${plan.id} has no paths (empty ledger?)" }
        var done = 0
        val doneLock = kotlinx.coroutines.sync.Mutex()
        val failures = mutableListOf<Pair<String, String>>()
        val fetchedBytes = AtomicLong()
        val sem = Semaphore(4)
        // v1.4.2: hoisted — the old per-path cachingPathSet rebuilt + re-sorted
        // the ENTIRE manifest for every file (O(N²) over the plan).
        val presentBefore = cachingPathSet(caching)
        kotlinx.coroutines.coroutineScope {
            plan.paths.map { path ->
                async {
                    sem.withPermit {
                        try {
                            val before = path in presentBefore
                            val bytes = caching.fetch(path)
                            if (!before) fetchedBytes.addAndGet(bytes.size.toLong())
                            if (shaVerify) {
                                val expected = ledger?.row(path)?.sha256
                                if (expected != null) {
                                    val actual = java.security.MessageDigest.getInstance("SHA-256")
                                        .digest(bytes).joinToString("") { "%02x".format(it) }
                                    check(actual == expected) {
                                        "sha256 mismatch for $path (expected $expected, got $actual)"
                                    }
                                }
                            }
                        } catch (e: Exception) {
                            // v1.4.2: failures mutated from 4 concurrent workers —
                            // serialized under the same lock as the done counter.
                            doneLock.withLock {
                                failures += path to (e.message ?: e::class.simpleName ?: "error")
                            }
                        }
                        val d = doneLock.withLock { ++done }
                        onProgress(d, plan.paths.size)
                    }
                }
            }.joinAll()
        }
        return CollectionResult(
            planId = plan.id,
            succeeded = plan.paths.size - failures.size,
            failedPaths = failures,
            bytesFetched = fetchedBytes.get(),
        )
    }

    /** Completion state of [plan] against the current manifest (no network). */
    fun progress(plan: CollectionPlan): CollectionProgress {
        val caching = caching ?: return CollectionProgress(plan.id, 0, plan.paths.size, 0L)
        val present = caching.downloads().items.associateBy { it.path }
        val done = plan.paths.count { it in present }
        val bytes = plan.paths.sumOf { present[it]?.bytes ?: 0L }
        return CollectionProgress(plan.id, done, plan.paths.size, bytes)
    }

    /** Delete every persisted file of [plan]; returns items removed. */
    fun delete(plan: CollectionPlan): Int {
        val paths = plan.paths.toSet()
        return deleteWhere { it.path in paths }
    }

    /** Plan factories over the ledger (null when fetcher doesn't serve it). */
    suspend fun plans(): PlanFactory? {
        val l = ledgerOrNull()
        return if (l != null) PlanFactory(fetcher, l) else null
    }

    private suspend fun ledgerOrNull(): com.khushu.data.plans.DownloadsLedger? {
        if (ledgerServed === UNSET) {
            ledgerServed = try {
                DownloadsLedger.load(fetcher)
            } catch (e: Exception) {
                null
            }
        }
        return ledgerServed as? com.khushu.data.plans.DownloadsLedger?
    }
    private var ledgerServed: Any? = UNSET
    private object UNSET

    private fun cachingPathSet(c: com.khushu.data.transport.CachingFetcher): Set<String> =
        c.downloads().items.map { it.path }.toSet()
}

/** Outcome of a batch [DownloadsApi.download]. */
data class CollectionResult(
    val planId: String,
    val succeeded: Int,
    /** path → error message; empty on full success. Retry-safe: re-run the plan. */
    val failedPaths: List<Pair<String, String>>,
    /** Bytes actually pulled from the network (cached hits excluded). */
    val bytesFetched: Long,
)

/** Snapshot of [DownloadsApi.progress] for a plan. */
data class CollectionProgress(
    val planId: String,
    val done: Int,
    val total: Int,
    val bytesPresent: Long,
)

/**
 * Islamic events DISPLAY data (`assets/islamic_calendar/islamic_events.json`
 * — exported from khushu-engine core with confidence tags). COMPUTATION stays
 * canonical in the engine (`calendar.events`); this is the localization/
 * provenance companion the engine's computed events don't carry.
 */
class IslamicEventsApi internal constructor(
    fetcher: ContentFetcher?,
    /** Resolver for the `content` pack; when it yields a store, events serve SQL. */
    private val resolver: SqlStoreResolver? = null,
) {
    private val json = kotlinx.serialization.json.Json { ignoreUnknownKeys = true }
    private val stateMutex = Mutex()
    private val jsonFetcher: ContentFetcher? = fetcher

    @Volatile private var sqlSource: SqlEventsSource? = null
    @Volatile private var sqlEventsCache: List<IslamicEventEntry>? = null
    @Volatile private var sqlByMonthCache: Map<Int, List<IslamicEventEntry>>? = null
    @Volatile private var sqlPacksCache: List<IslamicEventPack>? = null
    @Volatile private var sqlLocalizationsCache: List<CalendarEventLocalization>? = null
    @Volatile private var sqlMonthNamesCache: Map<String, List<String>>? = null
    @Volatile private var sqlWeekdayNamesCache: Map<String, List<String>>? = null
    @Volatile private var sqlCountryDatasetCache: com.khushu.engine.calendar.CountryHijriDataset? = null
    @Volatile private var jsonFallbackCache: List<IslamicEventEntry>? = null

    /**
     * SQL-backed source resolved lazily inside [stateMutex]. Never latches a
     * `null` result permanently: if the `content` pack initializes later on, the
     * very next call resolves SQLite and clears any transient JSON fallback cache.
     */
    private suspend fun resolvedSqlSource(): SqlEventsSource? {
        sqlSource?.let { return it }
        return stateMutex.withLock {
            sqlSource?.let { return@withLock it }
            resolver?.resolve("content")?.let { SqlEventsSource(it) }?.also {
                sqlSource = it
                jsonFallbackCache = null
            }
        }
    }

    /** Drop in-memory SQL/JSON caches (e.g., when packs reload). */
    suspend fun invalidateCache() = stateMutex.withLock {
        sqlSource = null
        sqlEventsCache = null
        sqlByMonthCache = null
        sqlPacksCache = null
        sqlLocalizationsCache = null
        sqlMonthNamesCache = null
        sqlWeekdayNamesCache = null
        sqlCountryDatasetCache = null
        jsonFallbackCache = null
    }

    /** All event entries (title/category/hijri anchors/source/confidence/descriptions). */
    suspend fun all(): List<IslamicEventEntry> {
        val sql = resolvedSqlSource()
        if (sql != null) {
            sqlEventsCache?.let { return it }
            return stateMutex.withLock {
                sqlEventsCache?.let { return@withLock it }
                val loaded = sql.all()
                sqlEventsCache = loaded
                sqlByMonthCache = loaded.groupBy { it.hijriMonth }
                loaded
            }
        }
        return jsonAll()
    }

    private suspend fun jsonAll(): List<IslamicEventEntry> {
        jsonFallbackCache?.let { return it }
        return stateMutex.withLock {
            jsonFallbackCache?.let { return@withLock it }
            val root = json.parseToJsonElement(
                (jsonFetcher ?: error("IslamicEvents: no SQL store resolved and no ContentFetcher configured"))
                    .fetch("assets/islamic_calendar/islamic_events.json").decodeToString(),
            ).jsonObject
            val out = root["events"]!!.jsonArray.map { el ->
                val o = el.jsonObject
                IslamicEventEntry(
                    id = o["id"]!!.jsonPrimitive.content,
                    title = o["title"]!!.jsonPrimitive.content,
                    hijriMonth = o["hijriMonth"]!!.jsonPrimitive.int,
                    hijriDay = o["hijriDay"]!!.jsonPrimitive.int,
                    category = o["category"]?.jsonPrimitive?.content ?: "OTHER",
                    recurrence = o["recurrence"]?.jsonPrimitive?.content ?: "ANNUAL",
                    source = o["source"]?.jsonPrimitive?.content ?: "",
                    confidence = o["confidence"]?.jsonPrimitive?.content ?: "",
                    description = o["description"]?.jsonPrimitive?.content ?: "",
                    significance = o["significance"]?.jsonPrimitive?.content ?: "",
                    citation = o["citation"]?.jsonPrimitive?.content ?: "",
                    wikiKey = o["wikiKey"]?.jsonPrimitive?.content,
                )
            }
            jsonFallbackCache = out
            out
        }
    }

    /** Entries for one hijri month (in-memory O(1) lookup after initial load). */
    suspend fun forHijriMonth(month: Int): List<IslamicEventEntry> {
        all()
        return sqlByMonthCache?.get(month) ?: jsonFallbackCache?.filter { it.hijriMonth == month }.orEmpty()
    }

    suspend fun packs(): List<IslamicEventPack> {
        val sql = resolvedSqlSource() ?: return emptyList()
        sqlPacksCache?.let { return it }
        return stateMutex.withLock {
            sqlPacksCache ?: sql.packs().also { sqlPacksCache = it }
        }
    }

    suspend fun localizations(): List<CalendarEventLocalization> {
        val sql = resolvedSqlSource() ?: return emptyList()
        sqlLocalizationsCache?.let { return it }
        return stateMutex.withLock {
            sqlLocalizationsCache ?: sql.localizations().also { sqlLocalizationsCache = it }
        }
    }

    suspend fun monthNamesByLocale(): Map<String, List<String>> {
        val sql = resolvedSqlSource() ?: return emptyMap()
        sqlMonthNamesCache?.let { return it }
        return stateMutex.withLock {
            sqlMonthNamesCache ?: sql.monthNames().also { sqlMonthNamesCache = it }
        }
    }

    suspend fun weekdayNamesByLocale(): Map<String, List<String>> {
        val sql = resolvedSqlSource() ?: return emptyMap()
        sqlWeekdayNamesCache?.let { return it }
        return stateMutex.withLock {
            sqlWeekdayNamesCache ?: sql.weekdayNames().also { sqlWeekdayNamesCache = it }
        }
    }

    suspend fun countryDataset(): com.khushu.engine.calendar.CountryHijriDataset {
        val sql = resolvedSqlSource() ?: return com.khushu.engine.calendar.CountryHijriDataset.EMPTY
        sqlCountryDatasetCache?.let { return it }
        return stateMutex.withLock {
            sqlCountryDatasetCache ?: sql.countryHijriDataset().also { sqlCountryDatasetCache = it }
        }
    }
}

data class IslamicEventPack(
    val id: String,
    val title: String,
    val source: String,
    val defaultEnabled: Boolean = true,
)

data class CalendarEventLocalization(
    val eventId: String,
    val mpKey: String?,
    val locale: String,
    val titleConfirmed: String,
    val titleTentative: String,
    val wikiUrl: String?,
)

/** One display entry from the islamic_events / calendar_events corpus. */
data class IslamicEventEntry(
    val id: String,
    val title: String,
    val hijriMonth: Int,
    val hijriDay: Int,
    val category: String,
    val recurrence: String,
    val source: String,
    val confidence: String,
    val packId: String = "khushu-core-islamic-events",
    val description: String = "",
    val significance: String = "",
    val citation: String = "",
    val wikiKey: String? = null,
    val defaultEnabled: Boolean = true,
    val wikiUrl: String? = null,
    val confirmed: Boolean = true,
)

/** Curated-content surface: exclusive verse sets, recommended recitations, science topics. */
class CuratedApi internal constructor(
    fetcher: ContentFetcher,
    /** Pack resolver: verse sets, recitation rules and science topics serve SQL when a content pack exists. */
    private val packStore: suspend (String) -> SqlStore? = { null },
) {

    private val verses = CuratedContentSource(fetcher)
    private val recommended = RecommendedSource(fetcher)
    private val science = ScienceTopicsSource(fetcher)

    suspend fun exclusiveVerses(set: VerseSet, lang: String = "en") = verses.entries(set, lang)
    suspend fun exclusiveVerse(set: VerseSet, id: String, lang: String = "en") = verses.entry(set, id, lang)
    suspend fun exclusiveVerseLanguages(set: VerseSet) = verses.availableLanguages(set)
    suspend fun recommendedRules() = recommended.rules()
    suspend fun recommendedTexts(lang: String = "en") = recommended.texts(lang)
    suspend fun scienceTopics(): List<ScienceTopic> {
        val store = packStore("content")
        if (store != null) {
            val rows = runCatching { SqlScienceSource(store).topics() }.getOrNull()
            if (rows != null) return rows
        }
        return science.topics()
    }
}

/**
 * Mushaf glyph-atlas surface: the rendering-data half of pixel-perfect
 * mushaf pages. Bundles ship in `inventory/atlas/{script}/{size}.zip`
 * (meta.json + layout documents + atlas.json + glyph textures). Pair with
 * khushu-engine `engine-mushaf` ([QuranAtlasApi.meta]/[layer]/[layout] map
 * 1:1 onto engine `AtlasSpec`/`GlyphPlacement`) for placement computation.
 */
class QuranAtlasApi internal constructor(fetcher: ContentFetcher) {

    private val catalogSource = AtlasCatalogSource(fetcher)
    private val bundles = AtlasBundleSource(fetcher, catalogSource)

    suspend fun bundles(): List<AtlasBundleInfo> = catalogSource.bundles()
    suspend fun bundle(id: String): AtlasBundleInfo? = catalogSource.bundle(id)

    /** Bundle typography + size manifest. */
    suspend fun meta(bundleId: String, sizeLabel: String = "6x"): AtlasMetaRoot =
        bundles.meta(bundleId, sizeLabel)

    /** Glyph texture table (rects + bearings at bundle ppem). */
    suspend fun glyphTable(bundleId: String, sizeLabel: String = "6x"): AtlasLayerRoot =
        bundles.layer(bundleId, sizeLabel)

    /** All word layout documents (document id → text + glyph placements). */
    suspend fun layoutDocuments(bundleId: String, sizeLabel: String = "6x"): AtlasLayoutRoot =
        bundles.layout(bundleId, sizeLabel)

    /** Word text → glyph placements (lookup key used by the reader pipeline). */
    suspend fun placementsByWord(bundleId: String, sizeLabel: String = "6x"): Map<String, List<AtlasGlyphPlacement>> =
        bundles.placementsByWord(bundleId, sizeLabel)

    suspend fun placementForWord(bundleId: String, wordText: String, sizeLabel: String = "6x") =
        bundles.placementForWord(bundleId, wordText, sizeLabel)

    /** One glyph texture page (PNG bytes). */
    suspend fun textureBytes(bundleId: String, textureIndex: Int, sizeLabel: String = "6x"): ByteArray =
        bundles.textureBytes(bundleId, textureIndex, sizeLabel)

    fun clearCache() = bundles.clearCache()
}
