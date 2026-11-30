package com.khushu.orchestrator

import com.khushu.engine.core.geo.Location
import com.khushu.engine.prayer.CalculationAlgorithm
import com.khushu.engine.prayer.Convention
import com.khushu.engine.prayer.PrayerConfiguration
import java.time.LocalDate
import java.time.ZoneId
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest

class MultiAlgorithmOrchestratorTest {

    @Test
    fun algorithmsProduceDistinctExpectedOutputsAndRespectRamadan() = runTest {
        val o = KhushuOrchestrator(fetcher = null)
        val makkah = Location.of(21.4225, 39.8262, 277.0)
        val zone = ZoneId.of("Asia/Riyadh")
        // 2026-03-10 falls inside Ramadan 1447 (Hijri month 9).
        val ramadanDate = LocalDate.of(2026, 3, 10)

        val mpRamadan = o.prayer.dayOverview(
            DayKey(
                makkah, ramadanDate, zone,
                DaySettings(
                    prayerConfig = PrayerConfiguration(
                        algorithm = CalculationAlgorithm.MUSLIM_PRO,
                        convention = Convention.UMM_AL_QURA,
                        ramadanIshaDelay = true,
                    ),
                ),
            ),
            ramadanDate.atTime(12, 0).atZone(zone).toInstant(),
        )
        val pt = o.prayer.dayOverview(
            DayKey(
                makkah, ramadanDate, zone,
                DaySettings(
                    prayerConfig = PrayerConfiguration(
                        algorithm = CalculationAlgorithm.PRAYTIMES_ORG,
                        convention = Convention.UMM_AL_QURA,
                    ),
                ),
            ),
            ramadanDate.atTime(12, 0).atZone(zone).toInstant(),
        )
        // Muslim Pro adds +30m in Ramadan (120m vs PrayTimes 90m).
        assertEquals(120L * 60L, mpRamadan.times.isha.adjusted!!.epochSecond - mpRamadan.times.maghrib.adjusted!!.epochSecond)
        assertEquals(90L * 60L, pt.times.isha.adjusted!!.epochSecond - pt.times.maghrib.adjusted!!.epochSecond)
        assertNotEquals(mpRamadan.times.isha.adjusted, pt.times.isha.adjusted)
    }

    @Test
    fun autoDefaultsAndZoneResolutionWorkAcrossRegions() = runTest {
        val o = KhushuOrchestrator(fetcher = null)
        val pk = o.prayer.autoDefaultsForCountry("pk")
        assertNotNull(pk)
        assertEquals(Convention.KARACHI, pk.convention)

        assertEquals(ZoneId.of("Europe/London"), o.prayer.resolveZoneId("GB", -0.12))
        assertEquals(ZoneId.of("America/Los_Angeles"), o.prayer.resolveZoneId("US", -122.4))
        assertEquals(ZoneId.of("America/New_York"), o.prayer.resolveZoneId("US", -74.0))
        assertEquals(ZoneId.of("Asia/Jakarta"), o.prayer.resolveZoneId("ID", 106.8))
    }

    @Test
    fun notificationPlannerSchedulesZawaalAndSunsetWhenEnabled() = runTest {
        val o = KhushuOrchestrator(fetcher = null)
        val zone = ZoneId.of("Asia/Riyadh")
        val date = LocalDate.of(2026, 6, 1)
        val now = date.atTime(0, 10).atZone(zone).toInstant()
        val plan = o.notifications.planWindow(
            NotificationPlanRequest(
                now = now,
                horizonHours = 24,
                location = Location.of(21.4225, 39.8262, 300.0),
                zoneId = zone,
                prayerRules = mapOf(
                    "zawaal" to PrayerAlarmRule("zawaal", enabled = true, atTimeEnabled = true),
                    "sunset" to PrayerAlarmRule("sunset", enabled = true, atTimeEnabled = true),
                ),
            ),
        )
        assertTrue(plan.items.any { it.stableId == "prayer:$date:zawaal" })
        assertTrue(plan.items.any { it.stableId == "prayer:$date:sunset" })
    }

    @Test
    fun upcomingRespectsRamadanAndSunWindowsConvergeSourcesWithOffsets() = runTest {
        val o = KhushuOrchestrator(fetcher = null)
        val makkah = Location.of(21.4225, 39.8262, 277.0)
        val riyadh = ZoneId.of("Asia/Riyadh")
        val ramadanDate = LocalDate.of(2026, 3, 10)
        val cfg = PrayerConfiguration(
            algorithm = CalculationAlgorithm.MUSLIM_PRO,
            convention = Convention.UMM_AL_QURA,
            ramadanIshaDelay = true,
            offsets = com.khushu.engine.prayer.PrayerOffsets(
                sunrise = 2, zawaal = -2, preSunset = 3, duha = 4, tahajjud = -5,
            ),
        )
        val key = DayKey(makkah, ramadanDate, riyadh, DaySettings(prayerConfig = cfg))
        val overview = o.prayer.dayOverview(key, ramadanDate.atTime(12, 0).atZone(riyadh).toInstant())
        val upcoming = o.prayer.upcoming(key, ramadanDate.atTime(12, 0).atZone(riyadh).toInstant(), 5)
        val ishaOverview = overview.times.isha.adjusted!!
        val ishaUpcoming = upcoming.first { it.kind == com.khushu.engine.prayer.PrayerStatus.Prayer.ISHA }.instant
        assertEquals(ishaOverview.epochSecond, ishaUpcoming.epochSecond)

        val engineSun = o.prayer.sunWindows(key, useAstronomicalEphemeris = false)
        val ephemerisSun = o.prayer.sunWindows(key, useAstronomicalEphemeris = true)
        assertNotNull(engineSun.sunriseForbidden)
        assertNotNull(engineSun.zawaalForbidden)
        assertNotNull(engineSun.preSunsetForbidden)
        assertNotNull(ephemerisSun.sunriseForbidden)
        assertNotNull(ephemerisSun.zawaalForbidden)
        assertNotNull(ephemerisSun.preSunsetForbidden)
        assertTrue(engineSun.sunriseForbidden!!.durationMinutes > 10)
        assertEquals(5, engineSun.zawaalForbidden!!.durationMinutes)
        assertTrue(ephemerisSun.preSunsetForbidden!!.durationMinutes > 10)
        assertFalse(engineSun.duhaStart!!.isBefore(engineSun.sunriseForbidden!!.end))
        assertEquals(
            4L * 60L,
            engineSun.duhaStart!!.epochSecond - engineSun.sunriseForbidden!!.end.epochSecond,
        )
    }
}
