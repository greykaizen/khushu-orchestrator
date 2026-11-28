package com.khushu.orchestrator

import com.khushu.orchestrator.config.Location
import com.khushu.orchestrator.config.YallopGrade
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class AstronomyHilalNamespaceTest {

    private val makkah = Location.of(21.4225, 39.8262, 300.0)
    private val riyadhZone = ZoneId.of("Asia/Riyadh")

    @Test
    fun moonPhasesAndHilalVisibilityAndForecastWorkThroughOrchestrator() {
        val orch = KhushuOrchestrator(fetcher = null)
        val anchor = Instant.parse("2026-02-17T00:00:00Z")

        val nextNew = orch.astronomy.moon.nextNewMoon(anchor)
        val nextFull = orch.astronomy.moon.nextFullMoon(anchor)
        assertNotNull(nextNew)
        assertNotNull(nextFull)
        assertEquals(0.0, nextNew.targetPhaseDeg)
        assertEquals(180.0, nextFull.targetPhaseDeg)
        assertTrue(nextNew.epochMs >= anchor.toEpochMilli())
        assertTrue(nextFull.epochMs >= anchor.toEpochMilli())

        val forecast = orch.astronomy.hilal.forecast(
            location = makkah,
            from = LocalDate.of(2026, 2, 17),
            zoneId = riyadhZone,
            nights = 5,
        )
        assertEquals(5, forecast.size)
        val validReports = forecast.mapNotNull { it.report }
        assertTrue(validReports.isNotEmpty(), "Expected non-polar crescent forecast in Makkah")

        val sampleDay = forecast.first { it.report != null }
        val singleReport = orch.astronomy.hilal.visibility(makkah, sampleDay.date, riyadhZone)
        assertNotNull(singleReport)
        assertEquals(sampleDay.report!!.yallop, singleReport.yallop)
        assertEquals(sampleDay.report!!.odeh, singleReport.odeh)
        assertTrue(YallopGrade.entries.contains(singleReport.yallop))
    }
}
