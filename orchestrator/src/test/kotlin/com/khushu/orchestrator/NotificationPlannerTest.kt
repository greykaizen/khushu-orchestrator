package com.khushu.orchestrator

import com.khushu.engine.calendar.CalendarConfiguration
import com.khushu.engine.calendar.CalendarParams
import com.khushu.orchestrator.config.Location
import com.khushu.orchestrator.config.YallopGrade
import java.time.DayOfWeek
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest

class NotificationPlannerTest {

    private val makkah = Location.of(21.4225, 39.8262, 300.0)
    private val riyadhZone = ZoneId.of("Asia/Riyadh")

    private fun defaultPrayerRules(
        fajrSound: NotificationSoundKind = NotificationSoundKind.FULL_ADHAN,
        fajrAlarmClock: Boolean = true,
        dhuhrEnabled: Boolean = true,
        prePrayerEnabled: Boolean = true,
    ): Map<String, PrayerAlarmRule> = mapOf(
        "fajr" to PrayerAlarmRule(
            prayerId = "fajr",
            enabled = true,
            atTimeEnabled = true,
            prePrayerEnabled = prePrayerEnabled,
            leadMinutes = 15,
            sound = NotificationSoundSpec(kind = fajrSound),
            alarmClockMode = fajrAlarmClock,
        ),
        "dhuhr" to PrayerAlarmRule(
            prayerId = "dhuhr",
            enabled = dhuhrEnabled,
            atTimeEnabled = true,
            prePrayerEnabled = true,
            leadMinutes = 10,
            sound = NotificationSoundSpec(kind = NotificationSoundKind.SYSTEM_DEFAULT),
        ),
        "asr" to PrayerAlarmRule(prayerId = "asr", enabled = true),
        "maghrib" to PrayerAlarmRule(prayerId = "maghrib", enabled = true, prePrayerEnabled = true, leadMinutes = 10),
        "isha" to PrayerAlarmRule(prayerId = "isha", enabled = true),
    )

    private fun baseRequest(
        now: Instant = LocalDate.of(2026, 2, 20).atTime(0, 30).atZone(riyadhZone).toInstant(),
        horizonHours: Int = 36,
        prayerRules: Map<String, PrayerAlarmRule> = defaultPrayerRules(),
        prayerMode: PrayerModeInput = PrayerModeInput(),
        readingRules: ReadingReminderRules = ReadingReminderRules(),
        calendarRules: CalendarNotificationRules = CalendarNotificationRules(
            newMonthStartEnabled = false,
            endOfMonthEnabled = false,
            eventOnDateEnabled = false,
            moonSightingEnabled = false,
        ),
        quietHours: QuietHoursConfig = QuietHoursConfig(),
        observance: ObservanceSummary = ObservanceSummary(),
        cueProvider: RecommendationCueProvider? = null,
    ) = NotificationPlanRequest(
        now = now,
        horizonHours = horizonHours,
        location = makkah,
        zoneId = riyadhZone,
        calendarConfig = CalendarConfiguration(primary = CalendarConfiguration.Side.HIJRI),
        calendarParams = CalendarParams(),
        prayerRules = prayerRules,
        prayerMode = prayerMode,
        readingRules = readingRules,
        calendarRules = calendarRules,
        quietHours = quietHours,
        observance = observance,
        cueProvider = cueProvider,
    )

    @Test
    fun rollingHorizonEmitsPrePrayerAndAtTimeIndependentlyWithinWindow() = runTest {
        val orch = KhushuOrchestrator(fetcher = null)
        // Start on a Friday morning (2026-02-20 is Friday).
        val now = LocalDate.of(2026, 2, 20).atTime(0, 5).atZone(riyadhZone).toInstant()
        val plan = orch.notifications.planWindow(baseRequest(now = now, horizonHours = 36))

        assertTrue(plan.items.isNotEmpty())
        assertTrue(plan.items.all { !it.triggerAt.isBefore(now) && !it.triggerAt.isAfter(plan.horizonEnd) })
        assertEquals(plan.items.size, plan.items.distinctBy { it.dedupKey }.size)

        val day1FajrPre = plan.items.firstOrNull {
            it.stableId == "pre_prayer:2026-02-20:fajr"
        }
        val day1FajrAt = plan.items.firstOrNull {
            it.stableId == "prayer:2026-02-20:fajr"
        }
        assertNotNull(day1FajrPre)
        assertNotNull(day1FajrAt)
        assertTrue(day1FajrPre.triggerAt.isBefore(day1FajrAt.triggerAt))
        assertEquals(Duration.ofMinutes(15), Duration.between(day1FajrPre.triggerAt, day1FajrAt.triggerAt))
        assertEquals(DeliveryTier.ALARM_CLOCK, day1FajrAt.deliveryTier)
        assertEquals(NotificationChannelKey.PRAYERS_ADHAN, day1FajrAt.channelKey)
        assertTrue(NotificationActionKind.STOP_ADHAN in day1FajrAt.actions)
        assertTrue(NotificationActionKind.MARK_PRAYED in day1FajrAt.actions)

        // Day-2 Fajr falls inside the 36h rolling horizon as well.
        assertNotNull(plan.items.firstOrNull { it.stableId == "prayer:2026-02-21:fajr" })

        // Friday Jumu'ah Surah Al-Kahf reminder fires on Friday deep-linking Surah 18.
        val jumuah = plan.items.firstOrNull { it.stableId == "jumuah:2026-02-20" }
        assertNotNull(jumuah)
        assertEquals(KhushuDeepLink.SurahAyah(18, 1), jumuah.deepLink)
    }

    @Test
    fun disabledPrayerOmittedAndExcusedSuppressesAllPrayerNotifications() = runTest {
        val orch = KhushuOrchestrator(fetcher = null)
        val noDhuhrPlan = orch.notifications.planWindow(
            baseRequest(prayerRules = defaultPrayerRules(dhuhrEnabled = false)),
        )
        assertFalse(noDhuhrPlan.items.any { it.metadata["prayerId"] == "dhuhr" })

        val excusedPlan = orch.notifications.planWindow(
            baseRequest(
                prayerMode = PrayerModeInput(excused = true, missedPrayerReminderEnabled = true),
                readingRules = ReadingReminderRules(dailyAyahEnabled = true),
            ),
        )
        assertFalse(excusedPlan.items.any {
            it.category == NotificationCategory.PRAYER ||
                it.category == NotificationCategory.PRE_PRAYER ||
                it.category == NotificationCategory.MISSED_PRAYER
        })
        assertTrue(excusedPlan.items.any { it.category == NotificationCategory.QURAN })
    }

    @Test
    fun fastingAndTravelAndMissedPrayerConditionsWork() = runTest {
        val orch = KhushuOrchestrator(fetcher = null)
        val date = LocalDate.of(2026, 2, 20)
        val plan = orch.notifications.planWindow(
            baseRequest(
                now = date.atTime(0, 1).atZone(riyadhZone).toInstant(),
                horizonHours = 24,
                prayerRules = defaultPrayerRules(fajrSound = NotificationSoundKind.SILENT),
                prayerMode = PrayerModeInput(
                    fasting = true,
                    travel = true,
                    suhoorLeadMinutes = 25,
                    iftarLeadMinutes = 12,
                    missedPrayerReminderEnabled = true,
                    missedPrayerMinutesBeforeEnd = 20,
                    ticksByEpochDay = mapOf(date.toEpochDay() to mapOf("fajr" to true)),
                ),
            ),
        )

        val suhoor = plan.items.firstOrNull { it.stableId == "pre_prayer:$date:fajr" }
        assertNotNull(suhoor)
        assertEquals(
            NotificationTemplateKeys.PRAYER_SUHOOR_TITLE,
            (suhoor.title as NotificationTextSpec.Template).key,
        )

        val fajrAt = plan.items.firstOrNull { it.stableId == "prayer:$date:fajr" }
        assertNotNull(fajrAt)
        assertEquals(
            NotificationTemplateKeys.PRAYER_FASTING_START_TITLE,
            (fajrAt.title as NotificationTextSpec.Template).key,
        )
        // Fasting upgrades SILENT Fajr sound to SYSTEM_DEFAULT.
        assertEquals(NotificationSoundKind.SYSTEM_DEFAULT, fajrAt.soundSpec.kind)

        val iftar = plan.items.firstOrNull { it.stableId == "pre_prayer:$date:maghrib" }
        assertNotNull(iftar)
        assertEquals(
            NotificationTemplateKeys.PRAYER_IFTAR_TITLE,
            (iftar.title as NotificationTextSpec.Template).key,
        )

        val dhuhrAt = plan.items.firstOrNull { it.stableId == "prayer:$date:dhuhr" }
        assertNotNull(dhuhrAt)
        assertEquals(
            NotificationTemplateKeys.PRAYER_TRAVEL_TITLE,
            (dhuhrAt.title as NotificationTextSpec.Template).key,
        )

        // Fajr was already ticked, so no missed-prayer reminder for Fajr; Dhuhr gets one.
        assertFalse(plan.items.any { it.stableId == "missed:$date:fajr" })
        val missedDhuhr = plan.items.firstOrNull { it.stableId == "missed:$date:dhuhr" }
        assertNotNull(missedDhuhr)
        assertEquals(FireCondition.PrayerUnticked(date.toEpochDay(), "dhuhr"), missedDhuhr.condition)
    }

    @Test
    fun calendarNewMonthEndMonthRamadanAndHilalSightingScheduleCorrectly() = runTest {
        val orch = KhushuOrchestrator(fetcher = null)
        // Find the first Sha'ban 29 (month 8, day 29) and Ramadan 1..30 near early 2026.
        var cursor = LocalDate.of(2026, 2, 1)
        var shaban29: LocalDate? = null
        var ramadan1: LocalDate? = null
        repeat(45) {
            val h = orch.calendar.hijri(cursor)
            if (h.month == 8 && h.day == 29) shaban29 = cursor
            if (h.month == 9 && h.day == 1) ramadan1 = cursor
            cursor = cursor.plusDays(1)
        }
        assertNotNull(shaban29)
        assertNotNull(ramadan1)

        // Plan across Sha'ban 29 + Ramadan 1 (48h horizon).
        val start = shaban29.atTime(0, 0).atZone(riyadhZone).toInstant()
        val plan = orch.notifications.planWindow(
            baseRequest(
                now = start,
                horizonHours = 48,
                prayerRules = emptyMap(),
                readingRules = ReadingReminderRules(
                    ramadanQuranEnabled = true,
                    ramadanQuranTime = LocalTime.of(17, 0),
                    jumuahReminderEnabled = false,
                ),
                calendarRules = CalendarNotificationRules(
                    newMonthStartEnabled = true,
                    endOfMonthEnabled = true,
                    eventOnDateEnabled = true,
                    moonSightingEnabled = true,
                ),
                observance = ObservanceSummary(
                    continueQuranSurah = 2,
                    continueQuranAyah = 185,
                    khatmProgressPercent = 4,
                ),
            ),
        )

        // Ramadan 1 emits New Month Start + Ramadan Quran pacing notification.
        val newMonth = plan.items.firstOrNull { it.stableId == "calendar.new_month:$ramadan1" }
        assertNotNull(newMonth)
        assertEquals(NotificationCategory.CALENDAR, newMonth.category)

        val ramadanQuran = plan.items.firstOrNull { it.stableId == "ramadan.quran:$ramadan1" }
        assertNotNull(ramadanQuran)
        assertEquals(KhushuDeepLink.SurahAyah(2, 185), ramadanQuran.deepLink)

        // Sha'ban 29: if crescent visibility is above horizon and not Grade F, AR Moon Sighting schedules.
        val hilalReport = orch.astronomy.hilal.visibility(makkah, shaban29, riyadhZone)
        val expectedSighting = hilalReport != null &&
            hilalReport.moonsetEpochMs != null &&
            hilalReport.moonsetEpochMs!! > hilalReport.sunsetEpochMs &&
            hilalReport.yallop != YallopGrade.F
        val moonItem = plan.items.firstOrNull { it.stableId == "moon.hilal:$shaban29" }
        assertEquals(expectedSighting, moonItem != null)
        if (moonItem != null) {
            assertEquals(KhushuDeepLink.ArMoonSighting(shaban29.toString()), moonItem.deepLink)
            assertTrue(NotificationActionKind.OPEN_AR in moonItem.actions)
        }
    }

    @Test
    fun quietHoursSpacingAndRecommendationCueProviderSeamWork() = runTest {
        val orch = KhushuOrchestrator(fetcher = null)
        val date = LocalDate.of(2026, 2, 20)
        // Schedule dailyAyah, dailyHadith, and alignedReadable within 10 minutes inside overnight quiet hours 23:00-05:00.
        val plan = orch.notifications.planWindow(
            baseRequest(
                now = date.atTime(22, 0).atZone(riyadhZone).toInstant(),
                horizonHours = 24,
                prayerRules = mapOf("fajr" to PrayerAlarmRule(prayerId = "fajr", enabled = true)),
                readingRules = ReadingReminderRules(
                    jumuahReminderEnabled = false,
                    dailyAyahEnabled = true,
                    dailyAyahTime = LocalTime.of(23, 30),
                    dailyHadithEnabled = true,
                    dailyHadithTime = LocalTime.of(23, 35),
                    alignedReadableEnabled = true,
                    alignedReadableTime = LocalTime.of(23, 40),
                ),
                quietHours = QuietHoursConfig(
                    enabled = true,
                    start = LocalTime.of(23, 0),
                    end = LocalTime.of(5, 0),
                    allowPrayersDuringQuietHours = true,
                ),
                cueProvider = RecommendationCueProvider { ctx ->
                    RecommendationCue(
                        domain = "quran",
                        title = "Al-Kahf reflection for ${ctx.hijriDate.monthName}",
                        subtitle = "Picked for your interests",
                        deepLink = KhushuDeepLink.SurahAyah(18, 10),
                    )
                },
            ),
        )

        val quietEndDay2 = date.plusDays(1).atTime(5, 0).atZone(riyadhZone).toInstant()
        val passive = plan.items.filter {
            it.deliveryTier == DeliveryTier.WINDOWED || it.deliveryTier == DeliveryTier.PASSIVE
        }.sortedBy { it.triggerAt }

        assertEquals(3, passive.size)
        // All three were shifted past 05:00 AND spaced by >= 30 minutes to prevent Android notification cooldown!
        assertTrue(!passive[0].triggerAt.isBefore(quietEndDay2))
        assertTrue(Duration.between(passive[0].triggerAt, passive[1].triggerAt) >= Duration.ofMinutes(30))
        assertTrue(Duration.between(passive[1].triggerAt, passive[2].triggerAt) >= Duration.ofMinutes(30))

        val cueItem = plan.items.first { it.category == NotificationCategory.READABLE }
        assertEquals("Al-Kahf reflection for ${orch.calendar.hijri(date).monthName}", (cueItem.title as NotificationTextSpec.Literal).text)
        assertEquals(KhushuDeepLink.SurahAyah(18, 10), cueItem.deepLink)
    }

    @Test
    fun pushEnvelopeAndDeepLinkRoundTripCleanly() {
        val orch = KhushuOrchestrator(fetcher = null)
        val link = KhushuDeepLink.Hadith(
            collectionId = "bukhari",
            bookId = "1",
            bookNumber = 1,
            hadithId = "7",
        )
        val encodedLink = orch.notifications.encodeDeepLink(link)
        assertEquals(link, orch.notifications.parseDeepLink(encodedLink))

        val envelope = PushEnvelope(
            id = "srv-42",
            category = NotificationCategory.SUNNAH,
            title = "Hadith of the Evening",
            body = "Read the narration on intention",
            deepLink = link,
            priority = NotificationPriority.HIGH,
        )
        val decoded = orch.notifications.parsePushEnvelope(orch.notifications.encodePushEnvelope(envelope))
        assertEquals(envelope, decoded)

        val planned = envelope.toPlannedNotification(Instant.parse("2026-02-20T12:00:00Z"))
        assertEquals("push:srv-42", planned.stableId)
        assertEquals(NotificationChannelKey.SUNNAH, planned.channelKey)
        assertEquals(link, planned.deepLink)
    }
}
