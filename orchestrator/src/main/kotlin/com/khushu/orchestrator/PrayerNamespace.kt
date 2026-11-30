package com.khushu.orchestrator

import com.khushu.engine.prayer.PrayerStatus
import com.khushu.orchestrator.config.AutoSettings
import com.khushu.orchestrator.config.PrayerEntry
import com.khushu.orchestrator.config.PrayerOccasionCategory
import com.khushu.orchestrator.config.PrayerOccurrence
import com.khushu.orchestrator.config.PrayerFastingFacts
import com.khushu.orchestrator.config.PrayerForbiddenWindows
import com.khushu.orchestrator.config.PrayerJumuah
import com.khushu.orchestrator.config.PrayerLogRecord
import com.khushu.orchestrator.config.PrayerStreakStats
import com.khushu.orchestrator.config.PrayerTravelFacts
import com.khushu.orchestrator.config.RegionalPrayerDefaults
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.YearMonth
import java.time.ZonedDateTime
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * Prayer presentation composites — served from the cached [DayModel] (zero
 * recomputation; every window/derivation below reads precomputed prayer
 * times). The home countdown loop reuses the exact boundary-wake machinery
 * proven in [DuaNamespace.adaptiveFlow].
 *
 * NOTIFICATION CONTRACT: this namespace computes WHEN; the host schedules
 * HOW (AlarmManager/channels/boot-restore stay host-side — family doctrine:
 * notifications/scheduling are caller-side).
 *
 * All members are suspend (v1.4.2): cold-path day builds fetch content and
 * must never runBlocking on the caller's thread.
 */
class PrayerNamespace internal constructor(private val o: KhushuOrchestrator) {

    /**
     * Current prayer state at [now], derived from the DayModel's cached
     * [com.khushu.engine.prayer.PrayerTimesResult] — the engine's own
     * [PrayerStatus] shape (same API, no recomputation).
     *
     * Suspend (v1.4.2): a cold cache builds the day model here instead of
     * runBlocking network I/O on the caller's thread.
     */
    suspend fun status(key: DayKey, now: Instant): PrayerStatus =
        deriveStatus(key, now)

    /**
     * One-stop home-screen snapshot: the cached day's full prayer times plus
     * the current [PrayerStatus] and the next precomputed trigger boundary —
     * a single call for hosts that render all three together. The status may
     * derive from a neighbouring day's chain (see [status]); [times]/[key] are
     * the plan for [key] itself.
     */
    suspend fun dayOverview(key: DayKey, now: Instant): PrayerDayOverview {
        val model = o.dayModel(key)
        return PrayerDayOverview(
            key = key,
            date = key.date,
            zoneId = key.zoneId,
            times = model.prayerTimes,
            status = status(key, now),
            nextBoundary = model.nextBoundary(now),
        )
    }

    /**
     * Reactive [dayOverview]: reuses [statusFlow]'s boundary-wake timer (no
     * duplicated polling/arithmetic) and maps each emitted status onto a fresh
     * overview, tracking the civil date of `now`. Suspend only because the
     * initial value needs a cold day build — the flow itself is hot in [scope].
     */
    suspend fun dayOverviewFlow(
        key: DayKey,
        scope: CoroutineScope,
        startNow: Instant,
        maxWait: Duration = Duration.ofHours(1),
        nowNow: () -> Instant = { Instant.now() },
        timeScale: Double = 1.0,
    ): StateFlow<PrayerDayOverview> {
        require(timeScale > 0) { "timeScale must be positive" }
        val state = MutableStateFlow(dayOverview(key, startNow))
        val statuses = statusFlow(key, scope, startNow, maxWait, nowNow, timeScale)
        scope.launch {
            statuses.collect { s ->
                val civilKey = key.copy(
                    date = ZonedDateTime.ofInstant(s.now, key.zoneId).toLocalDate(),
                )
                val model = o.dayModel(civilKey)
                state.value = PrayerDayOverview(
                    key = civilKey,
                    date = civilKey.date,
                    zoneId = civilKey.zoneId,
                    times = model.prayerTimes,
                    status = s,
                    nextBoundary = model.nextBoundary(s.now),
                )
            }
        }
        return state.asStateFlow()
    }

    /**
     * The home-screen countdown loop — same boundary-wake machinery as
     * [DuaNamespace.adaptiveFlow]: emits the status, sleeps until the next
     * precomputed prayer boundary, re-emits. Virtual-time testable via
     * [nowNow] + [timeScale].
     */
    fun statusFlow(
        key: DayKey,
        scope: CoroutineScope,
        startNow: Instant,
        maxWait: Duration = Duration.ofHours(1),
        nowNow: () -> Instant = { Instant.now() },
        timeScale: Double = 1.0,
    ): StateFlow<PrayerStatus> {
        require(timeScale > 0) { "timeScale must be positive" }
        val state = MutableStateFlow(PrayerStatus(null, null, null, null, startNow))
        scope.launch {
            var now = startNow
            var currentKey = key
            while (true) {
                state.value = deriveStatus(currentKey, now)
                val boundary = o.dayModel(currentKey).nextBoundary(now)
                val waitMs = when (boundary) {
                    null -> (maxWait.toMillis() / timeScale).toLong().coerceAtLeast(50L)
                    else -> (Duration.between(now, boundary).toMillis() / timeScale)
                        .toLong().coerceIn(50L, (maxWait.toMillis() / timeScale).toLong())
                }
                delay(waitMs)
                now = nowNow()
                // Track the civil date of `now` in BOTH directions — the plan
                // of the day the instant belongs to is the one that serves.
                currentKey = currentKey.copy(
                    date = java.time.ZonedDateTime.ofInstant(now, currentKey.zoneId).toLocalDate(),
                )
            }
        }
        return state.asStateFlow()
    }

    /**
     * Preparatory fast boundary (a conventional margin before Fajr) derived directly
     * from the cached [DayModel] so zone/Ramadan rules stay consistent without recomputing.
     */
    suspend fun imsak(key: DayKey, minutesBeforeFajr: Int = 10): Instant? {
        val model = o.dayModel(key)
        val fajr = model.prayerTimes.fajr.adjusted ?: model.prayerTimes.fajr.raw ?: return null
        return fajr.minusSeconds(minutesBeforeFajr * 60L)
    }

    /** Primary auto-detected regional prayer preset for an ISO-3166 country code, if mapped. */
    fun autoDefaultsForCountry(countryCode: String?): RegionalPrayerDefaults? =
        AutoSettings.forCountry(countryCode)

    /** All regional authority options available for an ISO-3166 country code. */
    fun autoOptionsForCountry(countryCode: String?): List<RegionalPrayerDefaults> =
        AutoSettings.optionsForCountry(countryCode)

    /** Best-effort offline IANA [ZoneId] for a country code + longitude (null if unmapped). */
    fun resolveZoneId(countryCode: String?, longitudeDeg: Double): ZoneId? =
        CountryZoneResolver.resolve(countryCode, longitudeDeg)

    /**
     * The full prayer-row list for one day: five obligatory prayers, sunrise
     * as a boundary event and the voluntary Duha/Tahajjud references, sorted
     * by instant. Served from the cached DayModel's single computation.
     */
    suspend fun occasions(
        key: DayKey,
        categories: Set<PrayerOccasionCategory> = PrayerOccasionCategory.entries.toSet(),
    ): List<PrayerOccurrence> = o.dayModel(key).occasions.filter { it.category in categories }

    /**
     * Current-first "rotation" around [from]: the in-progress prayer plus the
     * next [count] - 1 entries, spanning midnight and honoring [DayKey.zoneId]
     * + Ramadan rules via cached [DayModel]s.
     */
    suspend fun upcoming(key: DayKey, from: Instant, count: Int = 5): List<PrayerEntry> {
        require(count > 0) { "count must be > 0" }
        return navigationSequence(key, from, before = 0, after = count - 1)
    }

    /** Previous/current/next slice around [now] served through cached [DayModel]s. */
    suspend fun navigationSequence(
        key: DayKey,
        now: Instant,
        before: Int = 0,
        after: Int = 1,
    ): List<PrayerEntry> {
        require(before >= 0 && after >= 0) { "before/after must both be >= 0" }
        val civilToday = ZonedDateTime.ofInstant(now, key.zoneId).toLocalDate()
        suspend fun dayEntries(date: LocalDate): List<PrayerEntry> {
            val t = o.dayModel(if (date == key.date) key else key.copy(date = date)).prayerTimes
            return buildList {
                t.fajr.adjusted?.let { add(PrayerEntry(PrayerStatus.Prayer.FAJR, it)) }
                t.sunrise.adjusted?.let { add(PrayerEntry(PrayerStatus.Prayer.SUNRISE, it)) }
                t.dhuhrEnters?.let { add(PrayerEntry(PrayerStatus.Prayer.DHUHR, it)) }
                t.asr.adjusted?.let { add(PrayerEntry(PrayerStatus.Prayer.ASR, it)) }
                t.maghrib.adjusted?.let { add(PrayerEntry(PrayerStatus.Prayer.MAGHRIB, it)) }
                t.isha.adjusted?.let { add(PrayerEntry(PrayerStatus.Prayer.ISHA, it)) }
            }.sortedBy { it.instant }
        }
        val wanted = before + after + 1
        var radius = 1
        var all = emptyList<PrayerEntry>()
        var currentIdx = -1
        while (radius <= 15) {
            all = (-radius..radius).flatMap { off -> dayEntries(civilToday.plusDays(off.toLong())) }
                .sortedBy { it.instant }
            if (all.isEmpty()) return emptyList()
            currentIdx = all.indexOfLast { it.instant <= now }.coerceAtLeast(0)
            val satisfied = (currentIdx >= before || currentIdx == 0) &&
                (all.size - 1 - currentIdx >= after || currentIdx == all.size - 1)
            if (all.size >= wanted && satisfied) break
            radius++
        }
        val startIdx = (currentIdx - before).coerceAtLeast(0)
        val endIdx = (currentIdx + after).coerceAtMost(all.size - 1)
        return if (startIdx <= endIdx) all.subList(startIdx, endIdx + 1) else emptyList()
    }

    /** Next occurrence of one obligatory kind strictly after [after], zone- & Ramadan-aware. */
    suspend fun nextOccurrenceOf(
        key: DayKey,
        kind: PrayerStatus.Prayer,
        after: Instant,
    ): PrayerEntry? = navigationSequence(key, after, before = 0, after = 35)
        .firstOrNull { it.kind == kind }

    /** Tahajjud / Witr window derived from today's and tomorrow's cached [DayModel]. */
    suspend fun tahajjudWindow(key: DayKey): com.khushu.engine.prayer.TahajjudWindow? {
        val today = o.dayModel(key).prayerTimes
        val tomorrow = o.dayModel(key.copy(date = key.date.plusDays(1))).prayerTimes
        val midnight = today.midnight ?: return null
        val baseLastThird = today.lastThirdOfNight ?: return null
        val fajrTomorrow = tomorrow.fajr.adjusted ?: return null
        val adjustedLastThird = baseLastThird.plusSeconds(key.settings.prayerConfig.offsets.tahajjud * 60L)
        return com.khushu.engine.prayer.TahajjudWindow(midnight, adjustedLastThird, fajrTomorrow)
    }

    /** Night divisions (thirds, midpoint) derived from cached [DayModel]s (`zoneId` + Ramadan aware). */
    suspend fun nightDivisions(
        key: DayKey,
        method: com.khushu.engine.prayer.Prayer.NightDivisionMethod =
            com.khushu.engine.prayer.Prayer.NightDivisionMethod.MAGHRIB_TO_FAJR,
    ): com.khushu.engine.prayer.Prayer.NightDivisions? {
        val today = o.dayModel(key).prayerTimes
        val tomorrow = o.dayModel(key.copy(date = key.date.plusDays(1))).prayerTimes
        val start = when (method) {
            com.khushu.engine.prayer.Prayer.NightDivisionMethod.MAGHRIB_TO_FAJR -> today.maghrib.adjusted
            com.khushu.engine.prayer.Prayer.NightDivisionMethod.SUNSET_TO_FAJR -> today.sunset.adjusted
        } ?: return null
        val end = tomorrow.fajr.adjusted ?: return null
        val startMs = start.toEpochMilli()
        val durMs = end.toEpochMilli() - startMs
        if (durMs <= 0) return null
        val tahajjudBase = Instant.ofEpochMilli(startMs + 2 * durMs / 3)
        val tahajjudAdj = tahajjudBase.plusSeconds(key.settings.prayerConfig.offsets.tahajjud * 60L)
        return com.khushu.engine.prayer.Prayer.NightDivisions(
            nightStarts = start,
            firstThirdBegins = Instant.ofEpochMilli(startMs + durMs / 3),
            midpoint = Instant.ofEpochMilli(startMs + durMs / 2),
            lastThirdBegins = tahajjudAdj,
            nightEnds = end,
        )
    }

    /** Times for an inclusive date range — cached per day with `key.zoneId` + Ramadan state. */
    suspend fun timesForRange(
        key: DayKey,
        start: LocalDate,
        endInclusive: LocalDate,
    ): List<com.khushu.engine.prayer.PrayerTimesResult> = buildList {
        var d = start
        while (!d.isAfter(endInclusive)) {
            add(o.dayModel(if (d == key.date) key else key.copy(date = d)).prayerTimes)
            d = d.plusDays(1)
        }
    }

    /** Whole civil month of times with `key.zoneId` + Ramadan awareness. */
    suspend fun month(
        key: DayKey,
        yearMonth: YearMonth,
    ): List<com.khushu.engine.prayer.PrayerTimesResult> =
        timesForRange(key, yearMonth.atDay(1), yearMonth.atEndOfMonth())

    suspend fun nextJumuah(key: DayKey, after: Instant): PrayerJumuah? =
        o.engine.prayer.nextJumuah(key.location, after, key.zoneId, key.settings.prayerConfig)

    /** Ishraq → Dhuhr-entry voluntary window anchored at `sunriseEnd` (`ishraq + offsets.sunrise`) plus `offsets.duha`. */
    suspend fun duha(key: DayKey): ClosedRange<Instant>? {
        val t = o.dayModel(key).prayerTimes
        val offsets = key.settings.prayerConfig.offsets
        val sunriseEnd = t.ishraq?.plusSeconds(offsets.sunrise * 60L) ?: return null
        val candidate = sunriseEnd.plusSeconds(offsets.duha * 60L)
        val start = if (candidate < sunriseEnd) sunriseEnd else candidate
        val end = t.dhuhrEnters ?: return null
        return if (start <= end) start..end else null
    }

    /** Karahat windows computed over the cached zone/Ramadan-aware [DayModel]. */
    suspend fun forbidden(
        key: DayKey,
        lateAfternoonMarginMinutes: Int = 20,
    ): PrayerForbiddenWindows {
        val t = o.dayModel(key).prayerTimes
        val offsets = key.settings.prayerConfig.offsets
        val w1 = if (t.fajr.adjusted != null && t.sunrise.adjusted != null && t.fajr.adjusted!! < t.sunrise.adjusted!!) {
            t.fajr.adjusted!!..t.sunrise.adjusted!!
        } else null
        val srStart = t.sunrise.adjusted ?: t.sunrise.raw
        val srEnd = t.ishraq?.plusSeconds(offsets.sunrise * 60L)
        val wRise = if (srStart != null && srEnd != null && srStart < srEnd) srStart..srEnd else null
        val zEnd = t.zawaalEnd ?: t.dhuhrEnters
        val w2 = if (zEnd != null && t.zawaalStart != null && t.zawaalStart!! < zEnd) {
            t.zawaalStart!!..zEnd
        } else null
        val w3 = (t.sunset.adjusted ?: t.solarSunset)?.let { sunset ->
            val start = t.preSunsetStart ?: sunset.minusSeconds(lateAfternoonMarginMinutes * 60L)
            if (start < sunset) start..sunset else null
        }
        return PrayerForbiddenWindows(w1, w2, w3, wRise)
    }

    /** Resolved astronomical/forbidden start→end windows and voluntary starts for UI display. */
    suspend fun sunWindows(
        key: DayKey,
        useAstronomicalEphemeris: Boolean,
        lateAfternoonMarginMinutes: Int = 20,
    ): PrayerSunWindows {
        val t = o.dayModel(key).prayerTimes
        val offsets = key.settings.prayerConfig.offsets
        fun Instant?.shift(min: Int): Instant? = this?.plusSeconds(min * 60L)

        val phases = if (useAstronomicalEphemeris) {
            o.astronomy.sun.phases(key.location, key.date, key.zoneId)
        } else null

        val sunriseBase = if (useAstronomicalEphemeris) {
            phases?.sunrise.shift(offsets.sunrise) ?: t.sunrise.adjusted ?: t.sunrise.raw
        } else {
            t.sunrise.adjusted ?: t.sunrise.raw
        }
        val ishraqBaseRaw = if (useAstronomicalEphemeris) {
            o.engine.astronomy.sun.altitudeCrossing(key.location, key.date, key.zoneId, 4.5, rising = true)
                ?: t.ishraq
        } else {
            t.ishraq
        }
        val sunriseEnd = ishraqBaseRaw.shift(offsets.sunrise)
        val sunriseWindow = if (sunriseBase != null && sunriseEnd != null && sunriseBase < sunriseEnd) {
            SunWindow(sunriseBase, sunriseEnd)
        } else null

        val solarNoon = if (useAstronomicalEphemeris) {
            phases?.solarNoon.shift(offsets.zawaal)
        } else {
            t.zawaalEnd ?: t.dhuhr.raw.shift(offsets.zawaal)
        }
        val zawaalStart = if (useAstronomicalEphemeris) {
            phases?.solarNoon?.minusSeconds(5 * 60L).shift(offsets.zawaal) ?: t.zawaalStart
        } else {
            t.zawaalStart
        }
        val zawaalEnd = solarNoon ?: t.dhuhrEnters
        val zawaalWindow = if (zawaalStart != null && zawaalEnd != null && zawaalStart < zawaalEnd) {
            SunWindow(zawaalStart, zawaalEnd)
        } else null

        val sunset = if (useAstronomicalEphemeris) {
            phases?.sunset.shift(offsets.sunset) ?: t.sunset.adjusted ?: t.solarSunset
        } else {
            t.sunset.adjusted ?: t.solarSunset
        }
        val preSunsetRaw = if (useAstronomicalEphemeris) {
            o.engine.astronomy.sun.altitudeCrossing(key.location, key.date, key.zoneId, 4.5, rising = false)
                .shift(offsets.preSunset)
                ?: sunset?.minusSeconds(lateAfternoonMarginMinutes * 60L).shift(offsets.preSunset)
        } else {
            t.preSunsetStart
                ?: sunset?.minusSeconds(lateAfternoonMarginMinutes * 60L).shift(offsets.preSunset)
        }
        val preSunsetWindow = if (preSunsetRaw != null && sunset != null && preSunsetRaw < sunset) {
            SunWindow(preSunsetRaw, sunset)
        } else null

        val duhaStart = sunriseEnd?.let { end ->
            val candidate = end.plusSeconds(offsets.duha * 60L)
            if (candidate < end) end else candidate
        }
        val tahajjudStart = t.lastThirdOfNight.shift(offsets.tahajjud)

        return PrayerSunWindows(
            sunrise = sunriseBase,
            ishraq = sunriseEnd,
            sunriseForbidden = sunriseWindow,
            solarNoon = solarNoon,
            zawaalForbidden = zawaalWindow,
            preSunsetStart = preSunsetRaw,
            sunset = sunset,
            preSunsetForbidden = preSunsetWindow,
            duhaStart = duhaStart,
            tahajjudStart = tahajjudStart,
        )
    }

    /** Imsak/fast-start/fast-end composite derived from the cached [DayModel]. */
    suspend fun fastingFacts(
        key: DayKey,
        imsakMinutesBeforeFajr: Int = 10,
    ): PrayerFastingFacts {
        val t = o.dayModel(key).prayerTimes
        return PrayerFastingFacts(
            imsak = imsak(key, imsakMinutesBeforeFajr),
            fastStart = t.fajr.adjusted,
            fastEnd = t.maghrib.adjusted,
        )
    }

    suspend fun fastingFactsForMonth(
        key: DayKey,
        yearMonth: YearMonth,
        imsakMinutesBeforeFajr: Int = 10,
    ): List<PrayerFastingFacts> {
        val days = month(key, yearMonth)
        return days.map { t ->
            val fajr = t.fajr.adjusted ?: t.fajr.raw
            PrayerFastingFacts(
                imsak = fajr?.minusSeconds(imsakMinutesBeforeFajr * 60L),
                fastStart = t.fajr.adjusted,
                fastEnd = t.maghrib.adjusted,
            )
        }
    }

    suspend fun travelFacts(
        key: DayKey,
        travelledDistanceKm: com.khushu.engine.core.units.Kilometers,
        distanceThresholdKm: Double? = null,
    ): PrayerTravelFacts =
        o.engine.prayer.windows.travelFacts(
            key.location, key.date, travelledDistanceKm, distanceThresholdKm, key.settings.prayerConfig,
        )

    /** Completion streaks over host-owned logs; excused days are excluded. */
    suspend fun streak(
        records: List<PrayerLogRecord>,
        excusedRanges: List<ClosedRange<LocalDate>> = emptyList(),
        config: com.khushu.engine.prayer.PrayerConfiguration =
            com.khushu.engine.prayer.PrayerConfiguration(),
    ): PrayerStreakStats = o.engine.prayer.stats.streak(records, excusedRanges, config)

    /**
     * Upcoming prayer-entry instants — the pure "when" data for the host's
     * alarm scheduler (orch computes times; the host fires notifications).
     * Reads today's DayModel plus tomorrow's when the schedule crosses
     * midnight. Sorted ascending, first [count] entries at/after [from].
     */
    suspend fun alarmSchedule(
        key: DayKey,
        from: Instant,
        count: Int,
        /** User-configured pre-prayer lead; subtracted from each anchor. */
        leadMinutes: Int = 0,
        /** Adjusted anchors (per-prayer offsets honoured) by default. */
        useAdjusted: Boolean = true,
    ): List<AlarmInstant> {
        require(count in 1..20) { "count must be 1..20" }
        val lead = Duration.ofMinutes(leadMinutes.coerceIn(0, 120).toLong())
        val out = mutableListOf<AlarmInstant>()
        var date = key.date
        var scanned = 0
        while (out.size < count) {
            // v1.4.2: polar day/night yields all-null raw times — the old loop
            // advanced dates forever. 400 days bounds any real schedule.
            check(++scanned <= 400) {
                "alarmSchedule: no computable prayer times within 400 days of ${key.date} " +
                    "at ${key.location} (polar day/night?)"
            }
            val times = o.dayModel(
                if (date == key.date) key else key.copy(date = date),
            ).prayerTimes
            for (kind in PrayerOrder) {
                val timing = times[kind]
                val anchor = (if (useAdjusted) (timing.adjusted ?: timing.raw) else timing.raw)
                    ?: continue
                val trigger = anchor.minus(lead)
                if (!trigger.isBefore(from)) out += AlarmInstant(trigger, kind, date)
            }
            date = date.plusDays(1)
        }
        return out.sortedBy { it.instant }.take(count)
    }

    /**
     * Every schedulable occasion (fard, sunrise and voluntary) with the
     * user's pre-prayer lead already applied. Hosts only decide HOW to place
     * the alarm — no horizon or Instant arithmetic on their side.
     */
    suspend fun occasionAlarms(
        key: DayKey,
        from: Instant,
        count: Int,
        leadMinutes: Int = 0,
    ): List<OccasionAlarm> {
        require(count in 1..40) { "count must be 1..40" }
        val lead = Duration.ofMinutes(leadMinutes.coerceIn(0, 120).toLong())
        val out = mutableListOf<OccasionAlarm>()
        var date = key.date
        var scanned = 0
        while (out.size < count) {
            check(++scanned <= 400) {
                "occasionAlarms: no computable occasions within 400 days of ${key.date}"
            }
            val dayKey = if (date == key.date) key else key.copy(date = date)
            for (o in o.dayModel(dayKey).occasions) {
                val instant = o.instant ?: continue
                val trigger = instant.minus(lead)
                if (!trigger.isBefore(from)) {
                    out += OccasionAlarm(
                        label = o.label, kind = o.kind, instant = trigger,
                        date = date, category = o.category,
                    )
                }
            }
            date = date.plusDays(1)
        }
        return out.sortedBy { it.instant }.take(count)
    }

    // ── status derivation (pure, over cached times) ───────────────────────

    /**
     * Status derives from the SAME adjusted instants the day list and occasions
     * expose. Previously it used raw times, so a per-prayer offset made the
     * current/next/countdown disagree with the visible rows. Raw is kept only
     * as a polar/no-adjustment fallback.
     */
    private suspend fun deriveStatus(key: DayKey, now: Instant): PrayerStatus {
        val civilDate = java.time.ZonedDateTime.ofInstant(now, key.zoneId).toLocalDate()
        val civilModel = o.dayModel(key.copy(date = civilDate))
        val fajr = civilModel.prayerTimes.fajr.preferred()
        val tomorrowFajr = o.dayModel(key.copy(date = civilDate.plusDays(1)))
            .prayerTimes.fajr.preferred()
        // Chain-extension: now beyond tomorrow's Fajr (post-Isha), or before
        // today's Fajr (yesterday's Isha tail) — serve the neighbour's chain.
        return when {
            tomorrowFajr != null && now.isAfter(tomorrowFajr) -> {
                val next = o.dayModel(key.copy(date = civilDate.plusDays(1)))
                val dayAfterFajr = o.dayModel(key.copy(date = civilDate.plusDays(2)))
                    .prayerTimes.fajr.preferred()
                derive(entriesOf(next, dayAfterFajr), now)
            }
            fajr != null && now.isBefore(fajr) -> {
                val prev = o.dayModel(key.copy(date = civilDate.minusDays(1)))
                derive(entriesOf(prev, fajr), now)
            }
            else -> derive(entriesOf(civilModel, tomorrowFajr), now)
        }
    }

    private fun com.khushu.engine.prayer.PrayerTiming.preferred(): Instant? =
        adjusted ?: raw

    private fun entriesOf(
        model: DayModel,
        nextFajr: Instant?,
    ): List<Pair<PrayerStatus.Prayer, Instant>> = buildList {
        val t = model.prayerTimes
        t.fajr.preferred()?.let { add(PrayerStatus.Prayer.FAJR to it) }
        t.sunrise.preferred()?.let { add(PrayerStatus.Prayer.SUNRISE to it) }
        t.dhuhr.preferred()?.let { add(PrayerStatus.Prayer.DHUHR to it) }
        t.asr.preferred()?.let { add(PrayerStatus.Prayer.ASR to it) }
        t.maghrib.preferred()?.let { add(PrayerStatus.Prayer.MAGHRIB to it) }
        t.isha.preferred()?.let { add(PrayerStatus.Prayer.ISHA to it) }
        nextFajr?.let { add(PrayerStatus.Prayer.FAJR to it) }
    }.sortedBy { it.second }

    private fun derive(
        entries: List<Pair<PrayerStatus.Prayer, Instant>>,
        now: Instant,
    ): PrayerStatus {
        val nextIdx = entries.indexOfFirst { it.second > now }
        val next = entries.getOrNull(nextIdx)
        val prev = if (nextIdx > 0) entries[nextIdx - 1] else null

        return PrayerStatus(
            current = prev?.first,
            next = next?.first,
            currentStart = prev?.second,
            nextStart = next?.second,
            now = now,
        )
    }

    companion object {
        private val PrayerOrder = listOf(
            PrayerStatus.Prayer.FAJR,
            PrayerStatus.Prayer.SUNRISE,
            PrayerStatus.Prayer.DHUHR,
            PrayerStatus.Prayer.ASR,
            PrayerStatus.Prayer.MAGHRIB,
            PrayerStatus.Prayer.ISHA,
        )

        private operator fun com.khushu.engine.prayer.PrayerTimesResult.get(
            kind: PrayerStatus.Prayer,
        ) = when (kind) {
            PrayerStatus.Prayer.FAJR -> fajr
            PrayerStatus.Prayer.SUNRISE -> sunrise
            PrayerStatus.Prayer.DHUHR -> dhuhr
            PrayerStatus.Prayer.ASR -> asr
            PrayerStatus.Prayer.MAGHRIB -> maghrib
            PrayerStatus.Prayer.ISHA -> isha
        }
    }
}

/** A start→end window for sun/forbidden time boundaries with exact duration in minutes. */
data class SunWindow(
    val start: Instant,
    val end: Instant,
) {
    val durationMinutes: Int
        get() = Duration.between(start, end).toMinutes().toInt().coerceAtLeast(0)
}

/** Resolved astronomical & forbidden windows (honoring active calculation engine/ephemeris + offsets). */
data class PrayerSunWindows(
    val sunrise: Instant?,
    val ishraq: Instant?,
    val sunriseForbidden: SunWindow?,
    val solarNoon: Instant?,
    val zawaalForbidden: SunWindow?,
    val preSunsetStart: Instant?,
    val sunset: Instant?,
    val preSunsetForbidden: SunWindow?,
    val duhaStart: Instant?,
    val tahajjudStart: Instant?,
)

/** Home-screen snapshot: the day's prayer times + current status + next boundary. */
data class PrayerDayOverview(
    val key: DayKey,
    val date: LocalDate,
    val zoneId: ZoneId,
    val times: com.khushu.engine.prayer.PrayerTimesResult,
    val status: PrayerStatus,
    val nextBoundary: Instant?,
)

/** One schedulable occasion with pre-prayer lead applied by the orchestrator. */
data class OccasionAlarm(
    val label: String,
    val kind: PrayerStatus.Prayer?,
    val instant: Instant,
    val date: LocalDate,
    val category: PrayerOccasionCategory,
)

/** One schedulable prayer entry — the pure "when" for host alarm scheduling. */
data class AlarmInstant(
    val instant: Instant,
    val prayer: PrayerStatus.Prayer,
    /** Civil date the prayer belongs to (disambiguates the post-midnight isha). */
    val date: LocalDate,
)
