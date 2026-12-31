package com.iosflow.monitor

import com.iosflow.monitor.data.AppTrafficRankingHelper
import com.iosflow.monitor.data.DeviceDailyTraffic
import com.iosflow.monitor.data.DeviceTrafficTracker
import com.iosflow.monitor.data.FlowCalculator
import com.iosflow.monitor.data.FlowStorage
import com.iosflow.monitor.data.FlowStorageJsonCodec
import com.iosflow.monitor.model.Carrier
import com.iosflow.monitor.model.DailyFlowStat
import com.iosflow.monitor.model.FlowHistoryEntry
import com.iosflow.monitor.model.FlowSnapshot
import java.time.LocalDate
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DailyTrafficTest {
    private val today = "2026-12-31"
    private val yesterday = "2026-12-30"
    private val noon = LocalDate.parse(today).atTime(12, 0).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
    private val poll = FlowHistoryEntry(noon, 31000.0, 21008.0, 9992.0, 0.0, 8.0, 96.0, 512.0, 1000.0, 61)
    private val history = mapOf("a" to listOf(poll))
    private val day = DailyFlowStat(today, 8.0, 96.0, 21008.0, 9992.0, 2)
    private val largeDay = DailyFlowStat(yesterday, 21504.0, 61440.0, 21504.0, 61440.0, 60)
    private val device = DeviceDailyTraffic(today, 1024L * 1024 * 1024, 0L)

    @Test
    fun oldInstallWithoutLedgerMigratesOnce() {
        val migrated = FlowStorage.restoreDailyStats(null, history)
        assertEquals(listOf(day.copy(sampleCount = 1)), migrated["a"])
        assertEquals(migrated, FlowStorage.restoreDailyStats(migrated, history))
    }

    @Test
    fun clearingOneOrAllAccountsSurvivesReloadWithPollHistory() {
        val other = mapOf("b" to listOf(day))
        val saved = FlowStorageJsonCodec.parseDailyStatsMap(FlowStorageJsonCodec.serializeDailyStats(other))
        assertEquals(other, FlowStorage.restoreDailyStats(saved, history))
        val cleared = FlowStorageJsonCodec.parseDailyStatsMap("{}")
        assertTrue(FlowStorage.restoreDailyStats(cleared, history).isEmpty())
    }

    @Test
    fun multiPollDailyTotalCanExceedSinglePollLimits() {
        val saved = mapOf("a" to listOf(day.copy(dateKey = "2026-12-29"), largeDay, day))
        assertEquals(saved, FlowStorage.restoreDailyStats(saved, history))
        assertEquals(saved, FlowStorage.restoreDailyStats(saved, emptyMap()))
    }

    @Test
    fun invalidSinglePollRepairsOnlyAffectedDayAndCategory() {
        val corrupt = day.copy(domesticDeltaMb = 276900.0, freeDeltaMb = 320.0, sampleCount = 1)
        val restored = FlowStorage.restoreDailyStats(mapOf("a" to listOf(largeDay, corrupt)), history)
        assertEquals(listOf(largeDay, corrupt.copy(domesticDeltaMb = 8.0)), restored["a"])
    }

    @Test
    fun noComparisonWithMissingStaleOrInsufficientData() {
        assertNull(DeviceTrafficTracker.compareToday(today, device, null))
        assertNull(DeviceTrafficTracker.compareToday(today, device, largeDay))
        assertNull(DeviceTrafficTracker.compareToday(today, device.copy(dateKey = yesterday), day))
        assertNull(DeviceTrafficTracker.compareToday(today, device.copy(cellularBytes = 0), day))
        assertNull(DeviceTrafficTracker.compareToday(today, device, day.copy(domesticDeltaMb = Double.NaN)))
        val baseline = day.copy(domesticDeltaMb = 0.0, freeDeltaMb = 0.0, sampleCount = 1)
        assertNull(DeviceTrafficTracker.compareToday(today, device, baseline))
    }

    @Test
    fun comparisonUsesDailyJumpAndAcceptsMeasuredZero() {
        val result = DeviceTrafficTracker.compareToday(today, device, day)!!
        assertEquals(99.21875, result.realFreeRatePct, 0.00001)
        val zero = DeviceTrafficTracker.compareToday(today, device, day.copy(domesticDeltaMb = 0.0))!!
        assertEquals(100.0, zero.realFreeRatePct, 0.00001)
    }

    @Test
    fun sameBootRollbackAndUnavailableSamplesDoNotDoubleCount() {
        var mark = 8_000_000L
        var sum = 0L
        for (value in listOf(7_999_990L, -1L, 8_000_000L, 8_000_150L)) {
            val sample = DeviceTrafficTracker.advanceCounter(mark, value, rebooted = false)
            sum += sample.delta
            mark = sample.mark
        }
        assertEquals(150L, sum)
        assertEquals(8_000_150L, mark)
        assertEquals(0L, DeviceTrafficTracker.advanceCounter(-1, 1000, rebooted = false).delta)
    }

    @Test
    fun rebootUsesEntireNewCounterEvenWhenAlreadyHigher() {
        assertEquals(200L, DeviceTrafficTracker.advanceCounter(100, 200, rebooted = true).delta)
        assertEquals(50L, DeviceTrafficTracker.advanceCounter(100, 50, rebooted = true).delta)
        assertEquals(50L, DeviceTrafficTracker.advanceCounter(100, 50, rebooted = null).delta)
    }

    @Test
    fun rankingIncludesSmallAndOffscreenAppsInShare() {
        val rows = AppTrafficRankingHelper.rankUsage(
            mapOf(1 to 40_000L, 2 to 30_000L, 3 to 10_000L), mapOf(1 to 20_000L), limit = 1
        )
        assertEquals(1, rows.single().uid)
        assertEquals(0.60f, rows.single().shareFraction, 0.0001f)
    }

    @Test
    fun rankingIncludesUploadsAndDoesNotInflateSmallShares() {
        val rows = AppTrafficRankingHelper.rankUsage(
            mapOf(1 to 9_980_000L), mapOf(2 to 20_000L), limit = 18
        )
        assertEquals(listOf(1, 2), rows.map { it.uid })
        assertEquals(0.002f, rows.last().shareFraction, 0.00001f)
        assertTrue(AppTrafficRankingHelper.rankUsage(emptyMap(), emptyMap(), 18).isEmpty())
    }

    @Test
    fun noLedgerDoesNotPredictZeroJump() {
        val snapshot = FlowSnapshot("a", Carrier.UNICOM, "套餐", noon, 0.0, 100.0, 100.0,
            0.0, 100.0, 0.0, 0.0, 0.0, emptyList())
        val text = FlowCalculator.buildCycleForecastSummary(snapshot, 1, emptyList(), daysLeftOverride = 2)
        assertFalse(text.contains("零跳点"))
        assertTrue(text.contains("日均可用 50.0M"))
    }
}
