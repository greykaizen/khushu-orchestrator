package com.khushu.orchestrator

import com.khushu.engine.astronomy.YallopGrade
import com.khushu.engine.calendar.HijriDate
import com.khushu.orchestrator.config.PrayerOccasionCategory
import com.khushu.engine.prayer.PrayerStatus
import java.time.DayOfWeek
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime

/**
 * Pure deterministic planner for [NotificationNamespace].
 *
 * Reads the cached [DayModel] (no prayer recomputation), Hijri/event facts,
 * crescent visibility, and observance state to emit a sorted, deduplicated
 * rolling horizon of [PlannedNotification]s. Host code executes the returned
 * OS delivery tiers and resolves [NotificationTextSpec] into localized text.
 */
internal object NotificationPlanner {

    private val MAJOR_HILAL_MONTHS = setOf(8, 9, 11, 12)
    private val FARD_ORDER = listOf("fajr", "dhuhr", "asr", "maghrib", "isha")
    private val PASSIVE_SPACING: Duration = Duration.ofMinutes(30)

    suspend fun planWindow(
        o: KhushuOrchestrator,
        request: NotificationPlanRequest,
    ): NotificationSchedulePlan {
        val now = request.now
        val horizonEnd = now.plus(Duration.ofHours(request.horizonHours.toLong()))
        val zone = request.zoneId
        val startDate = ZonedDateTime.ofInstant(now, zone).toLocalDate()
        val endDate = ZonedDateTime.ofInstant(horizonEnd, zone).toLocalDate().plusDays(1)

        val candidates = mutableListOf<PlannedNotification>()
        var date = startDate
        while (!date.isAfter(endDate)) {
            val dayKey = DayKey(
                location = request.location,
                date = date,
                zoneId = zone,
                settings = request.daySettings,
            )
            val model = o.dayModel(dayKey)
            val hijri = if (
                request.calendarConfig.system == request.daySettings.calendarSystem &&
                request.calendarConfig.hijriOffsetDays == request.daySettings.hijriOffsetDays &&
                request.calendarConfig.countryCode == request.daySettings.calendarCountryCode
            ) {
                model.hijri ?: o.calendar.hijri(date, request.calendarConfig)
            } else {
                o.calendar.hijri(date, request.calendarConfig)
            }

            addPrayerNotifications(o, dayKey, model, date, zone, request, candidates)
            addMissedPrayerNotifications(model, date, request, candidates)
            addReadingNotifications(o, dayKey, model, date, hijri, zone, request, candidates)
            addCalendarAndHilalNotifications(o, date, hijri, zone, request, candidates)

            date = date.plusDays(1)
        }

        val adjusted = candidates
            .mapNotNull { item ->
                val shifted = applyQuietHours(item, request.quietHours, zone)
                if (shifted.triggerAt.isBefore(now) || shifted.triggerAt.isAfter(horizonEnd)) {
                    null
                } else {
                    shifted
                }
            }
            .distinctBy { it.dedupKey }
            .sortedWith(compareBy({ it.triggerAt }, { it.priority }))

        return NotificationSchedulePlan(
            generatedAt = now,
            horizonEnd = horizonEnd,
            items = spacePassiveNudges(adjusted, horizonEnd),
        )
    }

    private suspend fun addPrayerNotifications(
        o: KhushuOrchestrator,
        dayKey: DayKey,
        model: DayModel,
        date: LocalDate,
        zone: ZoneId,
        request: NotificationPlanRequest,
        out: MutableList<PlannedNotification>,
    ) {
        if (request.prayerMode.excused) return
        val rules = request.prayerRules
        if (rules.isEmpty()) return

        for (occ in model.occasions) {
            val anchor = occ.instant ?: continue
            val prayerId = occasionId(occ) ?: continue
            val rule = rules[prayerId] ?: continue
            val isFard = occ.category == PrayerOccasionCategory.OBLIGATORY
            schedulePrayerSlotNotification(
                prayerId = prayerId,
                anchor = anchor,
                isFard = isFard,
                rule = rule,
                date = date,
                zone = zone,
                request = request,
                out = out,
            )
        }

        // Additional astronomical/forbidden start triggers (Zawaal peak start & Pre-sunset start)
        // share the same pre-reminder + at-time scheduling pipeline when opted in.
        rules["zawaal"]?.takeIf { it.enabled }?.let { zawaalRule ->
            val zawaalTrigger = model.prayerTimes.zawaalStart
                ?: runCatching { o.astronomy.sun.phases(request.location, date, zone).solarNoon }.getOrNull()
                ?: model.prayerTimes.dhuhr.raw
            if (zawaalTrigger != null) {
                schedulePrayerSlotNotification(
                    prayerId = "zawaal",
                    anchor = zawaalTrigger,
                    isFard = false,
                    rule = zawaalRule,
                    date = date,
                    zone = zone,
                    request = request,
                    out = out,
                )
            }
        }
        rules["sunset"]?.takeIf { it.enabled }?.let { sunsetRule ->
            val sunsetEnd = model.prayerTimes.sunset.adjusted
                ?: model.prayerTimes.solarSunset
                ?: runCatching { o.astronomy.sun.phases(request.location, date, zone).sunset }.getOrNull()
            val preSunsetAnchor = model.prayerTimes.preSunsetStart
                ?: sunsetEnd?.minusSeconds(20 * 60L)
            if (preSunsetAnchor != null) {
                schedulePrayerSlotNotification(
                    prayerId = "sunset",
                    anchor = preSunsetAnchor,
                    isFard = false,
                    rule = sunsetRule,
                    date = date,
                    zone = zone,
                    request = request,
                    out = out,
                )
            }
        }

        // 3. Friday / Jumu'ah Surah Al-Kahf reminder.
        if (date.dayOfWeek == DayOfWeek.FRIDAY && request.readingRules.jumuahReminderEnabled) {
            val jumuahTrigger = date.atTime(request.readingRules.jumuahTime).atZone(zone).toInstant()
            out += PlannedNotification(
                stableId = "jumuah:$date",
                dedupKey = "jumuah:$date",
                collapseKey = "jumuah",
                category = NotificationCategory.QURAN,
                channelKey = NotificationChannelKey.QURAN,
                deliveryTier = DeliveryTier.WINDOWED,
                triggerAt = jumuahTrigger,
                windowEnd = jumuahTrigger.plusMinutes(30),
                priority = NotificationPriority.DEFAULT,
                title = NotificationTextSpec.Template(NotificationTemplateKeys.PRAYER_JUMUAH_TITLE),
                body = NotificationTextSpec.Template(NotificationTemplateKeys.PRAYER_JUMUAH_BODY),
                deepLink = KhushuDeepLink.SurahAyah(surahNo = 18, ayahNo = 1),
                actions = listOf(NotificationActionKind.BOOKMARK),
            )
        }
    }

    private fun schedulePrayerSlotNotification(
        prayerId: String,
        anchor: Instant,
        isFard: Boolean,
        rule: PrayerAlarmRule,
        date: LocalDate,
        zone: ZoneId,
        request: NotificationPlanRequest,
        out: MutableList<PlannedNotification>,
    ) {
        if (!rule.enabled) return
        val triggerWeekday = anchor.atZone(zone).dayOfWeek.value
        val dayAllowed = rule.repeatDaily || triggerWeekday in rule.weekdays
        if (!dayAllowed) return

        val sound = effectiveSound(rule, prayerId, request.prayerMode)
        val atTimeTier = if (rule.alarmClockMode) DeliveryTier.ALARM_CLOCK else DeliveryTier.EXACT
        val atTimeChannel = if (sound.kind == NotificationSoundKind.FULL_ADHAN) {
            NotificationChannelKey.PRAYERS_ADHAN
        } else {
            NotificationChannelKey.PRAYERS_HIGH
        }

        val fastingLead = when {
            request.prayerMode.fasting && prayerId == "fajr" -> request.prayerMode.suhoorLeadMinutes
            request.prayerMode.fasting && prayerId == "maghrib" -> request.prayerMode.iftarLeadMinutes
            else -> null
        }
        val effectiveLead = fastingLead ?: if (rule.prePrayerEnabled) rule.leadMinutes else 0
        if (effectiveLead > 0) {
            val preTrigger = anchor.minusMinutes(effectiveLead.toLong())
            val preTitle = when {
                request.prayerMode.fasting && prayerId == "fajr" ->
                    NotificationTextSpec.Template(NotificationTemplateKeys.PRAYER_SUHOOR_TITLE, listOf(effectiveLead.toString()))
                request.prayerMode.fasting && prayerId == "maghrib" ->
                    NotificationTextSpec.Template(NotificationTemplateKeys.PRAYER_IFTAR_TITLE, listOf(effectiveLead.toString()))
                else -> NotificationTextSpec.Template(NotificationTemplateKeys.PRAYER_PRE_TITLE, listOf(prayerId, effectiveLead.toString()))
            }
            val preBody = when {
                request.prayerMode.fasting && prayerId == "fajr" ->
                    NotificationTextSpec.Template(NotificationTemplateKeys.PRAYER_SUHOOR_BODY, listOf(effectiveLead.toString()))
                request.prayerMode.fasting && prayerId == "maghrib" ->
                    NotificationTextSpec.Template(NotificationTemplateKeys.PRAYER_IFTAR_BODY, listOf(effectiveLead.toString()))
                else -> NotificationTextSpec.Template(NotificationTemplateKeys.PRAYER_PRE_BODY, listOf(prayerId, effectiveLead.toString()))
            }
            out += PlannedNotification(
                stableId = "pre_prayer:$date:$prayerId",
                dedupKey = "pre_prayer:$date:$prayerId:${preTrigger.epochSecond}",
                collapseKey = "prayer_pre:$prayerId",
                category = NotificationCategory.PRE_PRAYER,
                channelKey = NotificationChannelKey.PRAYERS_PRE,
                deliveryTier = DeliveryTier.EXACT,
                triggerAt = preTrigger,
                priority = NotificationPriority.HIGH,
                soundSpec = NotificationSoundSpec(NotificationSoundKind.SYSTEM_DEFAULT),
                title = preTitle,
                body = preBody,
                deepLink = KhushuDeepLink.PrayerTimes(prayerId = prayerId, epochDay = date.toEpochDay()),
                actions = if (isFard) listOf(NotificationActionKind.MARK_PRAYED) else emptyList(),
                metadata = mapOf(
                    "prayerId" to prayerId,
                    "anchorEpochMs" to anchor.toEpochMilli().toString(),
                    "leadMinutes" to effectiveLead.toString(),
                ),
            )
        }

        if (rule.atTimeEnabled) {
            val (title, body) = atTimeText(prayerId, anchor, request.prayerMode)
            val actions = buildList {
                if (isFard) add(NotificationActionKind.MARK_PRAYED)
                if (sound.kind == NotificationSoundKind.FULL_ADHAN) add(NotificationActionKind.STOP_ADHAN)
            }
            out += PlannedNotification(
                stableId = "prayer:$date:$prayerId",
                dedupKey = "prayer:$date:$prayerId:${anchor.epochSecond}",
                collapseKey = "prayer:$prayerId",
                category = NotificationCategory.PRAYER,
                channelKey = atTimeChannel,
                deliveryTier = atTimeTier,
                triggerAt = anchor,
                priority = if (isFard) NotificationPriority.CRITICAL else NotificationPriority.HIGH,
                soundSpec = sound,
                title = title,
                body = body,
                deepLink = KhushuDeepLink.PrayerTimes(prayerId = prayerId, epochDay = date.toEpochDay()),
                actions = actions,
                metadata = mapOf(
                    "prayerId" to prayerId,
                    "anchorEpochMs" to anchor.toEpochMilli().toString(),
                ),
            )
        }
    }

    private fun addMissedPrayerNotifications(
        model: DayModel,
        date: LocalDate,
        request: NotificationPlanRequest,
        out: MutableList<PlannedNotification>,
    ) {
        val mode = request.prayerMode
        if (mode.excused || !mode.missedPrayerReminderEnabled) return

        val times = model.prayerTimes
        val boundaries = mapOf(
            "fajr" to (times.sunrise.adjusted ?: times.sunrise.raw),
            "dhuhr" to (times.asr.adjusted ?: times.asr.raw),
            "asr" to (times.maghrib.adjusted ?: times.maghrib.raw),
            "maghrib" to (times.isha.adjusted ?: times.isha.raw),
            "isha" to (model.nextFajr ?: times.midnight),
        )
        val epochDay = date.toEpochDay()
        val ticksToday = mode.ticksByEpochDay[epochDay].orEmpty()
        val margin = mode.missedPrayerMinutesBeforeEnd.coerceIn(5, 60).toLong()

        for (prayerId in FARD_ORDER) {
            val rule = request.prayerRules[prayerId] ?: continue
            if (!rule.enabled) continue
            if (ticksToday[prayerId] == true) continue
            val end = boundaries[prayerId] ?: continue
            val trigger = end.minusMinutes(margin)
            out += PlannedNotification(
                stableId = "missed:$date:$prayerId",
                dedupKey = "missed:$date:$prayerId",
                collapseKey = "missed:$prayerId",
                category = NotificationCategory.MISSED_PRAYER,
                channelKey = NotificationChannelKey.STREAKS,
                deliveryTier = DeliveryTier.EXACT,
                triggerAt = trigger,
                priority = NotificationPriority.DEFAULT,
                title = NotificationTextSpec.Template(NotificationTemplateKeys.PRAYER_MISSED_TITLE, listOf(prayerId)),
                body = NotificationTextSpec.Template(NotificationTemplateKeys.PRAYER_MISSED_BODY, listOf(prayerId, margin.toString())),
                deepLink = KhushuDeepLink.PrayerTimes(prayerId = prayerId, epochDay = epochDay),
                actions = listOf(NotificationActionKind.MARK_PRAYED),
                condition = FireCondition.PrayerUnticked(epochDay, prayerId),
                metadata = mapOf("prayerId" to prayerId, "epochDay" to epochDay.toString()),
            )
        }
    }

    private suspend fun addReadingNotifications(
        o: KhushuOrchestrator,
        dayKey: DayKey,
        model: DayModel,
        date: LocalDate,
        hijri: HijriDate,
        zone: ZoneId,
        request: NotificationPlanRequest,
        out: MutableList<PlannedNotification>,
    ) {
        val rules = request.readingRules
        val obs = request.observance
        val epochDay = date.toEpochDay()

        fun localInstant(time: LocalTime): Instant = date.atTime(time).atZone(zone).toInstant()

        if (rules.dailyAyahEnabled) {
            val t = localInstant(rules.dailyAyahTime)
            out += PlannedNotification(
                stableId = "quran.aotd:$date",
                dedupKey = "quran.aotd:$date",
                collapseKey = "quran.aotd",
                category = NotificationCategory.QURAN,
                channelKey = NotificationChannelKey.QURAN,
                deliveryTier = DeliveryTier.WINDOWED,
                triggerAt = t,
                windowEnd = t.plusMinutes(20),
                title = NotificationTextSpec.Template(NotificationTemplateKeys.QURAN_AOTD_TITLE),
                body = NotificationTextSpec.Template(NotificationTemplateKeys.QURAN_AOTD_BODY),
                deepLink = KhushuDeepLink.ReadTab("quran"),
                actions = listOf(NotificationActionKind.BOOKMARK),
                metadata = mapOf("hydrate" to "aotd", "epochDay" to epochDay.toString()),
            )
        }

        val resumeSurah = obs.continueQuranSurah
        if (rules.quranResumeEnabled && resumeSurah != null) {
            val ayah = obs.continueQuranAyah ?: 1
            val t = localInstant(rules.quranResumeTime)
            out += PlannedNotification(
                stableId = "quran.resume:$date",
                dedupKey = "quran.resume:$date",
                collapseKey = "quran.resume",
                category = NotificationCategory.QURAN,
                channelKey = NotificationChannelKey.QURAN,
                deliveryTier = DeliveryTier.WINDOWED,
                triggerAt = t,
                windowEnd = t.plusMinutes(30),
                title = NotificationTextSpec.Template(NotificationTemplateKeys.QURAN_RESUME_TITLE),
                body = NotificationTextSpec.Template(NotificationTemplateKeys.QURAN_RESUME_BODY, listOf(resumeSurah.toString(), ayah.toString())),
                deepLink = KhushuDeepLink.SurahAyah(resumeSurah, ayah),
                condition = FireCondition.QuranNotReadToday(epochDay),
                metadata = mapOf("surahNo" to resumeSurah.toString(), "ayahNo" to ayah.toString()),
            )
        } else if (rules.quranStartSurahEnabled && resumeSurah == null) {
            val suggestedSurah = when {
                date.dayOfWeek == DayOfWeek.FRIDAY -> 18
                hijri.month == 9 -> 2
                else -> 1
            }
            val t = localInstant(rules.quranStartSurahTime)
            out += PlannedNotification(
                stableId = "quran.start:$date",
                dedupKey = "quran.start:$date",
                collapseKey = "quran.start",
                category = NotificationCategory.QURAN,
                channelKey = NotificationChannelKey.QURAN,
                deliveryTier = DeliveryTier.WINDOWED,
                triggerAt = t,
                windowEnd = t.plusMinutes(30),
                title = NotificationTextSpec.Template(NotificationTemplateKeys.QURAN_START_TITLE),
                body = NotificationTextSpec.Template(NotificationTemplateKeys.QURAN_START_BODY, listOf(suggestedSurah.toString())),
                deepLink = KhushuDeepLink.SurahAyah(suggestedSurah, 1),
                condition = FireCondition.QuranNotReadToday(epochDay),
            )
        }

        // Ramadan Quran + Tafsir & Translation daily pacing.
        if (hijri.month == 9 && rules.ramadanQuranEnabled) {
            val t = localInstant(rules.ramadanQuranTime)
            val targetSurah = resumeSurah ?: 1
            val targetAyah = obs.continueQuranAyah ?: 1
            val progressArgs = listOf(
                hijri.day.toString(),
                (obs.khatmProgressPercent ?: 0).toString(),
            )
            out += PlannedNotification(
                stableId = "ramadan.quran:$date",
                dedupKey = "ramadan.quran:$date",
                collapseKey = "ramadan.quran",
                category = NotificationCategory.RAMADAN,
                channelKey = NotificationChannelKey.QURAN,
                deliveryTier = DeliveryTier.EXACT,
                triggerAt = t,
                priority = NotificationPriority.HIGH,
                title = NotificationTextSpec.Template(NotificationTemplateKeys.RAMADAN_QURAN_TITLE, progressArgs),
                body = NotificationTextSpec.Template(NotificationTemplateKeys.RAMADAN_QURAN_BODY, progressArgs),
                deepLink = KhushuDeepLink.SurahAyah(targetSurah, targetAyah),
            )
        }

        if (rules.dailyHadithEnabled) {
            val t = localInstant(rules.dailyHadithTime)
            out += PlannedNotification(
                stableId = "sunnah.hotd:$date",
                dedupKey = "sunnah.hotd:$date",
                collapseKey = "sunnah.hotd",
                category = NotificationCategory.SUNNAH,
                channelKey = NotificationChannelKey.SUNNAH,
                deliveryTier = DeliveryTier.WINDOWED,
                triggerAt = t,
                windowEnd = t.plusMinutes(20),
                title = NotificationTextSpec.Template(NotificationTemplateKeys.SUNNAH_HOTD_TITLE),
                body = NotificationTextSpec.Template(NotificationTemplateKeys.SUNNAH_HOTD_BODY),
                deepLink = KhushuDeepLink.ReadTab("sunnah"),
                metadata = mapOf("hydrate" to "hotd", "epochDay" to epochDay.toString()),
            )
        }

        if (rules.sunnahReadingEnabled) {
            val t = localInstant(rules.sunnahReadingTime)
            out += PlannedNotification(
                stableId = "sunnah.read:$date",
                dedupKey = "sunnah.read:$date",
                collapseKey = "sunnah.read",
                category = NotificationCategory.SUNNAH,
                channelKey = NotificationChannelKey.SUNNAH,
                deliveryTier = DeliveryTier.WINDOWED,
                triggerAt = t,
                windowEnd = t.plusMinutes(30),
                title = NotificationTextSpec.Template(NotificationTemplateKeys.SUNNAH_READ_TITLE),
                body = NotificationTextSpec.Template(NotificationTemplateKeys.SUNNAH_READ_BODY),
                deepLink = KhushuDeepLink.SunnahHub,
            )
        }

        if (rules.dailyDuaEnabled) {
            val t = localInstant(rules.dailyDuaTime)
            out += PlannedNotification(
                stableId = "dua.daily:$date",
                dedupKey = "dua.daily:$date",
                collapseKey = "dua.daily",
                category = NotificationCategory.DUA,
                channelKey = NotificationChannelKey.DUA,
                deliveryTier = DeliveryTier.WINDOWED,
                triggerAt = t,
                windowEnd = t.plusMinutes(20),
                title = NotificationTextSpec.Template(NotificationTemplateKeys.DUA_DAILY_TITLE),
                body = NotificationTextSpec.Template(NotificationTemplateKeys.DUA_DAILY_BODY),
                deepLink = KhushuDeepLink.ReadTab("dua"),
                metadata = mapOf("hydrate" to "dotd", "epochDay" to epochDay.toString()),
            )
        }

        // Adaptive Dua reminders anchored on the cached DayModel's slots.
        addAdaptiveDuaReminders(dayKey, model, date, zone, rules, request, out)

        if (rules.streakReminderEnabled && obs.maxStreakDays > 0 && !obs.completedTodayAny) {
            val t = localInstant(rules.streakReminderTime)
            out += PlannedNotification(
                stableId = "streak.maintain:$date",
                dedupKey = "streak.maintain:$date",
                collapseKey = "streak.maintain",
                category = NotificationCategory.STREAK,
                channelKey = NotificationChannelKey.STREAKS,
                deliveryTier = DeliveryTier.WINDOWED,
                triggerAt = t,
                windowEnd = t.plusMinutes(30),
                title = NotificationTextSpec.Template(NotificationTemplateKeys.STREAK_TITLE, listOf(obs.maxStreakDays.toString())),
                body = NotificationTextSpec.Template(NotificationTemplateKeys.STREAK_BODY, listOf(obs.maxStreakDays.toString())),
                deepLink = KhushuDeepLink.ReadTab("feed"),
                condition = FireCondition.StreakIncompleteToday(epochDay),
            )
        }

        if (rules.forYouDigestEnabled) {
            val t = localInstant(rules.forYouDigestTime)
            out += PlannedNotification(
                stableId = "for_you.digest:$date",
                dedupKey = "for_you.digest:$date",
                collapseKey = "for_you.digest",
                category = NotificationCategory.FOR_YOU,
                channelKey = NotificationChannelKey.FOR_YOU,
                deliveryTier = DeliveryTier.WINDOWED,
                triggerAt = t,
                windowEnd = t.plusMinutes(45),
                priority = NotificationPriority.LOW,
                title = NotificationTextSpec.Template(NotificationTemplateKeys.FOR_YOU_TITLE),
                body = NotificationTextSpec.Template(NotificationTemplateKeys.FOR_YOU_BODY),
                deepLink = KhushuDeepLink.ReadTab("feed"),
                metadata = mapOf("hydrate" to "for_you", "epochDay" to epochDay.toString()),
            )
        }

        if (rules.alignedReadableEnabled) {
            val t = localInstant(rules.alignedReadableTime)
            val events = eventTitlesForDate(o, date, request.calendarConfig)
            val cue = request.cueProvider?.pickCue(
                RecommendationCueContext(
                    date = date,
                    hijriDate = hijri,
                    eventsToday = events,
                    preferredTopics = request.preferredTopics,
                ),
            )
            out += PlannedNotification(
                stableId = "readable.aligned:$date",
                dedupKey = "readable.aligned:$date",
                collapseKey = "readable.aligned",
                category = NotificationCategory.READABLE,
                channelKey = NotificationChannelKey.FOR_YOU,
                deliveryTier = DeliveryTier.WINDOWED,
                triggerAt = t,
                windowEnd = t.plusMinutes(45),
                priority = NotificationPriority.LOW,
                title = cue?.let { NotificationTextSpec.Literal(it.title) }
                    ?: NotificationTextSpec.Template(NotificationTemplateKeys.READABLE_ALIGNED_TITLE),
                body = cue?.let { NotificationTextSpec.Literal(it.subtitle) }
                    ?: NotificationTextSpec.Template(NotificationTemplateKeys.READABLE_ALIGNED_BODY, listOf(hijri.monthName)),
                deepLink = cue?.deepLink ?: KhushuDeepLink.ReadTab("feed"),
                metadata = mapOf("hydrate" to "aligned_readable", "hijriMonth" to hijri.month.toString()),
            )
        }
    }

    private fun addAdaptiveDuaReminders(
        dayKey: DayKey,
        model: DayModel,
        date: LocalDate,
        zone: ZoneId,
        rules: ReadingReminderRules,
        request: NotificationPlanRequest,
        out: MutableList<PlannedNotification>,
    ) {
        val anchors = model.prayerTimes
        if (rules.adaptiveMorningDuaEnabled) {
            val fajr = anchors.fajr.adjusted ?: anchors.fajr.raw
            if (fajr != null) {
                val trigger = fajr.plusMinutes(25)
                out += adaptiveDuaPlan(date, "morning", trigger, NotificationTextSpec.Template(NotificationTemplateKeys.DUA_ADAPTIVE_TITLE, listOf("morning")))
            }
        }
        if (rules.adaptiveEveningDuaEnabled) {
            val eveningAnchor = if (dayKey.settings.eveningStart == com.khushu.data.adaptive.EveningStart.ASR) {
                anchors.asr.adjusted ?: anchors.asr.raw
            } else {
                anchors.maghrib.adjusted ?: anchors.maghrib.raw
            }
            if (eveningAnchor != null) {
                val trigger = eveningAnchor.plusMinutes(15)
                out += adaptiveDuaPlan(date, "evening", trigger, NotificationTextSpec.Template(NotificationTemplateKeys.DUA_ADAPTIVE_TITLE, listOf("evening")))
            }
        }
        if (rules.adaptiveBeforeSleepDuaEnabled) {
            val bedtime = request.daySettings.bedtime
            if (bedtime != null) {
                val trigger = date.atTime(bedtime).atZone(zone).toInstant()
                out += adaptiveDuaPlan(date, "before-sleep", trigger, NotificationTextSpec.Template(NotificationTemplateKeys.DUA_ADAPTIVE_TITLE, listOf("before-sleep")))
            }
        }
        if (rules.adaptiveTahajjudDuaEnabled) {
            val lastThird = anchors.lastThirdOfNight
            if (lastThird != null) {
                out += adaptiveDuaPlan(date, "tahajjud", lastThird, NotificationTextSpec.Template(NotificationTemplateKeys.DUA_ADAPTIVE_TITLE, listOf("tahajjud")))
            }
        }
    }

    private fun adaptiveDuaPlan(
        date: LocalDate,
        subcategory: String,
        trigger: Instant,
        title: NotificationTextSpec,
    ): PlannedNotification = PlannedNotification(
        stableId = "dua.adaptive:$date:$subcategory",
        dedupKey = "dua.adaptive:$date:$subcategory",
        collapseKey = "dua.adaptive:$subcategory",
        category = NotificationCategory.DUA,
        channelKey = NotificationChannelKey.DUA,
        deliveryTier = DeliveryTier.EXACT,
        triggerAt = trigger,
        priority = NotificationPriority.DEFAULT,
        title = title,
        body = NotificationTextSpec.Template(NotificationTemplateKeys.DUA_ADAPTIVE_BODY, listOf(subcategory)),
        deepLink = KhushuDeepLink.Dua(subcategory = subcategory),
    )

    private suspend fun addCalendarAndHilalNotifications(
        o: KhushuOrchestrator,
        date: LocalDate,
        hijri: HijriDate,
        zone: ZoneId,
        request: NotificationPlanRequest,
        out: MutableList<PlannedNotification>,
    ) {
        val rules = request.calendarRules
        val offset = request.calendarConfig.hijriOffsetDays
        val epochDay = date.toEpochDay()

        if (rules.newMonthStartEnabled && hijri.day == 1) {
            val t = date.atTime(rules.newMonthTime).atZone(zone).toInstant()
            val monthEventsCount = if (rules.monthlyDigestEnabled) {
                countHijriMonthEvents(o, hijri.year, hijri.month, request.calendarConfig)
            } else 0
            out += PlannedNotification(
                stableId = "calendar.new_month:$date",
                dedupKey = "calendar.new_month:${hijri.year}-${hijri.month}",
                collapseKey = "calendar.new_month",
                category = NotificationCategory.CALENDAR,
                channelKey = NotificationChannelKey.CALENDAR_ISLAMIC,
                deliveryTier = DeliveryTier.WINDOWED,
                triggerAt = t,
                windowEnd = t.plusMinutes(30),
                priority = NotificationPriority.HIGH,
                title = NotificationTextSpec.Template(NotificationTemplateKeys.CALENDAR_NEW_MONTH_TITLE, listOf(hijri.monthName, hijri.year.toString())),
                body = NotificationTextSpec.Template(NotificationTemplateKeys.CALENDAR_NEW_MONTH_BODY, listOf(hijri.monthName, monthEventsCount.toString())),
                deepLink = KhushuDeepLink.Calendar(epochDay = epochDay),
            )
        }

        if (rules.endOfMonthEnabled && hijri.day >= 29) {
            val lengths = o.calendar.hijriMonthLengths(hijri.year, request.calendarConfig)
            val isLastDay = hijri.day >= lengths[hijri.month - 1] ||
                o.calendar.hijri(date.plusDays(1), request.calendarConfig).month != hijri.month
            if (isLastDay) {
                val t = date.atTime(rules.endOfMonthTime).atZone(zone).toInstant()
                out += PlannedNotification(
                    stableId = "calendar.end_month:$date",
                    dedupKey = "calendar.end_month:${hijri.year}-${hijri.month}",
                    collapseKey = "calendar.end_month",
                    category = NotificationCategory.CALENDAR,
                    channelKey = NotificationChannelKey.CALENDAR_ISLAMIC,
                    deliveryTier = DeliveryTier.WINDOWED,
                    triggerAt = t,
                    windowEnd = t.plusMinutes(30),
                    title = NotificationTextSpec.Template(NotificationTemplateKeys.CALENDAR_END_MONTH_TITLE, listOf(hijri.monthName)),
                    body = NotificationTextSpec.Template(NotificationTemplateKeys.CALENDAR_END_MONTH_BODY, listOf(hijri.monthName)),
                    deepLink = KhushuDeepLink.Calendar(epochDay = epochDay),
                )
            }
        }

        if (rules.eventOnDateEnabled) {
            val events = eventTitlesForDate(o, date, request.calendarConfig)
            if (events.isNotEmpty()) {
                val t = date.atTime(rules.eventOnDateTime).atZone(zone).toInstant()
                val joined = events.joinToString(" · ")
                out += PlannedNotification(
                    stableId = "calendar.event:$date",
                    dedupKey = "calendar.event:$date:$joined",
                    collapseKey = "calendar.event",
                    category = NotificationCategory.CALENDAR,
                    channelKey = NotificationChannelKey.CALENDAR_ISLAMIC,
                    deliveryTier = DeliveryTier.EXACT,
                    triggerAt = t,
                    priority = NotificationPriority.HIGH,
                    title = NotificationTextSpec.Template(NotificationTemplateKeys.CALENDAR_EVENT_TITLE, listOf(events.first())),
                    body = NotificationTextSpec.Template(NotificationTemplateKeys.CALENDAR_EVENT_BODY, listOf(joined, hijri.label)),
                    deepLink = KhushuDeepLink.Calendar(epochDay = epochDay),
                )
            }
        }

        if (rules.moonSightingEnabled && hijri.day == 29) {
            val monthMatches = rules.moonSightingAllMonths || hijri.month in MAJOR_HILAL_MONTHS
            if (monthMatches) {
                val report = runCatching {
                    o.astronomy.hilal.visibility(request.location, date, zone)
                }.getOrNull()
                if (report != null &&
                    report.moonsetEpochMs != null &&
                    report.moonsetEpochMs!! > report.sunsetEpochMs &&
                    report.yallop != YallopGrade.F
                ) {
                    val trigger = Instant.ofEpochMilli(report.bestTimeEpochMs)
                        .minusMinutes(rules.moonSightingLeadMinutes.coerceIn(0, 60).toLong())
                    val nextMonthHijri = o.calendar.hijri(date.plusDays(2), request.calendarConfig)
                    out += PlannedNotification(
                        stableId = "moon.hilal:$date",
                        dedupKey = "moon.hilal:${hijri.year}-${hijri.month}",
                        collapseKey = "moon.hilal",
                        category = NotificationCategory.MOON_SIGHTING,
                        channelKey = NotificationChannelKey.MOON_SIGHTING,
                        deliveryTier = DeliveryTier.EXACT,
                        triggerAt = trigger,
                        priority = NotificationPriority.HIGH,
                        title = NotificationTextSpec.Template(NotificationTemplateKeys.MOON_SIGHTING_TITLE, listOf(nextMonthHijri.monthName)),
                        body = NotificationTextSpec.Template(
                            NotificationTemplateKeys.MOON_SIGHTING_BODY,
                            listOf(
                                report.lagMinutes.toString(),
                                report.yallop.code.toString(),
                                report.odeh.code.toString(),
                            ),
                        ),
                        deepLink = KhushuDeepLink.ArMoonSighting(date.toString()),
                        actions = listOf(NotificationActionKind.OPEN_AR),
                        metadata = mapOf(
                            "yallop" to report.yallop.code.toString(),
                            "odeh" to report.odeh.code.toString(),
                            "lagMinutes" to report.lagMinutes.toString(),
                            "moonAgeHours" to (report.moonAgeHours?.toString() ?: ""),
                        ),
                    )
                }
            }
        }
    }

    private suspend fun eventTitlesForDate(
        o: KhushuOrchestrator,
        date: LocalDate,
        config: com.khushu.engine.calendar.CalendarConfiguration,
    ): List<String> {
        val fromData = runCatching {
            o.calendar.eventsFor(listOf(date), config).firstOrNull()?.events.orEmpty().map { it.title }
        }.getOrNull().orEmpty()
        if (fromData.isNotEmpty()) return fromData.distinct()
        return runCatching {
            o.engine.calendar.events(date, config.hijriOffsetDays).map { it.title }
        }.getOrDefault(emptyList()).distinct()
    }

    private suspend fun countHijriMonthEvents(
        o: KhushuOrchestrator,
        hijriYear: Int,
        hijriMonth: Int,
        config: com.khushu.engine.calendar.CalendarConfiguration,
    ): Int {
        val dataCount = runCatching {
            o.content.islamicEventsForHijriMonth(hijriMonth).count { it.defaultEnabled }
        }.getOrNull()
        if (dataCount != null && dataCount > 0) return dataCount
        val bounds = runCatching { o.calendar.monthBoundaries(hijriYear, hijriMonth, config) }.getOrNull()
            ?: return 0
        return runCatching {
            o.engine.calendar.eventsInRange(bounds.firstCivilDate..bounds.lastCivilDate, config.hijriOffsetDays).size
        }.getOrDefault(0)
    }

    private fun occasionId(occ: com.khushu.engine.prayer.Prayer.Occurrence): String? = when (occ.kind) {
        PrayerStatus.Prayer.FAJR -> "fajr"
        PrayerStatus.Prayer.SUNRISE -> "sunrise"
        PrayerStatus.Prayer.DHUHR -> "dhuhr"
        PrayerStatus.Prayer.ASR -> "asr"
        PrayerStatus.Prayer.MAGHRIB -> "maghrib"
        PrayerStatus.Prayer.ISHA -> "isha"
        null -> if (occ.label.startsWith("Duha", ignoreCase = true)) "duha" else "tahajjud"
    }

    private fun effectiveSound(
        rule: PrayerAlarmRule,
        prayerId: String,
        mode: PrayerModeInput,
    ): NotificationSoundSpec {
        // Fasting alarm upgrade preserves system/adhan sound preferences cleanly.
        return if (mode.fasting && (prayerId == "fajr" || prayerId == "maghrib") &&
            rule.sound.kind == NotificationSoundKind.SILENT
        ) {
            NotificationSoundSpec(NotificationSoundKind.SYSTEM_DEFAULT)
        } else {
            rule.sound
        }
    }

    private fun atTimeText(
        prayerId: String,
        anchor: Instant,
        mode: PrayerModeInput,
    ): Pair<NotificationTextSpec, NotificationTextSpec> {
        val epochArg = anchor.toEpochMilli().toString()
        if (mode.fasting) {
            if (prayerId == "fajr") {
                return NotificationTextSpec.Template(NotificationTemplateKeys.PRAYER_FASTING_START_TITLE) to
                    NotificationTextSpec.Template(NotificationTemplateKeys.PRAYER_FASTING_START_BODY, listOf(epochArg))
            }
            if (prayerId == "maghrib") {
                return NotificationTextSpec.Template(NotificationTemplateKeys.PRAYER_FASTING_END_TITLE) to
                    NotificationTextSpec.Template(NotificationTemplateKeys.PRAYER_FASTING_END_BODY, listOf(epochArg))
            }
        }
        if (mode.travel && prayerId in setOf("dhuhr", "asr", "maghrib", "isha")) {
            return NotificationTextSpec.Template(NotificationTemplateKeys.PRAYER_TRAVEL_TITLE, listOf(prayerId)) to
                NotificationTextSpec.Template(NotificationTemplateKeys.PRAYER_TRAVEL_BODY, listOf(prayerId, epochArg))
        }
        return NotificationTextSpec.Template(NotificationTemplateKeys.PRAYER_AT_TIME_TITLE, listOf(prayerId)) to
            NotificationTextSpec.Template(NotificationTemplateKeys.PRAYER_AT_TIME_BODY, listOf(prayerId, epochArg))
    }

    private fun applyQuietHours(
        item: PlannedNotification,
        quiet: QuietHoursConfig,
        zone: ZoneId,
    ): PlannedNotification {
        if (!quiet.enabled) return item
        if (quiet.allowPrayersDuringQuietHours &&
            (item.category == NotificationCategory.PRAYER || item.category == NotificationCategory.PRE_PRAYER)
        ) {
            return item
        }
        if (quiet.allowMoonSightingDuringQuietHours && item.category == NotificationCategory.MOON_SIGHTING) {
            return item
        }
        val local = ZonedDateTime.ofInstant(item.triggerAt, zone)
        val t = local.toLocalTime()
        val inQuiet = if (quiet.start < quiet.end) {
            !t.isBefore(quiet.start) && t.isBefore(quiet.end)
        } else {
            // Overnight quiet window (e.g. 23:00 -> 05:00).
            !t.isBefore(quiet.start) || t.isBefore(quiet.end)
        }
        if (!inQuiet) return item

        val targetDate = if (quiet.start < quiet.end || t.isBefore(quiet.end)) {
            local.toLocalDate()
        } else {
            local.toLocalDate().plusDays(1)
        }
        val shiftedInstant = targetDate.atTime(quiet.end).atZone(zone).toInstant()
        val shiftedEnd = item.windowEnd?.let { end ->
            val span = Duration.between(item.triggerAt, end).coerceAtLeast(Duration.ZERO)
            shiftedInstant.plus(span)
        }
        return item.copy(triggerAt = shiftedInstant, windowEnd = shiftedEnd)
    }

    /** Prevents passive content nudges from clustering within [PASSIVE_SPACING] and hitting OS notification cooldown. */
    private fun spacePassiveNudges(
        sorted: List<PlannedNotification>,
        horizonEnd: Instant,
    ): List<PlannedNotification> {
        var lastPassiveTrigger: Instant? = null
        return sorted.mapNotNull { item ->
            if (item.deliveryTier != DeliveryTier.WINDOWED && item.deliveryTier != DeliveryTier.PASSIVE) {
                item
            } else {
                val minAllowed = lastPassiveTrigger?.plus(PASSIVE_SPACING)
                val adjustedTrigger = if (minAllowed != null && item.triggerAt.isBefore(minAllowed)) {
                    minAllowed
                } else {
                    item.triggerAt
                }
                if (adjustedTrigger.isAfter(horizonEnd)) {
                    null
                } else {
                    lastPassiveTrigger = adjustedTrigger
                    if (adjustedTrigger == item.triggerAt) item
                    else item.copy(
                        triggerAt = adjustedTrigger,
                        windowEnd = item.windowEnd?.let { end ->
                            val span = Duration.between(item.triggerAt, end).coerceAtLeast(Duration.ZERO)
                            adjustedTrigger.plus(span)
                        },
                    )
                }
            }
        }.sortedWith(compareBy({ it.triggerAt }, { it.priority }))
    }

    private fun Instant.minusMinutes(minutes: Long): Instant = minus(Duration.ofMinutes(minutes))
    private fun Instant.plusMinutes(minutes: Long): Instant = plus(Duration.ofMinutes(minutes))
}
