package com.khushu.orchestrator

import com.khushu.data.store.JdbcSqlStore
import com.khushu.data.store.SqlStoreResolver
import com.khushu.data.transport.LocalFetcher
import com.khushu.engine.calendar.CalendarConfiguration
import com.khushu.engine.calendar.CalendarSystem
import com.khushu.engine.calendar.CivilCalendarType
import com.khushu.engine.core.geo.Location
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import okio.Path.Companion.toPath
import org.junit.jupiter.api.Test
import java.io.File
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class CalendarOverhaulOrchestratorTest {

    private fun contentDb(): File {
        val repoRoot = generateSequence(File(System.getProperty("user.dir")).absoluteFile) { it.parentFile }
            .firstOrNull { File(it, "khushu-data-api/data/packs/content.db").exists() }
            ?: error("khushu-data-api/data/packs/content.db not found")
        return File(repoRoot, "khushu-data-api/data/packs/content.db")
    }

    private fun archiveRoot(): File {
        return generateSequence(File(System.getProperty("user.dir")).absoluteFile) { it.parentFile }
            .firstOrNull { File(it, "khushu-data-api/archive/assets/dua_dhikr/dua_data.json").exists() }
            ?.let { File(it, "khushu-data-api/archive") }
            ?: error("khushu-data-api/archive not found")
    }

    @Test
    fun dayModelExposesHijriAndInvalidationGuardsStaleBuilds() = runTest {
        val cache = DayModelCache(capacity = 16)
        val loc = Location.of(51.5074, -0.1278)
        val zone = ZoneId.of("Europe/London")
        val key = DayKey(loc, LocalDate.of(2026, 3, 15), zone, DaySettings())

        val o = KhushuOrchestrator(fetcher = LocalFetcher(archiveRoot().absolutePath.toPath()))
        val model = o.dayModel(key)
        assertNotNull(model.hijri)
        assertEquals(9, model.hijri!!.month) // 2026-03-15 is in Ramadan 1447

        // Race test: invalidate(key) during an in-flight build prevents stale write-back.
        val calls = AtomicInteger(0)
        val firstBuildStarted = kotlinx.coroutines.CompletableDeferred<Unit>()
        val proceedFirstBuild = kotlinx.coroutines.CompletableDeferred<Unit>()
        val firstBuild = async {
            cache.get(key) {
                calls.incrementAndGet()
                firstBuildStarted.complete(Unit)
                proceedFirstBuild.await()
                model
            }
        }
        firstBuildStarted.await()
        cache.invalidate(key)
        proceedFirstBuild.complete(Unit)
        firstBuild.await()

        // Cache must remain empty so a subsequent caller computes fresh after invalidation.
        cache.get(key) {
            calls.incrementAndGet()
            model
        }
        assertEquals(2, calls.get(), "invalidated in-flight build must not linger in cache")
    }

    @Test
    fun islamicEventsRecoversAfterNullResolverDuringBootAndServesContentPackSql() = runTest {
        var ready = false
        val store = JdbcSqlStore(contentDb())
        val resolver = SqlStoreResolver { id ->
            if (ready && id == "content") store else null
        }
        try {
            val orch = KhushuOrchestrator(
                fetcher = LocalFetcher(archiveRoot().absolutePath.toPath()),
                resolver = resolver,
            )
            // Boot race: content pack isn't registered yet -> falls back to JSON (19 core events).
            val early = orch.content.islamicEvents()
            assertEquals(19, early.size)

            // Pack finishes initializing -> next call must switch to SQL (>= 50 events + localizations)!
            ready = true
            val sqlAll = orch.content.islamicEvents()
            assertTrue(sqlAll.size >= 50, "expected full curated SQL events after pack ready, got ${sqlAll.size}")

            val cfgPk = CalendarConfiguration(
                primary = CalendarConfiguration.Side.GREGORIAN,
                secondary = CalendarConfiguration.Side.HIJRI,
                system = CalendarSystem.COUNTRY_SIGHTED,
                countryCode = "pk",
            )
            val eidInPk = orch.calendar.convertHijriToGregorian(1447, 10, 1, cfgPk)
            assertEquals(LocalDate.of(2026, 3, 21), eidInPk)

            val monthNamesAr = orch.calendar.localizedMonthNames("ar")
            assertEquals(12, monthNamesAr.size)
            assertEquals("رَمَضان", monthNamesAr[8])

            val grid1 = orch.calendar.monthGrid(
                YearMonth.of(2026, 3),
                Location.of(31.5204, 74.3587),
                ZoneId.of("Asia/Karachi"),
                cfgPk,
            )
            val grid2 = orch.calendar.monthGrid(
                YearMonth.of(2026, 3),
                Location.of(31.5204, 74.3587),
                ZoneId.of("Asia/Karachi"),
                cfgPk,
            )
            assertSame(grid1, grid2, "repeated monthGrid call must hit LRU cache")
            assertTrue(grid1.days.any { day -> day.displayEvents.any { it.id == "eid_al_fitr" } })

            // Search and upcoming work across core + Seerah + scholars packs
            val seerahHits = orch.calendar.searchEvents("Badr", enabledPackIds = setOf("seerah-historical"))
            assertTrue(seerahHits.any { it.id == "seerah_badr" })
            val scholarHits = orch.calendar.searchEvents("Bukhari", enabledPackIds = setOf("scholars-imams"))
            assertTrue(scholarHits.any { it.id == "imam_bukhari_passing" })

            // Primary-calendar month spans: Hijri primary, Persian primary, Coptic 13-month primary
            val hijriPrimaryCfg = cfgPk.copy(
                primary = CalendarConfiguration.Side.HIJRI,
                secondary = CalendarConfiguration.Side.GREGORIAN,
            )
            val ramadan1447 = orch.calendar.primaryMonthSpan(1447, 9, hijriPrimaryCfg, "en")
            assertEquals("Ramadan", ramadan1447.primaryMonthName)
            assertEquals("Ramadan 1447 AH", ramadan1447.primaryTitleWithYear)
            assertEquals(orch.calendar.convertHijriToGregorian(1447, 9, 1, cfgPk), ramadan1447.startDate)
            assertEquals(orch.calendar.convertHijriToGregorian(1447, 10, 1, cfgPk).minusDays(1), ramadan1447.endDate)
            assertTrue(ramadan1447.secondaryMonthNames.size in 1..2)

            val persianCfg = CalendarConfiguration(
                primary = CalendarConfiguration.Side.GREGORIAN,
                secondary = CalendarConfiguration.Side.HIJRI,
                civilCalendar = CivilCalendarType.PERSIAN,
            )
            val farvardin1405 = orch.calendar.primaryMonthSpan(1405, 1, persianCfg, "en")
            assertEquals("Farvardin", farvardin1405.primaryMonthName)
            assertEquals(LocalDate.of(2026, 3, 21), farvardin1405.startDate)
            assertEquals(31, java.time.temporal.ChronoUnit.DAYS.between(farvardin1405.startDate, farvardin1405.endDate).toInt() + 1)

            val copticCfg = persianCfg.copy(civilCalendar = CivilCalendarType.COPTIC)
            val coptic13 = orch.calendar.primaryMonthSpan(1742, 13, copticCfg, "en")
            assertEquals(13, coptic13.monthsInYear)
            assertEquals("Pi Kogi Enavot", coptic13.primaryMonthName)
        } finally {
            store.close()
        }
    }
}
