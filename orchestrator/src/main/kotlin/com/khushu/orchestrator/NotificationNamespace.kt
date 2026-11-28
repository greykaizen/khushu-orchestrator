package com.khushu.orchestrator

/**
 * Pure notification orchestration surface — computes a deterministic rolling
 * schedule window over the cached [DayModel], Hijri calendar, hilal visibility,
 * and observance facts.
 *
 * Host apps pass user preferences + OS capabilities and execute the returned
 * [NotificationSchedulePlan] via Android AlarmManager / WorkManager / channels.
 */
class NotificationNamespace internal constructor(private val o: KhushuOrchestrator) {

    /** Precompute all notifications within `[request.now, request.now + request.horizonHours]`. */
    suspend fun planWindow(request: NotificationPlanRequest): NotificationSchedulePlan =
        NotificationPlanner.planWindow(o, request)

    /** Decode a future FCM / UnifiedPush payload into a transport-agnostic [PushEnvelope]. */
    fun parsePushEnvelope(rawJson: String?): PushEnvelope? = PushEnvelopeCodec.decode(rawJson)

    /** Encode a [PushEnvelope] to JSON (useful for fixtures and future server tooling). */
    fun encodePushEnvelope(envelope: PushEnvelope): String = PushEnvelopeCodec.encode(envelope)

    /** Decode a serialized [KhushuDeepLink] carried in an Android intent or push payload. */
    fun parseDeepLink(rawJson: String?): KhushuDeepLink? = KhushuDeepLinkCodec.decode(rawJson)

    /** Encode a [KhushuDeepLink] for intent extras or storage. */
    fun encodeDeepLink(link: KhushuDeepLink): String = KhushuDeepLinkCodec.encode(link)
}
