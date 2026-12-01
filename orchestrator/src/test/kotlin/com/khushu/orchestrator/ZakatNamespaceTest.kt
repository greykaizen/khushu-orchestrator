package com.khushu.orchestrator

import com.khushu.orchestrator.config.CalendarConfiguration
import com.khushu.orchestrator.config.CalendarSide
import com.khushu.orchestrator.config.FitrPaymentMode
import com.khushu.orchestrator.config.MetalWeightUnit
import com.khushu.orchestrator.config.MixedIrrigationRule
import com.khushu.orchestrator.config.NisabSource
import com.khushu.orchestrator.config.ShareHolding
import com.khushu.orchestrator.config.ShareIntent
import com.khushu.orchestrator.config.UshrIrrigationKind
import com.khushu.orchestrator.config.UshrNisabPolicy
import com.khushu.orchestrator.config.ZakatAssets
import com.khushu.orchestrator.config.ZakatMadhab
import com.khushu.orchestrator.config.ZakatParams
import com.khushu.orchestrator.config.ZakatSpecies
import java.time.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class ZakatNamespaceTest {

    private val orch = KhushuOrchestrator(fetcher = null)

    @Test
    fun annualOverviewComposesMalHawlFitranaUshrLivestockAndRikaz() {
        val today = LocalDate.of(2026, 3, 20)
        val ownershipStart = LocalDate.of(2025, 3, 1) // 1 Ramadan 1446 -> completed by 2026-03-20
        val overview = orch.zakat.annualOverview(
            assets = ZakatAssets(
                cash = 10_000.0,
                goldGrams = orch.zakat.pureGoldGrams(k22Grams = 10.0),
                goldPricePerGram = 80.0,
                silverPricePerGram = 1.0,
                shareHoldings = listOf(
                    ShareHolding(shares = 10, marketValue = 2_000.0, intent = ShareIntent.LONG_TERM, zakatablePortionFraction = 0.5),
                ),
            ),
            params = ZakatParams(
                madhab = ZakatMadhab.HANAFI,
                nisabSource = NisabSource.SILVER,
                hawlComplete = false, // overridden by completed hawlOwnershipStart
            ),
            today = today,
            hawlOwnershipStart = ownershipStart,
            calendarConfig = CalendarConfiguration(
                primary = CalendarSide.GREGORIAN,
                secondary = CalendarSide.HIJRI,
                hijriOffsetDays = 0,
            ),
            fitranaInput = FitranaInput(dependents = 4, pricePerKg = 2.5, mode = FitrPaymentMode.CASH_EQUIVALENT),
            ushrInput = UshrInput(
                harvestKg = 1_000.0,
                harvestValue = 2_000.0,
                irrigationKind = UshrIrrigationKind.MIXED,
                nisabPolicy = UshrNisabPolicy.FIVE_WASAQ,
                mixedRule = MixedIrrigationRule.PROPORTIONAL,
                artificialShare = 0.5,
            ),
            livestockInput = LivestockInput(camels = 130, cattle = 40, sheepOrGoats = 80),
            rikazValue = 1_000.0,
        )

        assertNotNull(overview.hawl)
        assertTrue(overview.hawl.complete)
        assertTrue(overview.mal.hawlComplete)
        // Mal: 10000 + 9.16*80 (732.8) + 1000 = 11732.8 -> 2.5% = 293.32
        assertEquals(293.32, overview.mal.zakatDue, 0.01)
        // Fitrana: 4 * 3.0 * 2.5 = 30.0
        assertEquals(30.0, overview.fitrana!!.totalForHousehold, 0.01)
        // Ushr: 2000 * 0.075 = 150.0
        assertEquals(150.0, overview.ushr!!.ushrDue, 0.01)
        // Rikaz: 1000 * 0.20 = 200.0
        assertEquals(200.0, overview.rikazDue, 0.01)
        assertEquals(293.32 + 30.0 + 150.0 + 200.0, overview.totalMonetaryDue, 0.01)
        assertEquals(3, overview.livestock.size)
        assertEquals(3, overview.livestock.first { it.species == ZakatSpecies.CAMELS }.headcountDue)
        assertEquals(1, overview.livestock.first { it.species == ZakatSpecies.SHEEP_OR_GOATS }.headcountDue)
    }

    @Test
    fun metalHelpersConvertTroyOunceAndTolaToGramPrice() {
        val perGramFromOz = orch.zakat.pricePerGram(3110.34768, MetalWeightUnit.TROY_OUNCE)
        assertEquals(100.0, perGramFromOz, 1e-6)
        assertEquals(11.6638038, orch.zakat.toGrams(1.0, MetalWeightUnit.TOLA), 1e-6)
    }
}
