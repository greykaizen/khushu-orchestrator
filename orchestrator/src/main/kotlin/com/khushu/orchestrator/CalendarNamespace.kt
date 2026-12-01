package com.khushu.orchestrator

import com.khushu.data.repo.CalendarEventLocalization
import com.khushu.data.repo.IslamicEventEntry
import com.khushu.data.repo.IslamicEventPack
import com.khushu.engine.calendar.CalendarConfiguration
import com.khushu.engine.calendar.CalendarParams
import com.khushu.engine.calendar.CalendarSystem
import com.khushu.engine.calendar.CivilCalendarType
import com.khushu.engine.calendar.CountryHijriDataset
import com.khushu.engine.calendar.CountryHijriTables
import com.khushu.engine.calendar.DualDate
import com.khushu.engine.calendar.FastRule
import com.khushu.engine.calendar.HijriArithmetic
import com.khushu.engine.calendar.HijriCalendar
import com.khushu.engine.calendar.HijriDate
import com.khushu.engine.calendar.LunarCalendarView
import com.khushu.engine.calendar.MonthBoundaries
import com.khushu.engine.calendar.MonthSummaryDay
import com.khushu.engine.calendar.RegionalCalendars
import com.khushu.engine.calendar.ResolvedHijriDate
import com.khushu.engine.core.geo.Location
import com.khushu.engine.prayer.PrayerConfiguration
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.time.Instant
import java.time.LocalDate
import java.time.Month
import java.time.YearMonth
import java.time.ZoneId
import java.time.format.TextStyle
import java.util.Locale

/**
 * Engine-computed hijri/solar/lunar math composed with data-api localized events,
 * country sighting tables, and 23-locale month names — cached with bounded LRU
 * and single-flight deduplication so screen swipes and day selections never re-query
 * SQL or thrash allocations.
 */
class CalendarNamespace internal constructor(private val o: KhushuOrchestrator) {

    private val gridMutex = Mutex()
    private val monthGridCache = object : LinkedHashMap<MonthGridCacheKey, MonthGrid>(36, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<MonthGridCacheKey, MonthGrid>?) = size > 36
    }
    private val inFlightGrids = HashMap<MonthGridCacheKey, Pair<Long, CompletableDeferred<MonthGrid>>>()
    private var cacheGeneration: Long = 0L

    private data class MonthGridCacheKey(
        val yearMonth: YearMonth,
        val location: Location,
        val zoneId: ZoneId,
        val config: CalendarConfiguration,
        val calendarParams: CalendarParams,
        val localeTag: String?,
        val enabledPackIds: Set<String>?,
    )

    /** Engine Hijri conversion alone for hosts needing synchronous Umm al-Qura/16-based date line. */
    fun hijri(date: LocalDate, offsetDays: Int = 0): HijriDate =
        o.cachedEngine.hijri(date, offsetDays)

    /** Configured Hijri conversion using cached country sighting tables when [CalendarSystem.COUNTRY_SIGHTED] is selected. */
    suspend fun hijri(date: LocalDate, config: CalendarConfiguration): HijriDate =
        hijriResolved(date, config).date

    /** Configured Hijri conversion paired with country table provenance and confirmation status. */
    suspend fun hijriResolved(date: LocalDate, config: CalendarConfiguration): ResolvedHijriDate {
        val dataset = datasetFor(config)
        return when (config.system) {
            CalendarSystem.COUNTRY_SIGHTED ->
                CountryHijriTables.resolveDate(
                    civilDate = date,
                    dataset = dataset,
                    countryCode = config.countryCode,
                    offsetDays = config.hijriOffsetDays,
                    fallbackSystem = config.fallbackSystem,
                )
            CalendarSystem.UMM_AL_QURA ->
                ResolvedHijriDate(
                    date = o.cachedEngine.hijri(date, config),
                    fromCountryTable = false,
                    resolvedCountryCode = null,
                    confirmed = true,
                )
            CalendarSystem.ISLAMIC_16_BASED ->
                ResolvedHijriDate(
                    date = o.cachedEngine.hijri(date, config),
                    fromCountryTable = false,
                    resolvedCountryCode = null,
                    confirmed = false,
                )
        }
    }

    /** Sunset-boundary Hijri date at [instant] honoring [config] and [prayerConfig]. */
    suspend fun islamicDateAt(
        instant: Instant,
        location: Location,
        zoneId: ZoneId,
        config: CalendarConfiguration,
        prayerConfig: PrayerConfiguration = PrayerConfiguration(),
    ): HijriDate = o.cachedEngine.islamicDateAt(
        instant = instant,
        location = location,
        zoneId = zoneId,
        config = config,
        prayerConfig = prayerConfig,
        countryDataset = datasetFor(config),
    )

    /** Dual-calendar lines for one civil date behind the orchestrator wall. */
    suspend fun dualDates(date: LocalDate, config: CalendarConfiguration): DualDate =
        o.cachedEngine.dualDates(date, config, datasetFor(config))

    /** Reverse Hijri -> Gregorian conversion honoring [config] and country sightings. */
    suspend fun convertHijriToGregorian(
        hijriYear: Int,
        hijriMonth: Int,
        hijriDay: Int,
        config: CalendarConfiguration,
    ): LocalDate = o.cachedEngine.hijriToGregorian(
        hijriYear = hijriYear,
        hijriMonth = hijriMonth,
        hijriDay = hijriDay,
        config = config,
        countryDataset = datasetFor(config),
    )

    /** Twelve month lengths (29/30/sanitized country span) for [hijriYear]. */
    suspend fun hijriMonthLengths(hijriYear: Int, config: CalendarConfiguration): List<Int> =
        o.cachedEngine.hijriMonthLengths(hijriYear, config, datasetFor(config))

    /** Civil boundaries of one Hijri month honoring [config] and country sightings. */
    suspend fun monthBoundaries(
        hijriYear: Int,
        hijriMonth: Int,
        config: CalendarConfiguration,
    ): MonthBoundaries = HijriArithmetic.monthBoundaries(hijriYear, hijriMonth, config, datasetFor(config))

    /** Per-evening sunset lunar illumination & position facts for one Hijri month (memoized). */
    suspend fun lunarMonthView(
        hijriYear: Int,
        hijriMonth: Int,
        location: Location,
        zoneId: ZoneId,
        config: CalendarConfiguration = CalendarConfiguration(primary = CalendarConfiguration.Side.HIJRI),
    ): List<LunarCalendarView.LunarDayFact> = o.cachedEngine.lunarMonthView(
        hijriYear = hijriYear,
        hijriMonth = hijriMonth,
        location = location,
        zoneId = zoneId,
        config = config,
        countryDataset = datasetFor(config),
    )

    /** Localized 12 Hijri month names from the corpus (`ar`, `id`, `tr`, `ur`, `bn`, `en`/default, ...). */
    suspend fun localizedMonthNames(localeTag: String? = null): List<String> {
        val byLoc = o.data.islamicEvents.monthNamesByLocale()
        val matched = resolveLocaleKey(byLoc.keys, localeTag)?.let { byLoc[it] }
        return matched ?: (1..12).map { HijriCalendar.monthName(it) }
    }

    /** Localized 7 Islamic weekday names (Sunday..Saturday) if present (`"ar"` or `"default"` translit). */
    suspend fun localizedWeekdayNames(localeTag: String? = null): List<String> {
        val byLoc = o.data.islamicEvents.weekdayNamesByLocale()
        return resolveLocaleKey(byLoc.keys, localeTag)?.let { byLoc[it] }
            ?: byLoc["default"]
            ?: emptyList()
    }

    /** Formatted Hijri month/year header range spanning a civil month (`"Sha'ban – Ramadan 1447 AH"`). */
    suspend fun monthHeader(
        yearMonth: YearMonth,
        config: CalendarConfiguration,
        localeTag: String? = null,
    ): CalendarMonthHeader {
        val names = localizedMonthNames(localeTag)
        val firstResolved = hijriResolved(yearMonth.atDay(1), config)
        val lastResolved = hijriResolved(yearMonth.atEndOfMonth(), config)
        val firstH = firstResolved.date
        val lastH = lastResolved.date
        val firstMonthName = names.getOrElse(firstH.month - 1) { firstH.monthName }
        val lastMonthName = names.getOrElse(lastH.month - 1) { lastH.monthName }
        val rangeLabel = when {
            firstH.year != lastH.year -> "$firstMonthName ${firstH.year} – $lastMonthName ${lastH.year} AH"
            firstH.month != lastH.month -> "$firstMonthName – $lastMonthName ${firstH.year} AH"
            else -> "$firstMonthName ${firstH.year} AH"
        }
        return CalendarMonthHeader(
            yearMonth = yearMonth,
            firstHijri = firstH,
            lastHijri = lastH,
            hijriRangeLabel = rangeLabel,
            confirmed = firstResolved.confirmed && lastResolved.confirmed,
            resolvedCountryCode = firstResolved.resolvedCountryCode ?: lastResolved.resolvedCountryCode,
        )
    }

    /** Number of months in one year of [config]'s active primary calendar (12, or 13 for Coptic/Ethiopian). */
    fun monthsInYear(config: CalendarConfiguration): Int =
        if (config.primary == CalendarConfiguration.Side.GREGORIAN &&
            (config.civilCalendar == CivilCalendarType.COPTIC || config.civilCalendar == CivilCalendarType.ETHIOPIAN)
        ) 13 else 12

    /** Ordered month names for [config]'s active primary calendar. */
    suspend fun primaryMonthNames(
        config: CalendarConfiguration,
        localeTag: String? = null,
    ): List<String> = when (config.primary) {
        CalendarConfiguration.Side.HIJRI -> localizedMonthNames(localeTag)
        CalendarConfiguration.Side.GREGORIAN -> civilMonthNames(config.civilCalendar, localeTag)
    }

    /** Resolves exact [PrimaryMonthSpan] (start/end dates + localized titles) for any primary calendar. */
    suspend fun primaryMonthSpan(
        year: Int,
        month: Int,
        config: CalendarConfiguration,
        localeTag: String? = null,
    ): PrimaryMonthSpan {
        val count = monthsInYear(config)
        val safeMonth = month.coerceIn(1, count)
        val nextYear = if (safeMonth >= count) year + 1 else year
        val nextMonth = if (safeMonth >= count) 1 else safeMonth + 1
        val startDate: LocalDate
        val endDate: LocalDate
        if (config.primary == CalendarConfiguration.Side.HIJRI) {
            startDate = convertHijriToGregorian(year, safeMonth, 1, config)
            val nextStart = convertHijriToGregorian(nextYear, nextMonth, 1, config)
            val rawEnd = nextStart.minusDays(1)
            endDate = if (rawEnd.isBefore(startDate)) startDate.plusDays(28) else rawEnd
        } else {
            val sys = config.civilCalendar
            if (sys == CivilCalendarType.GREGORIAN || sys == CivilCalendarType.JAPANESE) {
                val ym = YearMonth.of(year, safeMonth)
                startDate = ym.atDay(1)
                endDate = ym.atEndOfMonth()
            } else {
                startDate = RegionalCalendars.fromRegional(sys, year, safeMonth, 1)
                endDate = RegionalCalendars.fromRegional(sys, nextYear, nextMonth, 1).minusDays(1)
            }
        }
        return buildPrimaryMonthSpan(
            year = year,
            month = safeMonth,
            startDate = startDate,
            endDate = endDate,
            monthsInYear = count,
            config = config,
            localeTag = localeTag,
        )
    }

    /** Resolves the active primary calendar month containing civil [date]. */
    suspend fun primaryMonthContaining(
        date: LocalDate,
        config: CalendarConfiguration,
        localeTag: String? = null,
    ): PrimaryMonthSpan = when (config.primary) {
        CalendarConfiguration.Side.HIJRI -> {
            val h = hijriResolved(date, config).date
            primaryMonthSpan(h.year, h.month, config, localeTag)
        }
        CalendarConfiguration.Side.GREGORIAN -> {
            val sys = config.civilCalendar
            if (sys == CivilCalendarType.GREGORIAN || sys == CivilCalendarType.JAPANESE) {
                primaryMonthSpan(date.year, date.monthValue, config, localeTag)
            } else {
                val r = RegionalCalendars.toRegional(date, sys)
                primaryMonthSpan(r.year, r.month, config, localeTag)
            }
        }
    }

    /** Shifts ([year], [month]) by [deltaMonths] in [config]'s active primary calendar. */
    suspend fun shiftPrimaryMonth(
        year: Int,
        month: Int,
        deltaMonths: Int,
        config: CalendarConfiguration,
        localeTag: String? = null,
    ): PrimaryMonthSpan {
        val count = monthsInYear(config)
        val total = (year.toLong() * count + (month - 1)) + deltaMonths
        val targetYear = Math.floorDiv(total, count.toLong()).toInt()
        val targetMonth = Math.floorMod(total, count.toLong()).toInt() + 1
        return primaryMonthSpan(targetYear, targetMonth, config, localeTag)
    }

    private suspend fun buildPrimaryMonthSpan(
        year: Int,
        month: Int,
        startDate: LocalDate,
        endDate: LocalDate,
        monthsInYear: Int,
        config: CalendarConfiguration,
        localeTag: String?,
    ): PrimaryMonthSpan {
        val locale = parseLocaleOrDefault(localeTag)
        val hijriNames = localizedMonthNames(localeTag)
        val civilNames = civilMonthNames(config.civilCalendar, localeTag)
        val monthNames = if (config.primary == CalendarConfiguration.Side.HIJRI) hijriNames else civilNames

        val primaryName: String
        val primaryWithYear: String
        val confirmed: Boolean
        val countryCode: String?
        if (config.primary == CalendarConfiguration.Side.HIJRI) {
            val firstRes = hijriResolved(startDate, config)
            val endRes = hijriResolved(endDate, config)
            primaryName = hijriNames.getOrElse(month - 1) { HijriCalendar.monthName(month) }
            primaryWithYear = "$primaryName $year AH"
            confirmed = firstRes.confirmed && endRes.confirmed
            countryCode = firstRes.resolvedCountryCode ?: endRes.resolvedCountryCode
        } else {
            val sys = config.civilCalendar
            primaryName = civilNames.getOrElse(month - 1) { month.toString() }
            primaryWithYear = when (sys) {
                CivilCalendarType.JAPANESE -> {
                    val reg = RegionalCalendars.toRegional(startDate, sys)
                    val era = reg.eraLabel?.takeIf { it.isNotBlank() }?.let { "$it " } ?: ""
                    "$primaryName $era${reg.year}"
                }
                else -> "$primaryName $year"
            }
            val firstRes = hijriResolved(startDate, config)
            val endRes = hijriResolved(endDate, config)
            confirmed = firstRes.confirmed && endRes.confirmed
            countryCode = firstRes.resolvedCountryCode ?: endRes.resolvedCountryCode
        }

        // Secondary month names spanning [startDate..endDate] cleanly sampled at start, mid, end.
        val sampleDates = listOf(
            startDate,
            startDate.plusDays(java.time.temporal.ChronoUnit.DAYS.between(startDate, endDate) / 2),
            endDate,
        )
        val secondaryNames: List<String>
        val secondaryRange: String
        if (config.secondary == null) {
            secondaryNames = emptyList()
            secondaryRange = ""
        } else if (config.primary == CalendarConfiguration.Side.HIJRI) {
            // Secondary is civil/regional calendar
            val pairs = sampleDates.map { d ->
                val r = RegionalCalendars.toRegional(d, config.civilCalendar)
                val mName = civilNames.getOrElse(r.month - 1) { r.monthName }
                val yStr = if (config.civilCalendar == CivilCalendarType.JAPANESE && !r.eraLabel.isNullOrBlank()) {
                    "${r.eraLabel} ${r.year}"
                } else {
                    r.year.toString()
                }
                mName to yStr
            }.distinct()
            secondaryNames = pairs.map { it.first }.distinct().take(2)
            secondaryRange = formatSpanRange(pairs)
        } else {
            // Secondary is Hijri
            val pairs = sampleDates.map { d ->
                val h = hijriResolved(d, config).date
                val mName = hijriNames.getOrElse(h.month - 1) { h.monthName }
                mName to "${h.year} AH"
            }.distinct()
            secondaryNames = pairs.map { it.first }.distinct().take(2)
            secondaryRange = formatSpanRange(pairs)
        }

        return PrimaryMonthSpan(
            year = year,
            month = month,
            startDate = startDate,
            endDate = endDate,
            monthsInYear = monthsInYear,
            monthNamesInYear = monthNames,
            primaryMonthName = primaryName,
            primaryTitleWithYear = primaryWithYear,
            secondaryMonthNames = secondaryNames,
            secondaryRangeWithYear = secondaryRange,
            confirmed = confirmed,
            resolvedCountryCode = countryCode,
        )
    }

    private fun civilMonthNames(system: CivilCalendarType, localeTag: String?): List<String> {
        val loc = parseLocaleOrDefault(localeTag)
        return when (system) {
            CivilCalendarType.GREGORIAN,
            CivilCalendarType.JAPANESE,
            CivilCalendarType.MINGUO,
            CivilCalendarType.THAI_BUDDHIST,
            -> Month.entries.map { it.getDisplayName(TextStyle.FULL, loc) }
            else -> RegionalCalendars.monthNames(system)
        }
    }

    private fun parseLocaleOrDefault(localeTag: String?): Locale =
        localeTag?.takeIf { it.isNotBlank() }?.let(Locale::forLanguageTag) ?: Locale.getDefault()

    private fun formatSpanRange(pairs: List<Pair<String, String>>): String {
        if (pairs.isEmpty()) return ""
        val first = pairs.first()
        val last = pairs.last()
        return when {
            pairs.size == 1 -> "${first.first} ${first.second}"
            first.second == last.second -> "${first.first} – ${last.first} ${last.second}"
            else -> "${first.first} ${first.second} – ${last.first} ${last.second}"
        }
    }

    /** Available corpus event packs (core, Seerah, scholars/Imams). */
    suspend fun eventPacks(): List<IslamicEventPack> = o.data.islamicEvents.packs()

    /** Supported ISO-3166 country codes for country-level moon sighting tables. */
    suspend fun supportedCountryCodes(): Set<String> {
        val dataset = o.data.islamicEvents.countryDataset()
        return if (dataset.isEmpty) CountryHijriTables.SUPPORTED_CODES else dataset.tables.keys
    }

    /** Whether [eventIdOrKey] is officially confirmed for ([hijriYear], [countryCode]). */
    suspend fun isHolidayConfirmed(
        hijriYear: Int,
        countryCode: String?,
        eventIdOrKey: String,
    ): Boolean = CountryHijriTables.isConfirmedHoliday(
        dataset = o.data.islamicEvents.countryDataset(),
        countryCode = countryCode,
        hijriYear = hijriYear,
        eventKeyOrId = eventIdOrKey,
    )

    /** One civil day: engine hijri conversion + data-api event localization joined. */
    data class LocatedDay(
        val gregorian: LocalDate,
        val hijriYear: Int,
        val hijriMonth: Int,
        val hijriDay: Int,
        val hijriOffsetApplied: Int,
        /** Display entries from the islamic-calendar corpus for this hijri date. */
        val events: List<IslamicEventEntry>,
        val confirmed: Boolean = true,
        val resolvedCountryCode: String? = null,
    )

    /** Legacy offset-only signature retained cleanly. */
    suspend fun eventsFor(
        range: List<LocalDate>,
        hijriOffsetDays: Int = 0,
    ): List<LocatedDay> = eventsFor(
        range = range,
        config = CalendarConfiguration(
            primary = CalendarConfiguration.Side.GREGORIAN,
            secondary = CalendarConfiguration.Side.HIJRI,
            hijriOffsetDays = hijriOffsetDays,
        ),
    )

    /**
     * Batch-join Hijri dates and localized corpus events across [range].
     * Uses in-memory cached `all()` + `localizations()` + `countryDataset()` so zero
     * per-day SQL queries occur regardless of [range] size.
     */
    suspend fun eventsFor(
        range: List<LocalDate>,
        config: CalendarConfiguration,
        localeTag: String? = null,
        enabledPackIds: Set<String>? = null,
    ): List<LocatedDay> {
        if (range.isEmpty()) return emptyList()
        val dataset = datasetFor(config)
        val allEvents = o.data.islamicEvents.all()
        val locByEvent = indexLocalizations(localeTag)

        // Pre-index events by (month, day) ONCE instead of per-day SQL queries.
        val eventsByMonthDay = allEvents
            .filter { e -> isPackActive(e, enabledPackIds) }
            .groupBy { it.hijriMonth to it.hijriDay }

        return range.map { date ->
            val resolved = resolveDateWith(date, config, dataset)
            val h = resolved.date
            val raw = eventsByMonthDay[h.month to h.day].orEmpty()
            val decorated = decorateEvents(raw, h.year, config.countryCode, dataset, locByEvent)
            LocatedDay(
                gregorian = date,
                hijriYear = h.year,
                hijriMonth = h.month,
                hijriDay = h.day,
                hijriOffsetApplied = h.offsetApplied,
                events = decorated,
                confirmed = resolved.confirmed,
                resolvedCountryCode = resolved.resolvedCountryCode,
            )
        }
    }

    /** Fetches cached [MonthGridDay]s across any arbitrary date span (reusing per-Gregorian-month LRU cache). */
    suspend fun dateRangeGrid(
        startDate: LocalDate,
        endDate: LocalDate,
        location: Location,
        zoneId: ZoneId,
        config: CalendarConfiguration,
        calendarParams: CalendarParams = CalendarParams(hijriOffsetDays = config.hijriOffsetDays),
        localeTag: String? = null,
        enabledPackIds: Set<String>? = null,
    ): Map<LocalDate, MonthGridDay> {
        if (endDate.isBefore(startDate)) return emptyMap()
        val firstYm = YearMonth.from(startDate)
        val lastYm = YearMonth.from(endDate)
        val out = LinkedHashMap<LocalDate, MonthGridDay>()
        var cursor = firstYm
        while (!cursor.isAfter(lastYm)) {
            val grid = monthGrid(
                yearMonth = cursor,
                location = location,
                zoneId = zoneId,
                config = config,
                calendarParams = calendarParams,
                localeTag = localeTag,
                enabledPackIds = enabledPackIds,
            )
            for (day in grid.days) {
                val d = day.summary.date
                if (!d.isBefore(startDate) && !d.isAfter(endDate)) {
                    out[d] = day
                }
            }
            cursor = cursor.plusMonths(1)
        }
        return out
    }

    /**
     * Whole-month composite for calendar grid screens (bounded LRU + single-flight deduplicated).
     */
    suspend fun monthGrid(
        yearMonth: YearMonth,
        location: Location,
        zoneId: ZoneId,
        config: CalendarConfiguration,
        calendarParams: CalendarParams = CalendarParams(hijriOffsetDays = config.hijriOffsetDays),
    ): MonthGrid = monthGrid(
        yearMonth = yearMonth,
        location = location,
        zoneId = zoneId,
        config = config,
        calendarParams = calendarParams,
        localeTag = null,
        enabledPackIds = null,
    )

    suspend fun monthGrid(
        yearMonth: YearMonth,
        location: Location,
        zoneId: ZoneId,
        config: CalendarConfiguration,
        calendarParams: CalendarParams = CalendarParams(hijriOffsetDays = config.hijriOffsetDays),
        localeTag: String? = null,
        enabledPackIds: Set<String>? = null,
    ): MonthGrid {
        val key = MonthGridCacheKey(
            yearMonth = yearMonth,
            location = location,
            zoneId = zoneId,
            config = config,
            calendarParams = calendarParams,
            localeTag = localeTag,
            enabledPackIds = enabledPackIds?.toSet(),
        )
        while (true) {
            val (deferred, owner, gen) = gridMutex.withLock {
                monthGridCache[key]?.let { return it }
                val existing = inFlightGrids[key]
                if (existing != null) {
                    Triple(existing.second, false, existing.first)
                } else {
                    val created = CompletableDeferred<MonthGrid>()
                    inFlightGrids[key] = cacheGeneration to created
                    Triple(created, true, cacheGeneration)
                }
            }
            if (!owner) return deferred.await()
            return try {
                val built = buildMonthGrid(yearMonth, location, zoneId, config, calendarParams, localeTag, enabledPackIds)
                gridMutex.withLock {
                    if (cacheGeneration == gen) {
                        monthGridCache[key] = built
                    }
                }
                deferred.complete(built)
                built
            } catch (t: Throwable) {
                deferred.completeExceptionally(t)
                throw t
            } finally {
                gridMutex.withLock {
                    if (inFlightGrids[key]?.second === deferred) {
                        inFlightGrids.remove(key)
                    }
                }
            }
        }
    }

    private suspend fun buildMonthGrid(
        yearMonth: YearMonth,
        location: Location,
        zoneId: ZoneId,
        config: CalendarConfiguration,
        calendarParams: CalendarParams,
        localeTag: String?,
        enabledPackIds: Set<String>?,
    ): MonthGrid {
        val dataset = datasetFor(config)
        val summary = o.cachedEngine.monthSummary(
            civilMonth = yearMonth,
            location = location,
            zoneId = zoneId,
            config = config,
            calendarParams = calendarParams,
            countryDataset = dataset,
        )
        val allEvents = o.data.islamicEvents.all()
        val locByEvent = indexLocalizations(localeTag)
        val eventsByMonthDay = allEvents
            .filter { e -> isPackActive(e, enabledPackIds) }
            .groupBy { it.hijriMonth to it.hijriDay }

        val days = summary.days.map { day ->
            val hijri = day.dual.hijriLine()
            val rawEvents = hijri?.let { eventsByMonthDay[it.month to it.day] }.orEmpty()
            val decorated = if (hijri != null && rawEvents.isNotEmpty()) {
                decorateEvents(rawEvents, hijri.year, config.countryCode, dataset, locByEvent)
            } else {
                emptyList()
            }
            val confirmed = if (hijri != null && config.system == CalendarSystem.COUNTRY_SIGHTED) {
                CountryHijriTables.isConfirmedHoliday(
                    dataset = dataset,
                    countryCode = config.countryCode,
                    hijriYear = hijri.year,
                    eventKeyOrId = when (hijri.month) {
                        9 -> "ramadan"
                        10 -> "eidulfitr"
                        12 -> "eiduladha"
                        else -> ""
                    },
                )
            } else {
                true
            }
            MonthGridDay(
                summary = day,
                displayEvents = decorated,
                fastRules = day.fastRules,
                isHijriConfirmed = confirmed,
                resolvedCountryCode = if (config.system == CalendarSystem.COUNTRY_SIGHTED) config.countryCode else null,
            )
        }
        return MonthGrid(yearMonth = yearMonth, days = days)
    }

    /** All localized events matching [enabledPackIds] (null = default enabled packs). */
    suspend fun allEvents(
        localeTag: String? = null,
        enabledPackIds: Set<String>? = null,
    ): List<IslamicEventEntry> {
        val locByEvent = indexLocalizations(localeTag)
        val all = o.data.islamicEvents.all().filter { isPackActive(it, enabledPackIds) }
        return all.map { e ->
            val loc = locByEvent[e.id]
            e.copy(
                title = loc?.titleConfirmed?.takeIf { it.isNotBlank() } ?: e.title,
                wikiUrl = loc?.wikiUrl ?: e.wikiUrl,
            )
        }
    }

    /** Search Islamic, Seerah, and scholar events across title, description, significance, and citation. */
    suspend fun searchEvents(
        query: String,
        localeTag: String? = null,
        enabledPackIds: Set<String>? = null,
    ): List<IslamicEventEntry> {
        val q = query.trim().lowercase(Locale.ROOT)
        val pool = allEvents(localeTag, enabledPackIds)
        if (q.isEmpty()) return pool
        return pool.filter { e ->
            e.title.lowercase(Locale.ROOT).contains(q) ||
                e.description.lowercase(Locale.ROOT).contains(q) ||
                e.significance.lowercase(Locale.ROOT).contains(q) ||
                e.citation.lowercase(Locale.ROOT).contains(q) ||
                e.category.lowercase(Locale.ROOT).contains(q)
        }
    }

    /** Next [count] upcoming corpus events at or after [after] honoring [config] & [enabledPackIds]. */
    suspend fun upcomingEvents(
        after: LocalDate,
        count: Int,
        config: CalendarConfiguration,
        localeTag: String? = null,
        enabledPackIds: Set<String>? = null,
    ): List<Pair<LocalDate, IslamicEventEntry>> {
        if (count <= 0) return emptyList()
        val dataset = datasetFor(config)
        val pool = allEvents(localeTag, enabledPackIds)
        val startYear = hijriResolved(after, config).date.year
        val hits = ArrayList<Pair<LocalDate, IslamicEventEntry>>()
        for (hYear in startYear..(startYear + 2)) {
            for (ev in pool) {
                val civil = runCatching {
                    o.cachedEngine.hijriToGregorian(hYear, ev.hijriMonth, ev.hijriDay, config, dataset)
                }.getOrNull() ?: continue
                if (!civil.isBefore(after)) {
                    val confirmed = if (config.system == CalendarSystem.COUNTRY_SIGHTED) {
                        CountryHijriTables.isConfirmedHoliday(dataset, config.countryCode, hYear, ev.id)
                    } else true
                    hits += civil to ev.copy(confirmed = confirmed)
                }
            }
        }
        return hits.sortedWith(compareBy({ it.first }, { it.second.title })).take(count)
    }

    /** Drop cached month grids (and underlying cachedEngine calendar domain). */
    suspend fun invalidateCaches() {
        gridMutex.withLock {
            cacheGeneration++
            monthGridCache.clear()
            inFlightGrids.clear()
        }
        o.cachedEngine.clearCaches("calendar")
    }

    private suspend fun datasetFor(config: CalendarConfiguration): CountryHijriDataset =
        if (config.system == CalendarSystem.COUNTRY_SIGHTED) o.data.islamicEvents.countryDataset()
        else CountryHijriDataset.EMPTY

    private fun resolveDateWith(
        date: LocalDate,
        config: CalendarConfiguration,
        dataset: CountryHijriDataset,
    ): ResolvedHijriDate = when (config.system) {
        CalendarSystem.COUNTRY_SIGHTED -> CountryHijriTables.resolveDate(
            civilDate = date,
            dataset = dataset,
            countryCode = config.countryCode,
            offsetDays = config.hijriOffsetDays,
            fallbackSystem = config.fallbackSystem,
        )
        CalendarSystem.UMM_AL_QURA -> ResolvedHijriDate(
            date = o.cachedEngine.hijri(date, config),
            fromCountryTable = false,
            resolvedCountryCode = null,
            confirmed = true,
        )
        CalendarSystem.ISLAMIC_16_BASED -> ResolvedHijriDate(
            date = o.cachedEngine.hijri(date, config),
            fromCountryTable = false,
            resolvedCountryCode = null,
            confirmed = false,
        )
    }

    private suspend fun indexLocalizations(localeTag: String?): Map<String, CalendarEventLocalization> {
        val allLocs = o.data.islamicEvents.localizations()
        if (allLocs.isEmpty()) return emptyMap()
        val byEvent = allLocs.groupBy { it.eventId }
        val normalized = normalizeLocaleCandidates(localeTag)
        val out = HashMap<String, CalendarEventLocalization>(byEvent.size)
        for ((evId, list) in byEvent) {
            val picked = normalized.firstNotNullOfOrNull { cand -> list.firstOrNull { it.locale == cand } }
                ?: list.firstOrNull { it.locale == "generic" }
                ?: list.firstOrNull { it.locale == "default" }
                ?: list.firstOrNull()
            if (picked != null) out[evId] = picked
        }
        return out
    }

    private fun decorateEvents(
        raw: List<IslamicEventEntry>,
        hijriYear: Int,
        countryCode: String?,
        dataset: CountryHijriDataset,
        locByEvent: Map<String, CalendarEventLocalization>,
    ): List<IslamicEventEntry> = raw.map { entry ->
        val loc = locByEvent[entry.id]
        val isSightingSensitive = entry.id in SIGHTING_SENSITIVE_IDS
        val confirmed = if (isSightingSensitive && !dataset.isEmpty) {
            CountryHijriTables.isConfirmedHoliday(dataset, countryCode, hijriYear, entry.id)
        } else {
            true
        }
        val title = when {
            loc != null && confirmed -> loc.titleConfirmed
            loc != null && !confirmed -> loc.titleTentative
            else -> entry.title
        }.ifBlank { entry.title }
        entry.copy(
            title = title,
            wikiUrl = loc?.wikiUrl ?: entry.wikiUrl,
            confirmed = confirmed,
        )
    }

    private fun isPackActive(e: IslamicEventEntry, enabledPackIds: Set<String>?): Boolean =
        if (enabledPackIds != null) e.packId in enabledPackIds else e.defaultEnabled

    private fun resolveLocaleKey(keys: Set<String>, localeTag: String?): String? {
        for (cand in normalizeLocaleCandidates(localeTag)) {
            if (cand in keys) return cand
        }
        return if ("default" in keys) "default" else null
    }

    private fun normalizeLocaleCandidates(localeTag: String?): List<String> {
        val raw = localeTag?.trim()?.replace('_', '-')?.takeIf { it.isNotBlank() }
            ?: Locale.getDefault().toLanguageTag()
        val parts = raw.split('-').filter { it.isNotBlank() }
        val lang = parts.getOrNull(0)?.lowercase(Locale.ROOT).orEmpty()
        val region = parts.getOrNull(1)?.uppercase(Locale.ROOT).orEmpty()
        val full = if (region.isNotEmpty()) "$lang-$region" else lang
        val list = ArrayList<String>(6)
        if (full.isNotEmpty()) list.add(full)
        if (lang == "in") list.add("id")
        if (lang == "bn" && region == "BD") list.add("bd")
        if (region == "BN" || (lang == "ms" && region == "BN")) list.add("bn")
        if (lang == "ms") list.add("my")
        if (lang.isNotEmpty() && lang !in list) list.add(lang)
        if (lang == "zh") list.add("zh-CN")
        if (lang == "en") list.add("generic")
        list.add("default")
        return list.distinct()
    }

    private fun DualDate.hijriLine(): HijriDate? =
        when (val line = primary) {
            is com.khushu.engine.calendar.DateLine.Hijri -> line.date
            else -> (secondary as? com.khushu.engine.calendar.DateLine.Hijri)?.date
        }

    companion object {
        private val SIGHTING_SENSITIVE_IDS = setOf("ramadan_begins", "eid_al_fitr", "eid_al_adha")
    }
}

data class CalendarMonthHeader(
    val yearMonth: YearMonth,
    val firstHijri: HijriDate,
    val lastHijri: HijriDate,
    val hijriRangeLabel: String,
    val confirmed: Boolean = true,
    val resolvedCountryCode: String? = null,
)

/** One grid cell: engine month-summary day + data-api localized display entries. */
data class MonthGridDay(
    val summary: MonthSummaryDay,
    val displayEvents: List<IslamicEventEntry>,
    val fastRules: List<FastRule> = summary.fastRules,
    val isHijriConfirmed: Boolean = true,
    val resolvedCountryCode: String? = null,
)

data class MonthGrid(
    val yearMonth: YearMonth,
    val days: List<MonthGridDay>,
)

data class PrimaryMonthSpan(
    val year: Int,
    val month: Int,
    val startDate: LocalDate,
    val endDate: LocalDate,
    val monthsInYear: Int,
    val monthNamesInYear: List<String>,
    val primaryMonthName: String,
    val primaryTitleWithYear: String,
    val secondaryMonthNames: List<String>,
    val secondaryRangeWithYear: String,
    val confirmed: Boolean = true,
    val resolvedCountryCode: String? = null,
)
