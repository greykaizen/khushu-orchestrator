package com.khushu.orchestrator

import com.khushu.engine.calendar.CalendarConfiguration
import com.khushu.engine.calendar.CalendarParams
import com.khushu.engine.calendar.HijriDate
import com.khushu.engine.core.geo.Location
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** Logical category of a Khushu notification (drives UI grouping, channels, and quiet hours). */
@Serializable
enum class NotificationCategory {
    PRAYER,
    PRE_PRAYER,
    MISSED_PRAYER,
    QURAN,
    SUNNAH,
    DUA,
    CALENDAR,
    MOON_SIGHTING,
    STREAK,
    FOR_YOU,
    RAMADAN,
    READABLE,
    SYSTEM,
}

/** OS delivery tier chosen by the planner and honored by the Android executor. */
@Serializable
enum class DeliveryTier {
    /** High-reliability AlarmManager.setAlarmClock() (opt-in Fajr/Adhan). */
    ALARM_CLOCK,
    /** AlarmManager.setExactAndAllowWhileIdle() (or inexact fallback if denied). */
    EXACT,
    /** Battery-friendly flexible window / WorkManager batching. */
    WINDOWED,
    /** Low-priority passive delivery. */
    PASSIVE,
}

@Serializable
enum class NotificationPriority { CRITICAL, HIGH, DEFAULT, LOW }

@Serializable
enum class NotificationSoundKind {
    SYSTEM_DEFAULT,
    SILENT,
    VIBRATE_ONLY,
    CHANNEL_CUSTOM,
    FULL_ADHAN,
}

@Serializable
data class NotificationSoundSpec(
    val kind: NotificationSoundKind = NotificationSoundKind.SYSTEM_DEFAULT,
    val adhanEntryId: String = "",
    val customSoundId: String = "",
    val bypassSilent: Boolean = false,
)

/** Logical channel keys mapped by the Android runtime to localized NotificationChannels. */
@Serializable
enum class NotificationChannelKey {
    PRAYERS_HIGH,
    PRAYERS_PRE,
    PRAYERS_ADHAN,
    QURAN,
    SUNNAH,
    DUA,
    FOR_YOU,
    CALENDAR_ISLAMIC,
    CALENDAR_EVENTS,
    MOON_SIGHTING,
    STREAKS,
    SYSTEM,
}

/**
 * Typed deep-link targets for every notification and future push message.
 * Serialized into intents and PushEnvelope payloads without leaking UI route classes.
 */
@Serializable
sealed interface KhushuDeepLink {
    @Serializable @SerialName("home") data object Home : KhushuDeepLink
    @Serializable @SerialName("prayer") data class PrayerTimes(val prayerId: String? = null, val epochDay: Long? = null) : KhushuDeepLink
    @Serializable @SerialName("surah") data class SurahAyah(val surahNo: Int, val ayahNo: Int = 1) : KhushuDeepLink
    @Serializable @SerialName("quran") data object QuranHub : KhushuDeepLink
    @Serializable @SerialName("hadith") data class Hadith(
        val collectionId: String,
        val bookId: String = "",
        val bookNumber: Int = 0,
        val hadithId: String,
    ) : KhushuDeepLink
    @Serializable @SerialName("sunnah") data object SunnahHub : KhushuDeepLink
    @Serializable @SerialName("dua") data class Dua(val subcategory: String, val duaId: Int = 0) : KhushuDeepLink
    @Serializable @SerialName("dua_hub") data object DuaHub : KhushuDeepLink
    @Serializable @SerialName("article") data class Article(val articleId: Int) : KhushuDeepLink
    @Serializable @SerialName("curated") data class CuratedEntry(val kind: String, val entryId: String) : KhushuDeepLink
    @Serializable @SerialName("read_tab") data class ReadTab(val sectionId: String) : KhushuDeepLink
    @Serializable @SerialName("calendar") data class Calendar(val itemId: String? = null, val epochDay: Long? = null) : KhushuDeepLink
    @Serializable @SerialName("ar_moon") data class ArMoonSighting(val dateIso: String) : KhushuDeepLink
    @Serializable @SerialName("tasbih") data class Tasbih(val setId: String? = null) : KhushuDeepLink
    @Serializable @SerialName("notif_settings") data object NotificationSettings : KhushuDeepLink
}

object KhushuDeepLinkCodec {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        classDiscriminator = "kind"
    }

    fun encode(link: KhushuDeepLink): String = json.encodeToString(KhushuDeepLink.serializer(), link)

    fun decode(raw: String?): KhushuDeepLink? {
        if (raw.isNullOrBlank()) return null
        return runCatching { json.decodeFromString(KhushuDeepLink.serializer(), raw) }.getOrNull()
    }
}

/**
 * Pure text specification resolved into localized strings or live corpus content
 * on the host at fire time (keeps orchestrator Android/Resource-free).
 */
@Serializable
sealed interface NotificationTextSpec {
    @Serializable @SerialName("tpl") data class Template(val key: String, val args: List<String> = emptyList()) : NotificationTextSpec
    @Serializable @SerialName("lit") data class Literal(val text: String) : NotificationTextSpec
    @Serializable @SerialName("hyb") data class Hybrid(
        val key: String,
        val fallback: String,
        val args: List<String> = emptyList(),
    ) : NotificationTextSpec
}

/** Shared template keys between [NotificationPlanner] and host string resolution. */
object NotificationTemplateKeys {
    const val PRAYER_AT_TIME_TITLE = "prayer.at_time.title"
    const val PRAYER_AT_TIME_BODY = "prayer.at_time.body"
    const val PRAYER_PRE_TITLE = "prayer.pre.title"
    const val PRAYER_PRE_BODY = "prayer.pre.body"
    const val PRAYER_SUHOOR_TITLE = "prayer.suhoor.title"
    const val PRAYER_SUHOOR_BODY = "prayer.suhoor.body"
    const val PRAYER_IFTAR_TITLE = "prayer.iftar.title"
    const val PRAYER_IFTAR_BODY = "prayer.iftar.body"
    const val PRAYER_FASTING_START_TITLE = "prayer.fast_start.title"
    const val PRAYER_FASTING_START_BODY = "prayer.fast_start.body"
    const val PRAYER_FASTING_END_TITLE = "prayer.fast_end.title"
    const val PRAYER_FASTING_END_BODY = "prayer.fast_end.body"
    const val PRAYER_TRAVEL_TITLE = "prayer.travel.title"
    const val PRAYER_TRAVEL_BODY = "prayer.travel.body"
    const val PRAYER_MISSED_TITLE = "prayer.missed.title"
    const val PRAYER_MISSED_BODY = "prayer.missed.body"
    const val PRAYER_JUMUAH_TITLE = "prayer.jumuah.title"
    const val PRAYER_JUMUAH_BODY = "prayer.jumuah.body"

    const val QURAN_AOTD_TITLE = "quran.aotd.title"
    const val QURAN_AOTD_BODY = "quran.aotd.body"
    const val QURAN_RESUME_TITLE = "quran.resume.title"
    const val QURAN_RESUME_BODY = "quran.resume.body"
    const val QURAN_START_TITLE = "quran.start.title"
    const val QURAN_START_BODY = "quran.start.body"
    const val RAMADAN_QURAN_TITLE = "ramadan.quran.title"
    const val RAMADAN_QURAN_BODY = "ramadan.quran.body"

    const val SUNNAH_HOTD_TITLE = "sunnah.hotd.title"
    const val SUNNAH_HOTD_BODY = "sunnah.hotd.body"
    const val SUNNAH_READ_TITLE = "sunnah.read.title"
    const val SUNNAH_READ_BODY = "sunnah.read.body"

    const val DUA_DAILY_TITLE = "dua.daily.title"
    const val DUA_DAILY_BODY = "dua.daily.body"
    const val DUA_ADAPTIVE_TITLE = "dua.adaptive.title"
    const val DUA_ADAPTIVE_BODY = "dua.adaptive.body"

    const val CALENDAR_NEW_MONTH_TITLE = "calendar.new_month.title"
    const val CALENDAR_NEW_MONTH_BODY = "calendar.new_month.body"
    const val CALENDAR_END_MONTH_TITLE = "calendar.end_month.title"
    const val CALENDAR_END_MONTH_BODY = "calendar.end_month.body"
    const val CALENDAR_EVENT_TITLE = "calendar.event.title"
    const val CALENDAR_EVENT_BODY = "calendar.event.body"

    const val MOON_SIGHTING_TITLE = "moon.sighting.title"
    const val MOON_SIGHTING_BODY = "moon.sighting.body"

    const val STREAK_TITLE = "streak.maintain.title"
    const val STREAK_BODY = "streak.maintain.body"
    const val FOR_YOU_TITLE = "for_you.digest.title"
    const val FOR_YOU_BODY = "for_you.digest.body"
    const val READABLE_ALIGNED_TITLE = "readable.aligned.title"
    const val READABLE_ALIGNED_BODY = "readable.aligned.body"
}

/** Actions the Android dispatcher may expose on a notification. */
@Serializable
enum class NotificationActionKind {
    MARK_PRAYED,
    STOP_ADHAN,
    BOOKMARK,
    SNOOZE_15M,
    OPEN_AR,
}

/** Fire-time condition evaluated by the host right before showing the alert. */
@Serializable
sealed interface FireCondition {
    @Serializable @SerialName("always") data object Always : FireCondition
    @Serializable @SerialName("prayer_unticked") data class PrayerUnticked(val epochDay: Long, val prayerId: String) : FireCondition
    @Serializable @SerialName("quran_not_read_today") data class QuranNotReadToday(val epochDay: Long) : FireCondition
    @Serializable @SerialName("streak_incomplete_today") data class StreakIncompleteToday(val epochDay: Long) : FireCondition
}

/** Single precomputed notification entry produced by [NotificationNamespace.planWindow]. */
data class PlannedNotification(
    val stableId: String,
    val dedupKey: String,
    val collapseKey: String,
    val category: NotificationCategory,
    val channelKey: NotificationChannelKey,
    val deliveryTier: DeliveryTier,
    val triggerAt: Instant,
    val windowEnd: Instant? = null,
    val priority: NotificationPriority = NotificationPriority.DEFAULT,
    val soundSpec: NotificationSoundSpec = NotificationSoundSpec(),
    val title: NotificationTextSpec,
    val body: NotificationTextSpec,
    val deepLink: KhushuDeepLink,
    val actions: List<NotificationActionKind> = emptyList(),
    val condition: FireCondition = FireCondition.Always,
    val metadata: Map<String, String> = emptyMap(),
)

data class NotificationSchedulePlan(
    val generatedAt: Instant,
    val horizonEnd: Instant,
    val items: List<PlannedNotification>,
)

/** Per-prayer rule supplied by the host preferences layer. */
data class PrayerAlarmRule(
    val prayerId: String,
    val enabled: Boolean,
    val atTimeEnabled: Boolean = true,
    val prePrayerEnabled: Boolean = false,
    val leadMinutes: Int = 10,
    val repeatDaily: Boolean = true,
    /** java.time.DayOfWeek values 1..7. */
    val weekdays: Set<Int> = (1..7).toSet(),
    val sound: NotificationSoundSpec = NotificationSoundSpec(),
    val alarmClockMode: Boolean = false,
)

data class PrayerModeInput(
    val fasting: Boolean = false,
    val travel: Boolean = false,
    val excused: Boolean = false,
    val suhoorLeadMinutes: Int = 15,
    val iftarLeadMinutes: Int = 10,
    val missedPrayerReminderEnabled: Boolean = false,
    val missedPrayerMinutesBeforeEnd: Int = 20,
    val ticksByEpochDay: Map<Long, Map<String, Boolean>> = emptyMap(),
)

data class ReadingReminderRules(
    val dailyAyahEnabled: Boolean = false,
    val dailyAyahTime: LocalTime = LocalTime.of(8, 0),
    val quranResumeEnabled: Boolean = false,
    val quranResumeTime: LocalTime = LocalTime.of(20, 30),
    val quranStartSurahEnabled: Boolean = false,
    val quranStartSurahTime: LocalTime = LocalTime.of(9, 0),
    val ramadanQuranEnabled: Boolean = true,
    val ramadanQuranTime: LocalTime = LocalTime.of(17, 0),
    val dailyHadithEnabled: Boolean = false,
    val dailyHadithTime: LocalTime = LocalTime.of(9, 30),
    val sunnahReadingEnabled: Boolean = false,
    val sunnahReadingTime: LocalTime = LocalTime.of(18, 30),
    val dailyDuaEnabled: Boolean = false,
    val dailyDuaTime: LocalTime = LocalTime.of(7, 30),
    val adaptiveMorningDuaEnabled: Boolean = false,
    val adaptiveEveningDuaEnabled: Boolean = false,
    val adaptiveBeforeSleepDuaEnabled: Boolean = false,
    val adaptiveTahajjudDuaEnabled: Boolean = false,
    val alignedReadableEnabled: Boolean = false,
    val alignedReadableTime: LocalTime = LocalTime.of(19, 30),
    val forYouDigestEnabled: Boolean = false,
    val forYouDigestTime: LocalTime = LocalTime.of(20, 0),
    val jumuahReminderEnabled: Boolean = true,
    val jumuahTime: LocalTime = LocalTime.of(10, 0),
    val streakReminderEnabled: Boolean = false,
    val streakReminderTime: LocalTime = LocalTime.of(21, 0),
)

data class CalendarNotificationRules(
    val newMonthStartEnabled: Boolean = true,
    val newMonthTime: LocalTime = LocalTime.of(8, 30),
    val endOfMonthEnabled: Boolean = true,
    val endOfMonthTime: LocalTime = LocalTime.of(19, 0),
    val monthlyDigestEnabled: Boolean = true,
    val eventOnDateEnabled: Boolean = true,
    val eventOnDateTime: LocalTime = LocalTime.of(9, 0),
    val moonSightingEnabled: Boolean = true,
    val moonSightingAllMonths: Boolean = false,
    val moonSightingLeadMinutes: Int = 20,
)

data class QuietHoursConfig(
    val enabled: Boolean = false,
    val start: LocalTime = LocalTime.of(23, 0),
    val end: LocalTime = LocalTime.of(5, 0),
    val allowPrayersDuringQuietHours: Boolean = true,
    val allowMoonSightingDuringQuietHours: Boolean = false,
)

/** Summary of user reading & streak state passed in by the host. */
data class ObservanceSummary(
    val maxStreakDays: Int = 0,
    val completedTodayAny: Boolean = false,
    val readTodayQuran: Boolean = false,
    val continueQuranSurah: Int? = null,
    val continueQuranAyah: Int? = null,
    val khatmProgressPercent: Int? = null,
)

/** Extension seam for the future Recommendation Engine (Phase 2). */
data class RecommendationCueContext(
    val date: LocalDate,
    val hijriDate: HijriDate,
    val eventsToday: List<String>,
    val preferredTopics: List<String> = emptyList(),
)

data class RecommendationCue(
    val domain: String,
    val title: String,
    val subtitle: String,
    val deepLink: KhushuDeepLink,
)

fun interface RecommendationCueProvider {
    suspend fun pickCue(context: RecommendationCueContext): RecommendationCue?
}

data class NotificationPlanRequest(
    val now: Instant,
    val horizonHours: Int = 36,
    val location: Location,
    val zoneId: ZoneId,
    val daySettings: DaySettings = DaySettings(),
    val calendarConfig: CalendarConfiguration = CalendarConfiguration(
        primary = CalendarConfiguration.Side.HIJRI,
    ),
    val calendarParams: CalendarParams = CalendarParams(),
    val prayerRules: Map<String, PrayerAlarmRule> = emptyMap(),
    val prayerMode: PrayerModeInput = PrayerModeInput(),
    val readingRules: ReadingReminderRules = ReadingReminderRules(),
    val calendarRules: CalendarNotificationRules = CalendarNotificationRules(),
    val quietHours: QuietHoursConfig = QuietHoursConfig(),
    val observance: ObservanceSummary = ObservanceSummary(),
    val preferredTopics: List<String> = emptyList(),
    val cueProvider: RecommendationCueProvider? = null,
) {
    init {
        require(horizonHours in 1..168) { "horizonHours must be 1..168" }
    }
}

/**
 * Transport-agnostic remote push payload (future FCM / UnifiedPush extension).
 * Any future server payload decodes into this envelope and routes straight through
 * the host NotificationDispatcher and KhushuDeepLink router.
 */
@Serializable
data class PushEnvelope(
    val id: String,
    val dedupKey: String? = null,
    val collapseKey: String? = null,
    val category: NotificationCategory = NotificationCategory.SYSTEM,
    val title: String,
    val body: String,
    val deepLink: KhushuDeepLink = KhushuDeepLink.Home,
    val priority: NotificationPriority = NotificationPriority.DEFAULT,
    val ttlSeconds: Long? = null,
    val sentAtEpochMs: Long? = null,
    val metadata: Map<String, String> = emptyMap(),
) {
    fun toPlannedNotification(now: Instant): PlannedNotification {
        val channel = when (category) {
            NotificationCategory.PRAYER -> NotificationChannelKey.PRAYERS_HIGH
            NotificationCategory.PRE_PRAYER -> NotificationChannelKey.PRAYERS_PRE
            NotificationCategory.MISSED_PRAYER, NotificationCategory.STREAK -> NotificationChannelKey.STREAKS
            NotificationCategory.QURAN, NotificationCategory.RAMADAN -> NotificationChannelKey.QURAN
            NotificationCategory.SUNNAH -> NotificationChannelKey.SUNNAH
            NotificationCategory.DUA -> NotificationChannelKey.DUA
            NotificationCategory.FOR_YOU, NotificationCategory.READABLE -> NotificationChannelKey.FOR_YOU
            NotificationCategory.CALENDAR -> NotificationChannelKey.CALENDAR_ISLAMIC
            NotificationCategory.MOON_SIGHTING -> NotificationChannelKey.MOON_SIGHTING
            NotificationCategory.SYSTEM -> NotificationChannelKey.SYSTEM
        }
        return PlannedNotification(
            stableId = "push:$id",
            dedupKey = dedupKey ?: "push:$id",
            collapseKey = collapseKey ?: "push:$id",
            category = category,
            channelKey = channel,
            deliveryTier = DeliveryTier.PASSIVE,
            triggerAt = now,
            priority = priority,
            title = NotificationTextSpec.Literal(title),
            body = NotificationTextSpec.Literal(body),
            deepLink = deepLink,
            metadata = metadata,
        )
    }
}

object PushEnvelopeCodec {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        classDiscriminator = "kind"
    }

    fun encode(envelope: PushEnvelope): String = json.encodeToString(PushEnvelope.serializer(), envelope)

    fun decode(raw: String?): PushEnvelope? {
        if (raw.isNullOrBlank()) return null
        return runCatching { json.decodeFromString(PushEnvelope.serializer(), raw) }.getOrNull()
    }
}
