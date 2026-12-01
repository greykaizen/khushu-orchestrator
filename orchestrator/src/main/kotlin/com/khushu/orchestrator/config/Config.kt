package com.khushu.orchestrator.config
/**
 * Host-facing re-exports of the engine's parameter/configuration types —
 * zero-cost typealiases so host settings code never imports
 * `com.khushu.engine.*` directly (the consumption contract: orchestrator is
 * the only surface). These are inert data carriers — constructing them never
 * computes anything.
 */

// ── prayer configuration ───────────────────────────────────────────────────
typealias PrayerConfiguration = com.khushu.engine.prayer.PrayerConfiguration
typealias PrayerOffsets = com.khushu.engine.prayer.PrayerOffsets
typealias Madhab = com.khushu.engine.prayer.Madhab
typealias Convention = com.khushu.engine.prayer.Convention
typealias HighLatitudeRule = com.khushu.engine.prayer.HighLatitudeRule
typealias RoundingPolicy = com.khushu.engine.prayer.RoundingPolicy
typealias Shafaq = com.khushu.engine.prayer.Shafaq
typealias CalculationAlgorithm = com.khushu.engine.prayer.CalculationAlgorithm
typealias AutoSettings = com.khushu.engine.prayer.AutoSettings
typealias RegionalPrayerDefaults = com.khushu.engine.prayer.RegionalPrayerDefaults

// ── calendar configuration ─────────────────────────────────────────────────
typealias CalendarConfiguration = com.khushu.engine.calendar.CalendarConfiguration
typealias CalendarSystem = com.khushu.engine.calendar.CalendarSystem
typealias CalendarParams = com.khushu.engine.calendar.CalendarParams
typealias CivilCalendarType = com.khushu.engine.calendar.CivilCalendarType
typealias CountryHijriDataset = com.khushu.engine.calendar.CountryHijriDataset
typealias CountryHijriTable = com.khushu.engine.calendar.CountryHijriTable
typealias SightingConfirmationFlags = com.khushu.engine.calendar.SightingConfirmationFlags
typealias ResolvedHijriDate = com.khushu.engine.calendar.ResolvedHijriDate
typealias FastRule = com.khushu.engine.calendar.FastRule
typealias MonthBoundaries = com.khushu.engine.calendar.MonthBoundaries
typealias LunarDayFact = com.khushu.engine.calendar.LunarCalendarView.LunarDayFact
typealias AutoCalendarSettings = com.khushu.engine.calendar.AutoCalendarSettings
typealias Islamic16Chronology = com.khushu.engine.calendar.Islamic16Chronology
typealias CountryHijriTables = com.khushu.engine.calendar.CountryHijriTables

// NOTE: Kotlin cannot dereference nested classes through a typealias
// (`Alias.Nested` is unsupported by design — verified 2.3.21/2.4.10), so the
// sealed DateLine variants and CalendarConfiguration.Side are re-exported as
// their own top-level aliases.
typealias DateLine = com.khushu.engine.calendar.DateLine
typealias DateLineHijri = com.khushu.engine.calendar.DateLine.Hijri
typealias DateLineGregorian = com.khushu.engine.calendar.DateLine.Gregorian
typealias DateLineRegional = com.khushu.engine.calendar.DateLine.Regional
typealias CalendarSide = com.khushu.engine.calendar.CalendarConfiguration.Side
typealias HijriDate = com.khushu.engine.calendar.HijriDate

// ── prayer list ─────────────────────────────────────────────────────────────
// Nested engine classes each need their OWN top-level alias — Kotlin cannot
// dereference a nested class through a typealias (see the note above).
typealias PrayerTimesResult = com.khushu.engine.prayer.PrayerTimesResult
typealias PrayerStatus = com.khushu.engine.prayer.PrayerStatus
typealias PrayerKind = com.khushu.engine.prayer.PrayerStatus.Prayer
typealias PrayerEntry = com.khushu.engine.prayer.Prayer.Entry
typealias PrayerOccurrence = com.khushu.engine.prayer.Prayer.Occurrence
typealias PrayerOccasionCategory = com.khushu.engine.prayer.Prayer.OccasionCategory
typealias PrayerNightDivisions = com.khushu.engine.prayer.Prayer.NightDivisions
typealias TahajjudWindow = com.khushu.engine.prayer.TahajjudWindow
typealias PrayerJumuah = com.khushu.engine.prayer.Prayer.Jumuah
typealias PrayerForbiddenWindows = com.khushu.engine.prayer.Prayer.ForbiddenWindows
typealias PrayerFastingFacts = com.khushu.engine.prayer.Prayer.FastingFacts
typealias PrayerTravelFacts = com.khushu.engine.prayer.Prayer.TravelFacts
typealias PrayerStreakStats = com.khushu.engine.prayer.Prayer.StreakStats
typealias PrayerLogRecord = com.khushu.engine.prayer.Prayer.PrayerLogRecord
typealias DualDate = com.khushu.engine.calendar.DualDate
typealias DualDates = com.khushu.engine.calendar.DualDates
typealias RegionalDate = com.khushu.engine.calendar.RegionalDate
typealias RegionalCalendars = com.khushu.engine.calendar.RegionalCalendars

// ── geo ────────────────────────────────────────────────────────────────────
typealias Location = com.khushu.engine.core.geo.Location
typealias Latitude = com.khushu.engine.core.geo.Latitude
typealias Longitude = com.khushu.engine.core.geo.Longitude
typealias AltitudeMeters = com.khushu.engine.core.geo.AltitudeMeters

// ── dimensional units ──────────────────────────────────────────────────────
typealias Degrees = com.khushu.engine.core.units.Degrees
typealias Kilometers = com.khushu.engine.core.units.Kilometers

// ── qibla results ──────────────────────────────────────────────────────────
typealias QiblaBearing = com.khushu.engine.qibla.QiblaBearing
typealias BearingAndDistance = com.khushu.engine.qibla.BearingAndDistance
typealias SunQiblaRelation = com.khushu.engine.qibla.SunQiblaRelation

// ── astronomy (solar/lunar positions, tracks, day events) ──────────────────
typealias SolarPosition = com.khushu.engine.astronomy.SolarPosition
typealias LunarPosition = com.khushu.engine.astronomy.LunarPosition
typealias MoonState = com.khushu.engine.astronomy.MoonState
typealias MoonLibration = com.khushu.engine.astronomy.MoonLibration
typealias MoonDistanceExtreme = com.khushu.engine.astronomy.MoonDistanceExtreme
typealias SunShadow = com.khushu.engine.astronomy.SunShadow
typealias RiseSet = com.khushu.engine.astronomy.RiseSet
typealias EclipseKind = com.khushu.engine.astronomy.EclipseKind
typealias GlobalSolarEclipse = com.khushu.engine.astronomy.GlobalSolarEclipse
typealias LunarEclipse = com.khushu.engine.astronomy.LunarEclipse
typealias EclipseContactKind = com.khushu.engine.astronomy.EclipseContactKind
typealias EclipseContact = com.khushu.engine.astronomy.EclipseContact
typealias LocalSolarEclipse = com.khushu.engine.astronomy.LocalSolarEclipse
typealias LunarEclipseDetails = com.khushu.engine.astronomy.LunarEclipseDetails
typealias SolarEvent = com.khushu.engine.astronomy.SolarEvent
typealias SolarEventType = com.khushu.engine.astronomy.SolarEventType
typealias SolarEvents = com.khushu.engine.astronomy.SolarEvents
typealias SolarDayPhases = com.khushu.engine.astronomy.SolarDayPhases
typealias SolarDayTrack = com.khushu.engine.astronomy.SolarDayTrack
typealias SunTrack = com.khushu.engine.astronomy.SunTrack
typealias CelestialPathPoint = com.khushu.engine.astronomy.CelestialPathPoint
typealias DayMoon = com.khushu.engine.astronomy.DayMoon
typealias MonthlyMoonTrack = com.khushu.engine.astronomy.MonthlyMoonTrack
typealias AltitudeConventions = com.khushu.engine.astronomy.AltitudeConventions
typealias Seasons = com.khushu.engine.astronomy.Seasons
typealias UpcomingMoonPhase = com.khushu.engine.astronomy.UpcomingMoonPhase
typealias YallopGrade = com.khushu.engine.astronomy.YallopGrade
typealias OdehZone = com.khushu.engine.astronomy.OdehZone
typealias SightingVerdict = com.khushu.engine.astronomy.SightingVerdict
typealias HilalReport = com.khushu.engine.astronomy.HilalReport
typealias HilalForecastDay = com.khushu.engine.astronomy.HilalForecastDay

// ── qada (excused-range) configuration + results ───────────────────────────
// Qada's types are nested inside `object Qada`; Kotlin cannot dereference a
// nested class through a typealias, so each gets its own top-level alias.
typealias QadaSchool = com.khushu.engine.prayer.Qada.QadaSchool
typealias BoundaryPairing = com.khushu.engine.prayer.Qada.BoundaryPairing
typealias QadaConfig = com.khushu.engine.prayer.Qada.QadaConfig
typealias FiqhPeriod = com.khushu.engine.prayer.Qada.FiqhPeriod
typealias FiqhPeriodType = com.khushu.engine.prayer.Qada.FiqhPeriodType
typealias PrayerInstance = com.khushu.engine.prayer.Qada.PrayerInstance
typealias BoundaryRuling = com.khushu.engine.prayer.Qada.BoundaryRuling
typealias QadaReport = com.khushu.engine.prayer.Qada.QadaReport
typealias DaySchedule = com.khushu.engine.prayer.Qada.DaySchedule

// ── observance (bookmarks + reading stats) ─────────────────────────────────
// The host persists bookmarks/sessions; these are the inert data carriers the
// `orch.observance` namespace computes over. Host code imports them from here,
// never from com.khushu.engine.* (AGENTS #11: orchestrator is the only surface).
typealias Bookmark = com.khushu.engine.observance.Bookmark
typealias BookmarkDomain = com.khushu.engine.observance.BookmarkDomain
typealias BookmarkViews = com.khushu.engine.observance.BookmarkViews
typealias ReadingSession = com.khushu.engine.observance.ReadingSession
typealias ReadingDomain = com.khushu.engine.observance.ReadingDomain
typealias ReadingTarget = com.khushu.engine.observance.ReadingTarget
typealias ReadStats = com.khushu.engine.observance.ReadStats
typealias DomainReadStats = com.khushu.engine.observance.DomainReadStats
typealias ReadingHistory = com.khushu.engine.observance.ReadingHistory
typealias HistoryWindow = com.khushu.engine.observance.HistoryWindow
typealias KhatmFacts = com.khushu.engine.observance.KhatmFacts
typealias AyahRange = com.khushu.engine.observance.AyahRange
typealias JuzRange = com.khushu.engine.observance.JuzRange
