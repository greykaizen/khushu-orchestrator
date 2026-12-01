package com.khushu.orchestrator

import com.khushu.engine.zakat.Zakat
import com.khushu.engine.zakat.ZakatRules
import com.khushu.orchestrator.config.CalendarConfiguration
import com.khushu.orchestrator.config.DebtTreatment
import com.khushu.orchestrator.config.FitrPaymentMode
import com.khushu.orchestrator.config.FitranaResult
import com.khushu.orchestrator.config.HawlFacts
import com.khushu.orchestrator.config.HawlPeriod
import com.khushu.orchestrator.config.Irrigation
import com.khushu.orchestrator.config.JewelryValuationBasis
import com.khushu.orchestrator.config.LivestockDue
import com.khushu.orchestrator.config.LivestockSchedule
import com.khushu.orchestrator.config.MetalWeightUnit
import com.khushu.orchestrator.config.MixedIrrigationRule
import com.khushu.orchestrator.config.UshrAssessment
import com.khushu.orchestrator.config.UshrIrrigationKind
import com.khushu.orchestrator.config.UshrNisabPolicy
import com.khushu.orchestrator.config.ZakatAssets
import com.khushu.orchestrator.config.ZakatMadhab
import com.khushu.orchestrator.config.ZakatMadhabDefaults
import com.khushu.orchestrator.config.ZakatParams
import com.khushu.orchestrator.config.ZakatResult
import com.khushu.orchestrator.config.ZakatSpecies
import java.time.LocalDate
import kotlin.math.roundToLong

/**
 * Zakat computation & composition surface — pure orchestration over the engine's
 * `ZakatApi` plus composites that thread [CalendarConfiguration] hijri offsets
 * into Hawl progress and assemble multi-category annual Zakat reports.
 */
class ZakatNamespace internal constructor(private val o: KhushuOrchestrator) {

    fun rate(): Double = Zakat.RATE

    fun saKg(madhab: ZakatMadhab): Double =
        if (madhab == ZakatMadhab.HANAFI) Zakat.SA_KG_HANAFI else Zakat.SA_KG_MAJORITY

    fun fiveWasaqKg(): Double = ZakatRules.FIVE_WASAQ_KG

    fun rikazRate(): Double = ZakatRules.RIKAZ_RATE

    fun defaultDebtTreatment(madhab: ZakatMadhab): DebtTreatment =
        ZakatMadhabDefaults.debtTreatment(madhab)

    fun defaultJewelryBasis(madhab: ZakatMadhab): JewelryValuationBasis =
        ZakatMadhabDefaults.jewelryValuationBasis(madhab)

    fun mal(assets: ZakatAssets, params: ZakatParams = ZakatParams()): ZakatResult =
        o.engine.zakat.mal(assets, params)

    fun fitrana(
        dependents: Int,
        pricePerKg: Double,
        madhab: ZakatMadhab = ZakatMadhab.HANAFI,
        mode: FitrPaymentMode = FitrPaymentMode.FOOD,
    ): FitranaResult = o.engine.zakat.fitrana(dependents, pricePerKg, madhab, mode)

    fun hawlPeriod(ownershipStart: LocalDate, offsetDays: Int = 0): HawlPeriod =
        o.engine.zakat.hawlPeriod(ownershipStart, offsetDays)

    fun hawlFacts(ownershipStart: LocalDate, today: LocalDate, offsetDays: Int = 0): HawlFacts =
        o.engine.zakat.hawlFacts(ownershipStart, today, offsetDays)

    /** Composes [hawlFacts] with the host's [CalendarConfiguration.hijriOffsetDays]. */
    fun hawlFacts(
        ownershipStart: LocalDate,
        today: LocalDate,
        calendarConfig: CalendarConfiguration,
    ): HawlFacts = o.engine.zakat.hawlFacts(ownershipStart, today, calendarConfig.hijriOffsetDays)

    fun livestockSchedule(kind: ZakatSpecies): LivestockSchedule =
        o.engine.zakat.livestockSchedule(kind)

    fun livestockDue(kind: ZakatSpecies, count: Int): LivestockDue? =
        o.engine.zakat.livestockDue(kind, count)

    fun livestockNisab(kind: ZakatSpecies): Int =
        o.engine.zakat.livestockNisab(kind)

    fun ushrRate(irrigation: Irrigation): Double =
        o.engine.zakat.ushrRate(irrigation)

    fun ushrDue(harvestValue: Double, irrigation: Irrigation): Double =
        o.engine.zakat.ushrDue(harvestValue, irrigation)

    fun ushrRate(rule: MixedIrrigationRule, artificialShare: Double): Double =
        o.engine.zakat.ushrRate(rule, artificialShare)

    fun ushrDue(harvestValue: Double, rule: MixedIrrigationRule, artificialShare: Double): Double =
        o.engine.zakat.ushrDue(harvestValue, rule, artificialShare)

    fun ushrNisabReached(harvestKg: Double, policy: UshrNisabPolicy): Boolean =
        o.engine.zakat.ushrNisabReached(harvestKg, policy)

    fun ushrAssessment(
        harvestKg: Double,
        harvestValue: Double,
        irrigationKind: UshrIrrigationKind,
        nisabPolicy: UshrNisabPolicy = UshrNisabPolicy.FIVE_WASAQ,
        mixedRule: MixedIrrigationRule = MixedIrrigationRule.PREDOMINANT,
        artificialShare: Double = 0.5,
    ): UshrAssessment = o.engine.zakat.ushrAssessment(
        harvestKg = harvestKg,
        harvestValue = harvestValue,
        irrigationKind = irrigationKind,
        nisabPolicy = nisabPolicy,
        mixedRule = mixedRule,
        artificialShare = artificialShare,
    )

    fun rikazDue(treasureValue: Double): Double =
        o.engine.zakat.rikazDue(treasureValue)

    fun pureGoldGrams(
        k24Grams: Double = 0.0,
        k22Grams: Double = 0.0,
        k21Grams: Double = 0.0,
        k18Grams: Double = 0.0,
        k14Grams: Double = 0.0,
    ): Double = o.engine.zakat.pureGoldGrams(k24Grams, k22Grams, k21Grams, k18Grams, k14Grams)

    fun toGrams(weight: Double, unit: MetalWeightUnit): Double =
        o.engine.zakat.toGrams(weight, unit)

    fun pricePerGram(pricePerUnit: Double, unit: MetalWeightUnit): Double =
        o.engine.zakat.pricePerGram(pricePerUnit, unit)

    /**
     * Unified annual Zakat composite: combines monetary Zakat al-Mal (with
     * optional calendar-aware Hawl progress overriding [ZakatParams.hawlComplete]),
     * optional Zakat al-Fitr, agricultural 'Ushr, livestock obligations, and Rikaz.
     */
    fun annualOverview(
        assets: ZakatAssets,
        params: ZakatParams,
        today: LocalDate,
        hawlOwnershipStart: LocalDate? = null,
        calendarConfig: CalendarConfiguration? = null,
        fitranaInput: FitranaInput? = null,
        ushrInput: UshrInput? = null,
        livestockInput: LivestockInput? = null,
        rikazValue: Double = 0.0,
    ): ZakatOverview {
        val offsetDays = calendarConfig?.hijriOffsetDays ?: 0
        val hawl = if (hawlOwnershipStart != null && !today.isBefore(hawlOwnershipStart)) {
            hawlFacts(hawlOwnershipStart, today, offsetDays)
        } else null
        val effectiveParams = if (hawl != null) {
            params.copy(hawlComplete = hawl.complete)
        } else {
            params
        }
        val malResult = mal(assets, effectiveParams)
        val fitranaResult = fitranaInput?.takeIf { it.dependents > 0 && it.pricePerKg > 0.0 }?.let {
            fitrana(it.dependents, it.pricePerKg, params.madhab, it.mode)
        }
        val ushrResult = ushrInput?.takeIf { it.harvestKg > 0.0 || it.harvestValue > 0.0 }?.let {
            ushrAssessment(
                harvestKg = it.harvestKg,
                harvestValue = it.harvestValue,
                irrigationKind = it.irrigationKind,
                nisabPolicy = it.nisabPolicy,
                mixedRule = it.mixedRule,
                artificialShare = it.artificialShare,
            )
        }
        val livestockList = buildList {
            livestockInput?.let { l ->
                if (l.camels > 0) livestockDue(ZakatSpecies.CAMELS, l.camels)?.let(::add)
                if (l.cattle > 0) livestockDue(ZakatSpecies.CATTLE, l.cattle)?.let(::add)
                if (l.sheepOrGoats > 0) livestockDue(ZakatSpecies.SHEEP_OR_GOATS, l.sheepOrGoats)?.let(::add)
            }
        }
        val rikaz = if (rikazValue > 0.0) rikazDue(rikazValue) else 0.0
        val total = round2(
            malResult.zakatDue +
                (fitranaResult?.totalForHousehold ?: 0.0) +
                (ushrResult?.ushrDue ?: 0.0) +
                rikaz,
        )
        val notes = buildList {
            addAll(malResult.notes)
            if (hawlOwnershipStart != null && today.isBefore(hawlOwnershipStart)) {
                add("hawl start date ($hawlOwnershipStart) is after assessed date ($today)")
            } else if (hawl != null && hawl.period.snappedDays > 0) {
                add("hawl hijri anniversary snapped back ${hawl.period.snappedDays} day(s) for shorter lunar month")
            }
            fitranaResult?.notes?.let(::addAll)
            ushrResult?.notes?.let(::addAll)
            livestockList.forEach { due ->
                due.reviewReason?.let { add("${due.species.name.lowercase()}: $it") }
            }
        }.distinct()
        val reviewNeeded = (ushrResult?.requiresScholarReview == true) ||
            livestockList.any { it.requiresScholarReview }
        return ZakatOverview(
            mal = malResult,
            hawl = hawl,
            fitrana = fitranaResult,
            ushr = ushrResult,
            livestock = livestockList,
            rikazDue = round2(rikaz),
            totalMonetaryDue = total,
            requiresScholarReview = reviewNeeded,
            notes = notes,
        )
    }

    private fun round2(v: Double): Double = (v * 100).roundToLong() / 100.0
}

data class FitranaInput(
    val dependents: Int,
    val pricePerKg: Double,
    val mode: FitrPaymentMode = FitrPaymentMode.FOOD,
)

data class UshrInput(
    val harvestKg: Double,
    val harvestValue: Double,
    val irrigationKind: UshrIrrigationKind,
    val nisabPolicy: UshrNisabPolicy = UshrNisabPolicy.FIVE_WASAQ,
    val mixedRule: MixedIrrigationRule = MixedIrrigationRule.PREDOMINANT,
    val artificialShare: Double = 0.5,
)

data class LivestockInput(
    val camels: Int = 0,
    val cattle: Int = 0,
    val sheepOrGoats: Int = 0,
)

data class ZakatOverview(
    val mal: ZakatResult,
    val hawl: HawlFacts?,
    val fitrana: FitranaResult?,
    val ushr: UshrAssessment?,
    val livestock: List<LivestockDue>,
    val rikazDue: Double,
    val totalMonetaryDue: Double,
    val requiresScholarReview: Boolean,
    val notes: List<String>,
)
