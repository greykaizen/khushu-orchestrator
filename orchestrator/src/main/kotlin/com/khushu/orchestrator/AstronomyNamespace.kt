package com.khushu.orchestrator

import com.khushu.orchestrator.config.AltitudeConventions
import com.khushu.orchestrator.config.HilalForecastDay
import com.khushu.orchestrator.config.GlobalSolarEclipse
import com.khushu.orchestrator.config.HilalReport
import com.khushu.orchestrator.config.LocalSolarEclipse
import com.khushu.orchestrator.config.LunarEclipse
import com.khushu.orchestrator.config.LunarEclipseDetails
import com.khushu.orchestrator.config.LunarPosition
import com.khushu.orchestrator.config.Location
import com.khushu.orchestrator.config.MonthlyMoonTrack
import com.khushu.orchestrator.config.MoonDistanceExtreme
import com.khushu.orchestrator.config.MoonLibration
import com.khushu.orchestrator.config.MoonState
import com.khushu.orchestrator.config.RiseSet
import com.khushu.orchestrator.config.Seasons
import com.khushu.orchestrator.config.SolarDayPhases
import com.khushu.orchestrator.config.SolarDayTrack
import com.khushu.orchestrator.config.SolarEvents
import com.khushu.orchestrator.config.SolarPosition
import com.khushu.orchestrator.config.SunShadow
import com.khushu.orchestrator.config.SunTrack
import com.khushu.orchestrator.config.UpcomingMoonPhase
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId

/**
 * Astronomy composites — thin read-only delegation over the engine's
 * `AstronomyApi`. Pure computation over explicit arguments: the host passes
 * its stored [Location], the civil [LocalDate]/[ZoneId] and an [Instant];
 * nothing here owns a Clock or caches.
 *
 * This is the only route host code has to ephemeris facts (AGENTS #11): the
 * engine's capability tree is `internal` through [KhushuOrchestrator.engine].
 * AR/sky-path rendering stays in the host — the engine supplies physics.
 */
class AstronomyNamespace internal constructor(private val o: KhushuOrchestrator) {

    val sun = SunNamespace(o)
    val moon = MoonNamespace(o)
    val eclipse = EclipseNamespace(o)
    val hilal = HilalNamespace(o)

    /** Equinoxes and solstices for a civil [year]. */
    fun seasons(year: Int): Seasons = o.engine.astronomy.seasons(year)

    class SunNamespace internal constructor(private val o: KhushuOrchestrator) {

        /** Topocentric solar position at one [instant] (azimuth/altitude in degrees). */
        fun position(location: Location, instant: Instant): SolarPosition =
            o.engine.astronomy.sun.position(location, instant)

        /** Sunrise/sunset for a civil date; nulls mean the event never happens that day (polar). */
        fun riseSet(location: Location, date: LocalDate, zoneId: ZoneId): RiseSet =
            o.engine.astronomy.sun.riseSet(location, date, zoneId)

        /** Daylight length; null on polar days with no rise/set pair. */
        fun dayLength(location: Location, date: LocalDate, zoneId: ZoneId): Duration? =
            o.engine.astronomy.sun.dayLength(location, date, zoneId)

        /** Night length (sunset → next sunrise); null on polar days. */
        fun nightLength(location: Location, date: LocalDate, zoneId: ZoneId): Duration? =
            o.engine.astronomy.sun.nightLength(location, date, zoneId)

        /**
         * Canonical solar day schedule — twilight tiers, blue/golden hour
         * anchors, sunrise, solar noon, sunset — chronological. These are the
         * instants sky-path markers are placed at.
         */
        fun events(location: Location, date: LocalDate, zoneId: ZoneId): SolarEvents =
            o.engine.astronomy.sun.events(location, date, zoneId)

        /** [events] with the named opt-in conventions (karahah / ishtibak al-nujum). */
        fun events(
            location: Location,
            date: LocalDate,
            zoneId: ZoneId,
            conventions: AltitudeConventions,
        ): SolarEvents = o.engine.astronomy.sun.events(location, date, zoneId, conventions)

        /** Sun position at one canonical event instant (event azimuth/altitude). */
        fun eventPosition(location: Location, event: com.khushu.orchestrator.config.SolarEvent): SolarPosition =
            o.engine.astronomy.sun.eventPosition(location, event)

        /** Shadow ratio/length for a vertical object; null when the Sun is at/below the horizon. */
        fun shadow(location: Location, instant: Instant, objectHeightMeters: Double = 1.0): SunShadow? =
            o.engine.astronomy.sun.shadow(location, instant, objectHeightMeters)

        /** Solar midnight (anti-transit) for the night ending [date]. */
        fun antiTransit(location: Location, date: LocalDate, zoneId: ZoneId): Long =
            o.engine.astronomy.sun.antiTransit(location, date, zoneId)

        /** The full semantic solar day: twilight bands with explicit night ownership. */
        fun phases(location: Location, date: LocalDate, zoneId: ZoneId): SolarDayPhases =
            o.engine.astronomy.sun.phases(location, date, zoneId)

        /** The pinned altitude-threshold table (blue/golden/twilight boundaries). */
        fun conventions(): AltitudeConventions = o.engine.astronomy.sun.conventions()

        /** Per-day rise/set/transit for a whole civil month (one pass). */
        fun track(location: Location, yearMonth: YearMonth, zoneId: ZoneId): List<SolarDayTrack> =
            o.engine.astronomy.sun.track(location, yearMonth, zoneId, includePath = false).days

        /** The same month plus hourly render samples when [includePath] is true. */
        fun track(
            location: Location,
            yearMonth: YearMonth,
            zoneId: ZoneId,
            includePath: Boolean,
        ): SunTrack = o.engine.astronomy.sun.track(location, yearMonth, zoneId, includePath)
    }

    class MoonNamespace internal constructor(private val o: KhushuOrchestrator) {

        /** Topocentric lunar position at one [instant] (azimuth/altitude in degrees). */
        fun position(location: Location, instant: Instant): LunarPosition =
            o.engine.astronomy.moon.position(location, instant)

        /** Phase state: angle, illumination fraction, phase name, bright-limb tilt. */
        fun state(location: Location, instant: Instant): MoonState =
            o.engine.astronomy.moon.state(location, instant)

        /** Moonrise/moonset for a civil date; nulls mean no event that day. */
        fun riseSet(location: Location, date: LocalDate, zoneId: ZoneId): RiseSet =
            o.engine.astronomy.moon.riseSet(location, date, zoneId)

        /**
         * One-pass monthly lunar track: per-day rise/set/transit/phase plus an
         * optional clipped sky path. [pathSamplesPerDay] controls render density.
         */
        fun track(
            location: Location,
            yearMonth: YearMonth,
            zoneId: ZoneId,
            includePath: Boolean = false,
            pathSamplesPerDay: Int = 48,
        ): MonthlyMoonTrack =
            o.engine.astronomy.moon.track(location, yearMonth, zoneId, includePath, pathSamplesPerDay)

        /** Human-readable phase name for a phase angle in degrees. */
        fun phaseName(phaseAngleDeg: Double): String =
            o.engine.astronomy.moon.phaseName(phaseAngleDeg)

        /** Next new moon (0° conjunction) at or after [after]. */
        fun nextNewMoon(after: Instant): UpcomingMoonPhase? =
            o.engine.astronomy.moon.nextNewMoon(after)

        /** Next full moon (180°) at or after [after]. */
        fun nextFullMoon(after: Instant): UpcomingMoonPhase? =
            o.engine.astronomy.moon.nextFullMoon(after)

        /** First occurrence of [targetPhaseDeg] (0/90/180/270) at or after [after]. */
        fun nextPhase(targetPhaseDeg: Double, after: Instant): UpcomingMoonPhase? =
            o.engine.astronomy.moon.nextPhase(targetPhaseDeg, after)

        /** Perigee/apogee distance extremes in [from, to] (≤ 50 years). */
        fun distanceExtremes(from: Instant, to: Instant): List<MoonDistanceExtreme> =
            o.engine.astronomy.moon.distanceExtremes(from, to)

        /** Legacy geocentric entry point; prefer `eclipse.solar.nextGlobal`. */
        fun nextGlobalSolarEclipse(after: Instant): GlobalSolarEclipse? =
            o.engine.astronomy.moon.nextGlobalSolarEclipse(after)

        /** Legacy geocentric entry point; prefer `eclipse.lunar.nextGlobal`. */
        fun nextLunarEclipse(after: Instant): LunarEclipse? =
            o.engine.astronomy.moon.nextLunarEclipse(after)

        /** Geocentric libration angles and apparent size at [instant]. */
        fun libration(instant: Instant): MoonLibration =
            o.engine.astronomy.moon.libration(instant)
    }

    /** Eclipse facts: geocentric search plus local contacts and altitudes. */
    class EclipseNamespace internal constructor(private val o: KhushuOrchestrator) {
        val solar = SolarEclipseNamespace(o)
        val lunar = LunarEclipseNamespace(o)

        class SolarEclipseNamespace internal constructor(private val o: KhushuOrchestrator) {
            /** Next solar eclipse anywhere on Earth, at/after [after]. */
            fun nextGlobal(after: Instant): GlobalSolarEclipse? =
                o.engine.astronomy.eclipse.solar.nextGlobal(after)

            /** Next solar eclipse visible at [location], with contacts + contact altitudes. */
            fun nextLocal(location: Location, after: Instant): LocalSolarEclipse? =
                o.engine.astronomy.eclipse.solar.nextLocal(location, after)
        }

        class LunarEclipseNamespace internal constructor(private val o: KhushuOrchestrator) {
            /** Next lunar eclipse anywhere on Earth, at/after [after]. */
            fun nextGlobal(after: Instant): LunarEclipse? =
                o.engine.astronomy.eclipse.lunar.nextGlobal(after)

            /** Next lunar eclipse with phase contacts and local Moon altitudes. */
            fun nextLocal(location: Location, after: Instant): LunarEclipseDetails? =
                o.engine.astronomy.eclipse.lunar.nextLocal(location, after)
        }
    }

    /** Crescent-sighting (hilal) visibility reports anchored to local sunset. */
    class HilalNamespace internal constructor(private val o: KhushuOrchestrator) {

        /** Crescent visibility report anchored to local sunset on [date], or null on polar days. */
        fun visibility(location: Location, date: LocalDate, zoneId: ZoneId): HilalReport? =
            o.engine.astronomy.hilal.visibility(location, date, zoneId)

        /** Multi-evening sighting forecast starting from [from] for [nights] evenings (1..60). */
        fun forecast(
            location: Location,
            from: LocalDate,
            zoneId: ZoneId,
            nights: Int = 8,
        ): List<HilalForecastDay> = o.engine.astronomy.hilal.forecast(location, from, zoneId, nights)
    }
}
