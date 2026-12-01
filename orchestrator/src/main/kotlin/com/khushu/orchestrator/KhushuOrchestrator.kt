package com.khushu.orchestrator

import com.khushu.data.adaptive.AdaptiveContext
import com.khushu.data.adaptive.AdaptiveDuaSection
import com.khushu.data.repo.KhushuContent
import com.khushu.data.store.SqlStoreResolver
import com.khushu.data.transport.ContentFetcher
import com.khushu.engine.core.geo.Location
import com.khushu.engine.KhushuEngine
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Host-side per-day settings the orchestrator threads into engine + data-api
 * calls. Everything that can change ANY composed output is part of the
 * DayModel key — see [DayKey].
 */
data class DaySettings(
    val prayerConfig: com.khushu.engine.prayer.PrayerConfiguration =
        com.khushu.engine.prayer.PrayerConfiguration(),
    /** Local bedtime; null → BEFORE_SLEEP slot inactive. */
    val bedtime: LocalTime? = null,
    /** Local wake time; null → WAKING_UP slot inactive. */
    val wakeTime: LocalTime? = null,
    /** Global AFTER_SALAH window length (host setting, default 20 min). */
    val postPrayerDuration: Duration = Duration.ofMinutes(20),
    /** Which instant opens the EVENING adhkar window. */
    val eveningStart: com.khushu.data.adaptive.EveningStart =
        com.khushu.data.adaptive.EveningStart.MAGHRIB,
    /** Max adaptive action buttons/sections. */
    val maxSections: Int = 2,
    /** Tabular Hijri day offset (determines Ramadan context for interval delays). */
    val hijriOffsetDays: Int = 0,
    val calendarSystem: com.khushu.engine.calendar.CalendarSystem =
        com.khushu.engine.calendar.CalendarSystem.UMM_AL_QURA,
    val calendarCountryCode: String? = null,
) {
    init {
        require(maxSections in 1..6) { "maxSections must be 1..6" }
    }
}

/**
 * Everything that can change any composed output for a day. Identity is
 * semantic: two identical keys share one DayModel build (one prayer-time
 * computation, one slot-window set — zero recompute).
 */
data class DayKey(
    val location: Location,
    val date: LocalDate,
    val zoneId: ZoneId,
    val settings: DaySettings,
)

/**
 * The per-day plan — built ONCE per [DayKey], served by lookup for the rest of
 * the day. This is the orchestrator's recomputation killer: prayer times,
 * anchors, the full adaptive slot set, and every trigger boundary are
 * computed a single time; [sections] and [nextBoundary] are O(log n)/O(n-tiny)
 * reads afterwards.
 *
 * Deterministic: same inputs → same plan (no Clock anywhere).
 */
class DayModel internal constructor(
    val key: DayKey,
    /** Today's prayer computation (raw + adjusted). */
    val prayerTimes: com.khushu.engine.prayer.PrayerTimesResult,
    /** Tomorrow's fajr (night windows crossing midnight; null polar). */
    val nextFajr: Instant?,
    /** Adaptive sections valid across the whole day (union of slot matches). */
    val allSections: List<AdaptiveDuaSection>,
    /**
     * Ordered, category-labeled occasions served from the SAME [prayerTimes]
     * (5 fard + sunrise + voluntary Duha/Tahajjud). Hosts render a prayer-row
     * list from this — no second times() computation.
     */
    val occasions: List<com.khushu.engine.prayer.Prayer.Occurrence> =
        com.khushu.engine.prayer.Prayer.occasionsFrom(prayerTimes),
    /** Computed Hijri date for this civil day (reused by Calendar / NotificationPlanner). */
    val hijri: com.khushu.engine.calendar.HijriDate? = null,
) {
    /**
     * Trigger boundaries, sorted ascending: every instant where the correct
     * adaptive section set CHANGES (prayer entries opening AFTER_SALAH, slot
     * window ends, day rollover). The host (or adaptiveFlow) wakes at exactly
     * these — never polls, never recomputes.
     */
    val boundaries: List<Instant>

    init {
        val b = sortedSetOf<Instant>()
        for (s in allSections) {
            val w = s.window
            if (w != null) { b.add(w.first); b.add(w.second) }
        }
        // EVERY prayer entry is a boundary — statusFlow sleeps until the next
        // one, so omitting any entry makes the countdown go stale for up to
        // maxWait (v1.4.2 fix: only maghrib/isha were listed).
        for (t in listOf(
            prayerTimes.fajr, prayerTimes.sunrise, prayerTimes.dhuhr,
            prayerTimes.asr, prayerTimes.maghrib, prayerTimes.isha,
        )) {
            t.raw?.let { b.add(it) }
        }
        nextFajr?.let { b.add(it) }
        b.add(key.date.plusDays(1).atStartOfDay(key.zoneId).toInstant())
        boundaries = b.toList()
    }

    /** Next trigger boundary strictly after [now] (null only past day end). */
    fun nextBoundary(now: Instant): Instant? = boundaries.firstOrNull { it > now }

    /**
     * Sections active at [now]: slot matches (priority order) + ANYTIME
     * backfill to maxSections. Served from the precomputed [allSections] —
     * NO re-evaluation of window tables, NO engine recompute, NO refetch.
     */
    fun sections(now: Instant): List<AdaptiveDuaSection> {
        val active = allSections.filter { s ->
            val w = s.window
            w == null || (now >= w.first && now < w.second)
        }
        // Re-apply the data-api contract: strict time-slot matches first
        // (priority order), then ANYTIME backfill. The union across probe
        // points loses this ordering — restore it here.
        val strict = active.filter { it.window != null }
            .sortedBy { it.slot.priority }
        val backfill = active.filter { it.window == null }
        return (strict + backfill).take(key.settings.maxSections)
    }
}

/**
 * LRU over day plans. Capacity 4: yesterday (midnight-window tail), today,
 * tomorrow (warmup), one spare.
 *
 * Fully mutex-guarded — peek, get and clear serialize on [mutex]; there is NO
 * lock-free path (an access-order LinkedHashMap mutates on every read, so an
 * unsynchronized peek raced with a mid-build get — v1.4.2 fix).
 */
internal class DayModelCache(private val capacity: Int = 16) {
    private val mutex = Mutex()
    private val map = LinkedHashMap<DayKey, DayModel>(capacity, 0.75f, true)
    private var globalGeneration: Long = 0L
    private val keyGenerations = HashMap<DayKey, Long>()
    /**
     * One in-flight build per KEY. Different days build concurrently while
     * same-key callers share one build; generation checks guard against stale
     * builds committing after [invalidate] or [clear].
     */
    private val inFlight = HashMap<DayKey, Pair<Pair<Long, Long>, CompletableDeferred<DayModel>>>()

    /** Non-building lookup — null when absent. */
    suspend fun peek(key: DayKey): DayModel? = mutex.withLock { map[key] }

    suspend fun get(key: DayKey, build: suspend (DayKey) -> DayModel): DayModel {
        while (true) {
            val (deferred, owner, gens) = mutex.withLock {
                map[key]?.let { return it }
                val existing = inFlight[key]
                if (existing != null) {
                    Triple(existing.second, false, existing.first)
                } else {
                    val created = CompletableDeferred<DayModel>()
                    val g = globalGeneration to (keyGenerations[key] ?: 0L)
                    inFlight[key] = g to created
                    Triple(created, true, g)
                }
            }
            if (!owner) return deferred.await()
            return try {
                val model = build(key)
                mutex.withLock {
                    val currentKeyGen = keyGenerations[key] ?: 0L
                    if (globalGeneration == gens.first && currentKeyGen == gens.second) {
                        map[key] = model
                        while (map.size > capacity) map.remove(map.keys.first())
                    }
                }
                deferred.complete(model)
                model
            } catch (t: Throwable) {
                deferred.completeExceptionally(t)
                throw t
            } finally {
                mutex.withLock {
                    if (inFlight[key]?.second === deferred) inFlight.remove(key)
                }
            }
        }
    }

    suspend fun clear() = mutex.withLock {
        globalGeneration++
        keyGenerations.clear()
        map.clear()
        inFlight.clear()
    }

    /** Drop one day's plan only — forceRecompute no longer nukes the whole LRU. */
    suspend fun invalidate(key: DayKey) = mutex.withLock {
        keyGenerations[key] = (keyGenerations[key] ?: 0L) + 1L
        map.remove(key)
    }
}

/**
 * The orchestrator facade — host adds ONE dependency and receives engine +
 * data-api transitively. Namespaces hold named composites only (doctrine:
 * compose fetch+math, never own domain logic).
 *
 * SINGLETON CONTRACT: create ONE instance per process (app-scoped) and share
 * it everywhere — the [DayModelCache] and mushaf bundle memo are
 * instance-scoped and Mutex-guarded (safe for concurrent suspend callers);
 * a second instance would duplicate per-day computations. Construction
 * requires the host's transport decision (cache dir + fetcher), so the
 * singleton lives in the host's DI/AppContainer, not here. [warmup] is the
 * app-start hook: prebuild the day plan before first frame.
 */
class KhushuOrchestrator(
    // `internal`: the wall. Hosts compose through the namespaces + [content]/
    // [downloads] delegation surfaces — direct engine/data calls (and their
    // recomputation costs) are uncompilable + wrong-by-construction from host code.
    internal val engine: KhushuEngine = KhushuEngine(),
    /** Host transport decision (cache dir + fetcher) — null since v1.7.6 for
     *  fully pack/Turso-backed hosts; JSON-only domains then fail fast on use. */
    fetcher: ContentFetcher?,
    /**
     * Host-provided SQL resolver (local pack / Turso). Domains covered by a
     * resolved store serve SQL-backed reads (dua corpus, islamic events);
     * null → the legacy JSON path. See [com.khushu.data.store.SqlStoreResolver].
     */
    resolver: SqlStoreResolver? = null,
    /**
     * Scoped transport for the glyph-atlas bundle zips (v1.7.7). Binary zips
     * aren't SQL — hosts download the bundle (GH release asset) and inject a
     * file-backed fetcher here, leaving every JSON domain's fail-fast contract
     * intact. Null falls back to [fetcher] (legacy hosts unchanged).
     */
    atlasFetcher: ContentFetcher? = null,
) : AutoCloseable {
    /** Content retrieval — absorbed from khushu-data-api (v1.4.0); package `com.khushu.data` retained. */
    internal val data: KhushuContent = KhushuContent(fetcher, resolver, atlasFetcher)
    internal val cachedEngine: com.khushu.engine.CachedEngine = com.khushu.engine.CachedEngine(engine)
    private val cache = DayModelCache()

    val dua = DuaNamespace(this)
    val prayer = PrayerNamespace(this)
    val qada = QadaNamespace(this)
    val qibla = QiblaNamespace(this)
    /** Ephemeris facts for sky/AR views — positions, day events, tracks. */
    val astronomy = AstronomyNamespace(this)
    val calendar = CalendarNamespace(this)
    val mushaf = MushafNamespace(this)

    /** Read-only delegation over data-api retrieval — see [ContentNamespace]. */
    val content = ContentNamespace(this)

    /** Download plans + batch execution — see [DownloadsNamespace]. */
    val downloads = DownloadsNamespace(this)

    /** Offline hadith corpora lifecycle (attach → search/books) — see [SunnahNamespace]. */
    val sunnah = SunnahNamespace(this)

    /** Centralized bookmarks + reading stats — see [ObservanceNamespace]. */
    val observance = ObservanceNamespace(this)

    /** Pure notification schedule planner + deep-link/push contracts — see [NotificationNamespace]. */
    val notifications = NotificationNamespace(this)

    /** Zakat al-mal, fitrana, hawl, ushr, livestock, and annual overview — see [ZakatNamespace]. */
    val zakat = ZakatNamespace(this)

    /**
     * Release SQLite connections and any closeable data-layer state on process
     * teardown. The data layer's close runs ON the single SQLite thread — an
     * in-flight sunnah/FTS query drains before its connection is released
     * (v1.6.0: this used to race the dispatcher). The instance stays usable
     * for sunnah queries only after a fresh [SunnahNamespace.attach] — the
     * DayModel cache rebuilds lazily.
     */
    override fun close() {
        // runBlocking here is teardown-only (process death), never a request
        // path — the one sanctioned blocking bridge in the artifact.
        kotlinx.coroutines.runBlocking { withContext(data.sqlDispatcher) { data.close() } }
    }

    /**
     * Build (or fetch cached) the [DayModel] for [key]. The ONLY place prayer
     * times are computed for the day; adaptive serves read from it.
     */
    suspend fun dayModel(key: DayKey, forceRecompute: Boolean = false): DayModel {
        if (forceRecompute) cache.invalidate(key)
        return cache.get(key) { build(it) }
    }
    /**
     * App-start hook: prebuild the DayModel for [today] (and optionally
     * [tomorrow]'s — the night windows already span into it) and warm the
     * mushaf bundle assets for [mushafBundle] when supplied. Guarantees the
     * first frame never pays the day-build or bundle-load cost. Idempotent —
     * everything hits the instance caches.
     */
    suspend fun warmup(
        today: DayKey,
        includeTomorrow: Boolean = false,
        mushafBundle: Pair<String, String>? = null,
        mushafPages: IntRange = 1..5,
    ) {
        dayModel(today)
        if (includeTomorrow) {
            dayModel(today.copy(date = today.date.plusDays(1)))
        }
        mushafBundle?.let { bundleSpec -> mushaf.prefetchPages(bundleSpec.first, bundleSpec.second, mushafPages) }
    }

    /** The 491-dua slug index is corpus-wide, not per-day — build it once. */
    @Volatile private var duaSlugIndex: Map<String, List<com.khushu.data.model.Dua>>? = null
    private val slugMutex = Mutex()

    /**
     * The dua corpus is OPTIONAL for a day model.
     *
     * The day model exists to serve prayer times and the adaptive dua sections;
     * only the second half needs the corpus. Before this, a missing `content`
     * pack (or the boot race where the pack is still being seeded) made
     * `data.dua.duas()` throw `No ContentFetcher configured`, which killed the
     * WHOLE build — so prayer times died because dua content was unavailable.
     * That is the wrong dependency direction.
     *
     * On failure this returns an empty index and deliberately does NOT cache it,
     * so the next build retries. Once the pack lands, [invalidateDuaIndex] clears
     * any cached day models that were built without dua sections.
     */
    private suspend fun duaSlugIndex(): Map<String, List<com.khushu.data.model.Dua>> =
        duaSlugIndex ?: slugMutex.withLock {
            duaSlugIndex?.let { return@withLock it }
            val duas = runCatching { data.dua.duas() }.getOrNull()
                ?: return@withLock emptyMap() // not cached: retry on the next build
            val out = HashMap<String, MutableList<com.khushu.data.model.Dua>>()
            for (d in duas) out.getOrPut(d.subcategory) { mutableListOf() }.add(d)
            out.also { duaSlugIndex = it }
        }

    /**
     * Drop the cached dua index and every cached day model that may have been
     * built without it. Call after a `content` pack is installed so the day
     * model picks up its dua sections without waiting for a process restart.
     */
    suspend fun invalidateDuaIndex() {
        slugMutex.withLock { duaSlugIndex = null }
        data.islamicEvents.invalidateCache()
        cachedEngine.clearCaches()
        calendar.invalidateCaches()
        cache.clear()
    }

    suspend fun invalidateAllCaches() = invalidateDuaIndex()

    private suspend fun build(key: DayKey): DayModel {
        // O(1) slug lookups per probe; the index is built once per process.
        val bySlug = duaSlugIndex()

        val dayCalendarConfig = com.khushu.engine.calendar.CalendarConfiguration(
            primary = com.khushu.engine.calendar.CalendarConfiguration.Side.GREGORIAN,
            secondary = com.khushu.engine.calendar.CalendarConfiguration.Side.HIJRI,
            system = key.settings.calendarSystem,
            hijriOffsetDays = key.settings.hijriOffsetDays,
            countryCode = key.settings.calendarCountryCode,
        )
        val dataset = if (dayCalendarConfig.system == com.khushu.engine.calendar.CalendarSystem.COUNTRY_SIGHTED) {
            runCatching { data.islamicEvents.countryDataset() }
                .getOrDefault(com.khushu.engine.calendar.CountryHijriDataset.EMPTY)
        } else {
            com.khushu.engine.calendar.CountryHijriDataset.EMPTY
        }
        val hijri = runCatching {
            cachedEngine.hijri(key.date, dayCalendarConfig, dataset)
        }.getOrNull()
        val nextHijri = runCatching {
            cachedEngine.hijri(key.date.plusDays(1), dayCalendarConfig, dataset)
        }.getOrNull()
        val times = engine.prayer.times(
            key.location,
            key.date,
            key.settings.prayerConfig,
            key.zoneId,
            isRamadan = hijri?.month == 9,
        )
        val nextFajr = engine.prayer.times(
            key.location,
            key.date.plusDays(1),
            key.settings.prayerConfig,
            key.zoneId,
            isRamadan = nextHijri?.month == 9,
        ).fajr.raw

        val anchors = dua.anchors(times, nextFajr)
        val now = key.date.atStartOfDay(key.zoneId).toInstant()
        val ctx = AdaptiveContext(
            now = now,
            zoneId = key.zoneId,
            anchors = anchors,
            bedtime = key.settings.bedtime,
            wakeTime = key.settings.wakeTime,
            postPrayerDuration = key.settings.postPrayerDuration,
            eveningStart = key.settings.eveningStart,
            maxSections = 6, // build the FULL day set; DayModel.sections() applies the host's max
        )
        // Evaluate the day across its whole span: probe the day at each prayer
        // boundary + host-setting window start so every slot match is captured.
        val probePoints = buildList {
            add(now)
            listOf(
                times.fajr.adjusted ?: times.fajr.raw,
                times.sunrise.adjusted ?: times.sunrise.raw,
                times.dhuhr.adjusted ?: times.dhuhr.raw,
                times.asr.adjusted ?: times.asr.raw,
                times.maghrib.adjusted ?: times.maghrib.raw,
                times.isha.adjusted ?: times.isha.raw,
            ).forEach { b -> b?.let { add(it) } }
            anchors.let {
                it.lastThird?.let(::add)
                it.midnight?.let(::add)
                nextFajr?.let(::add)
            }
            key.settings.bedtime?.let { t -> add(t.atDate(key.date).atZone(key.zoneId).toInstant()) }
            key.settings.wakeTime?.let { t -> add(t.atDate(key.date).atZone(key.zoneId).toInstant()) }
        }.distinct().sorted()

        val seen = LinkedHashMap<Pair<String, Pair<Instant, Instant>?>, AdaptiveDuaSection>()
        for (probe in probePoints) {
            for (s in data.dua.adaptive(ctx.copy(now = probe), bySlug)) {
                seen.putIfAbsent(s.subcategory to s.window, s)
            }
        }
        return DayModel(key, times, nextFajr, seen.values.toList(), hijri = hijri)
    }
}
