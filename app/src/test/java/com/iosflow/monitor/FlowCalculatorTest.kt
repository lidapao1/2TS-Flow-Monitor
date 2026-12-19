package com.iosflow.monitor

import com.iosflow.monitor.data.FlowCalculator
import com.iosflow.monitor.model.BucketCategory
import com.iosflow.monitor.model.Carrier
import com.iosflow.monitor.model.FlowSnapshot
import com.iosflow.monitor.model.SubPackageItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class FlowCalculatorTest {

    private fun makeSnapshot(
        accountId: String,
        time: Long,
        domUsed: Double,
        dirUsed: Double = 0.0,
        pubUsed: Double = 0.0,
        items: List<SubPackageItem> = emptyList()
    ) = FlowSnapshot(
        accountId = accountId,
        carrier = Carrier.MOBILE,
        packageName = "TestPlan",
        queryTimeMillis = time,
        totalUsedMb = domUsed + dirUsed + pubUsed,
        totalRemainMb = 1000.0,
        totalQuotaMb = 2000.0,
        domesticUsedMb = domUsed,
        domesticRemainMb = 1000.0,
        directUsedMb = dirUsed,
        directRemainMb = 500.0,
        publicFreeUsedMb = pubUsed,
        items = items
    )

    @Test
    fun computeDiff_calculatesPositiveJumpAndFreeDelta() {
        val base = makeSnapshot("acc1", 1000L, domUsed = 100.0, dirUsed = 200.0, pubUsed = 10.0)
        val prev = makeSnapshot("acc1", 2000L, domUsed = 112.5, dirUsed = 240.0, pubUsed = 15.0)
        val curr = makeSnapshot("acc1", 3000L, domUsed = 125.0, dirUsed = 310.0, pubUsed = 25.0)

        val diff = FlowCalculator.computeDiff(base, prev, curr)
        assertNotNull(diff)
        assertEquals(25.0, diff!!.jumpFromBaselineMb, 0.001)
        assertEquals(12.5, diff.jumpFromPreviousMb, 0.001)
        assertEquals(110.0, diff.directDeltaFromBaselineMb, 0.001)
        assertEquals(15.0, diff.publicFreeDeltaFromBaselineMb, 0.001)
    }

    @Test
    fun computeDiff_ignoresPublicFreeInJumpAndClampsDailyRentNegativeDelta() {
        val base = makeSnapshot(
            accountId = "acc1",
            time = 1000L,
            domUsed = 100.0,
            pubUsed = 20.0,
            items = listOf(
                SubPackageItem("通用包", BucketCategory.DOMESTIC, usedMb = 100.0, remainMb = 900.0, totalMb = 1000.0),
                SubPackageItem("日租包", BucketCategory.DAILY_RENT, usedMb = 500.0, remainMb = 500.0, totalMb = 1000.0),
                SubPackageItem("公免福利", BucketCategory.PUBLIC_FREE, usedMb = 20.0, remainMb = 80.0, totalMb = 100.0)
            )
        )
        val curr = makeSnapshot(
            accountId = "acc1",
            time = 2000L,
            domUsed = 100.0001,
            pubUsed = 150.0,
            items = listOf(
                SubPackageItem("通用包", BucketCategory.DOMESTIC, usedMb = 100.0001, remainMb = 899.9999, totalMb = 1000.0),
                SubPackageItem("日租包", BucketCategory.DAILY_RENT, usedMb = 0.0, remainMb = 1000.0, totalMb = 1000.0),
                SubPackageItem("公免福利", BucketCategory.PUBLIC_FREE, usedMb = 150.0, remainMb = 850.0, totalMb = 1000.0)
            )
        )

        val diff = FlowCalculator.computeDiff(base, base, curr)
        assertNotNull(diff)
        assertEquals(0.0, diff!!.jumpFromBaselineMb, 0.001)
        assertEquals(130.0, diff.publicFreeDeltaFromBaselineMb, 0.001)
    }

    @Test
    fun computeDiff_returnsNullForMismatchedAccount() {
        val base = makeSnapshot("acc1", 1000L, domUsed = 100.0)
        val curr = makeSnapshot("acc2", 2000L, domUsed = 120.0)
        assertNull(FlowCalculator.computeDiff(base, base, curr))
    }

    @Test
    fun formatCompactMb_scalesMbAndGbCleanly() {
        assertEquals("0.0M", FlowCalculator.formatCompactMb(0.0))
        assertEquals("10K", FlowCalculator.formatCompactMb(0.01))
        assertEquals("141M", FlowCalculator.formatCompactMb(140.84))
        assertEquals("2.5G", FlowCalculator.formatCompactMb(2560.0))
    }

    @Test
    fun formatSignedMb_formatsPositiveAndNegativeValues() {
        assertEquals("+0.00 MB", FlowCalculator.formatSignedMb(Double.NaN))
        assertEquals("+12.50 MB", FlowCalculator.formatSignedMb(12.5))
        assertEquals("-1.50 GB", FlowCalculator.formatSignedMb(-1536.0))
    }

    @Test
    fun computeDaysLeftInBillingCycle_handlesMidMonthAndEndOfMonthResets() {
        val cal1 = java.util.Calendar.getInstance().apply { set(2026, java.util.Calendar.DECEMBER, 16) }
        assertEquals(16, FlowCalculator.computeDaysLeftInBillingCycle(1, cal1))
        assertEquals(30, FlowCalculator.computeDaysLeftInBillingCycle(15, cal1)) // (31 - 16) + 15

        val cal2 = java.util.Calendar.getInstance().apply { set(2026, java.util.Calendar.DECEMBER, 10) }
        assertEquals(5, FlowCalculator.computeDaysLeftInBillingCycle(15, cal2))
    }

    @Test
    fun computeZeroJumpStreak_countsTrailingZeroJumpPolls() {
        fun entry(idx: Int, jump: Double) = com.iosflow.monitor.model.FlowHistoryEntry(
            timestampMillis = idx * 1000L,
            totalUsedMb = 100.0,
            domesticUsedMb = 50.0,
            directUsedMb = 50.0,
            publicFreeUsedMb = 0.0,
            stepJumpMb = jump,
            stepFreeMb = 5.0,
            totalJumpMb = 10.0,
            totalFreeMb = 20.0,
            pollIndex = idx
        )
        assertEquals(0, FlowCalculator.computeZeroJumpStreak(emptyList()))
        assertEquals(3, FlowCalculator.computeZeroJumpStreak(listOf(entry(1, 0.5), entry(2, 0.0), entry(3, 0.01), entry(4, 0.0))))
        assertEquals(0, FlowCalculator.computeZeroJumpStreak(listOf(entry(1, 0.0), entry(2, 0.05))))
    }

    @Test
    fun parseDaysUntilExpiry_parsesCommonDateFormatsAndHandlesInvalid() {
        val nowCal = java.util.Calendar.getInstance().apply {
            set(2026, java.util.Calendar.DECEMBER, 16, 12, 0, 0)
            set(java.util.Calendar.MILLISECOND, 0)
        }
        assertEquals(2, FlowCalculator.parseDaysUntilExpiry("2026-12-18 23:59:59", nowCal.timeInMillis))
        assertEquals(1, FlowCalculator.parseDaysUntilExpiry("20261217235959", nowCal.timeInMillis))
        assertEquals(0, FlowCalculator.parseDaysUntilExpiry("2026.12.16", nowCal.timeInMillis))
        assertNull(FlowCalculator.parseDaysUntilExpiry("", nowCal.timeInMillis))
        assertNull(FlowCalculator.parseDaysUntilExpiry("长期有效", nowCal.timeInMillis))
    }

    @Test
    fun parseDaysUntilExpiry_handlesPastDatesCleanly() {
        val nowCal = java.util.Calendar.getInstance().apply {
            set(2026, java.util.Calendar.DECEMBER, 16, 12, 0, 0)
            set(java.util.Calendar.MILLISECOND, 0)
        }
        assertEquals(-1, FlowCalculator.parseDaysUntilExpiry("2026-12-15 23:59:59", nowCal.timeInMillis))
        assertNull(FlowCalculator.parseDaysUntilExpiry("2026-12-10", nowCal.timeInMillis))
    }

    @Test
    fun formatFunctions_handleNaNInfinityAndCompactSignedEdgeCases() {
        assertEquals("0.0 MB", FlowCalculator.formatMb(Double.NaN))
        assertEquals("0.0 MB", FlowCalculator.formatMb(Double.POSITIVE_INFINITY))
        assertEquals("+0.00M", FlowCalculator.formatCompactSignedMb(Double.NEGATIVE_INFINITY))
        assertEquals("-1.50G", FlowCalculator.formatCompactSignedMb(-1536.0))
    }

    @Test
    fun computeSubPackageDeltas_tracksPerBucketDeltaAndAggregatesFoldedTitle() {
        val base = makeSnapshot(
            accountId = "acc1",
            time = 1_000L,
            domUsed = 100.0,
            dirUsed = 200.0,
            items = listOf(
                SubPackageItem("30GB行业包", BucketCategory.DOMESTIC, usedMb = 100.0, remainMb = 900.0, totalMb = 1000.0),
                SubPackageItem("30GB行业包", BucketCategory.DOMESTIC, usedMb = 0.0, remainMb = 1000.0, totalMb = 1000.0),
                SubPackageItem("网易定向包", BucketCategory.DIRECT, usedMb = 200.0, remainMb = 800.0, totalMb = 1000.0),
                SubPackageItem("未动包", BucketCategory.DOMESTIC, usedMb = 50.0, remainMb = 50.0, totalMb = 100.0)
            )
        )
        val curr = makeSnapshot(
            accountId = "acc1",
            time = 600_000L,
            domUsed = 125.5,
            dirUsed = 350.0,
            items = listOf(
                SubPackageItem("30GB行业包", BucketCategory.DOMESTIC, usedMb = 125.5, remainMb = 874.5, totalMb = 1000.0),
                SubPackageItem("30GB行业包", BucketCategory.DOMESTIC, usedMb = 0.0, remainMb = 1000.0, totalMb = 1000.0),
                SubPackageItem("网易定向包", BucketCategory.DIRECT, usedMb = 350.0, remainMb = 650.0, totalMb = 1000.0),
                SubPackageItem("未动包", BucketCategory.DOMESTIC, usedMb = 50.005, remainMb = 49.995, totalMb = 100.0)
            )
        )
        val deltas = FlowCalculator.computeSubPackageDeltas(base, curr)
        assertEquals(25.5, FlowCalculator.lookupGroupSessionDeltaMb(deltas, BucketCategory.DOMESTIC, "30GB行业包 ×2包"), 0.001)
        assertEquals(150.0, FlowCalculator.lookupGroupSessionDeltaMb(deltas, BucketCategory.DIRECT, "网易定向包"), 0.001)
        assertEquals(0.0, FlowCalculator.lookupGroupSessionDeltaMb(deltas, BucketCategory.DOMESTIC, "未动包"), 0.001)
        assertEquals(0, FlowCalculator.computeSubPackageDeltas(base, curr.copy(accountId = "acc2")).size)
    }

    @Test
    fun computeValueBucketSessionDeltas_isolatesActivePackAcrossValueClonesAndSpillover() {
        val packTitle = "30GB行业应用流量包 · 国内通用流量"
        val packCap = 30720.0
        val baseItems = buildList {
            repeat(10) { add(SubPackageItem(packTitle, BucketCategory.DOMESTIC, usedMb = packCap, remainMb = 0.0, totalMb = packCap)) }
            add(SubPackageItem(packTitle, BucketCategory.DOMESTIC, usedMb = 12288.0, remainMb = packCap - 12288.0, totalMb = packCap))
            repeat(83) { add(SubPackageItem(packTitle, BucketCategory.DOMESTIC, usedMb = 0.0, remainMb = packCap, totalMb = packCap)) }
        }
        val activePack = SubPackageItem(packTitle, BucketCategory.DOMESTIC, usedMb = 19281.92, remainMb = packCap - 19281.92, totalMb = packCap)
        val exhaustedPacks = List(10) {
            SubPackageItem(packTitle, BucketCategory.DOMESTIC, usedMb = packCap, remainMb = 0.0, totalMb = packCap)
        }
        val unusedPacks = List(83) {
            SubPackageItem(packTitle, BucketCategory.DOMESTIC, usedMb = 0.0, remainMb = packCap, totalMb = packCap)
        }
        val currItems = unusedPacks + listOf(activePack) + exhaustedPacks

        val base = makeSnapshot(accountId = "cmcc1", time = 1_000L, domUsed = 319488.0, dirUsed = 0.0, items = baseItems)
        val curr = makeSnapshot(accountId = "cmcc1", time = 2_000L, domUsed = 326481.92, dirUsed = 0.0, items = currItems)

        val valueDeltas = FlowCalculator.computeValueBucketSessionDeltas(base, curr)
        // Simulate Compose remember(allItems) retaining distinct SubPackageItem object instances with equal values
        val cachedUiItems = currItems.map { it.copy() }
        assertEquals(1, cachedUiItems.distinct().sumOf { valueDeltas[it]?.changedItemCount ?: 0 })
        assertEquals(6993.92, valueDeltas[activePack.copy()]?.totalDeltaMb ?: 0.0, 0.01)
        assertEquals(0.0, exhaustedPacks.distinct().sumOf { valueDeltas[it]?.totalDeltaMb ?: 0.0 }, 0.001)
        assertEquals(0.0, unusedPacks.distinct().sumOf { valueDeltas[it]?.totalDeltaMb ?: 0.0 }, 0.001)
        assertEquals(1, FlowCalculator.filterChangedSubPackages(cachedUiItems, valueDeltas).size)

        // Spillover: active pack #11 finishes exhausting (+18432 MB) and pack #12 consumes +2048 MB
        val newlyExhausted = SubPackageItem(packTitle, BucketCategory.DOMESTIC, usedMb = packCap, remainMb = 0.0, totalMb = packCap)
        val spillPack = SubPackageItem(packTitle, BucketCategory.DOMESTIC, usedMb = 2048.0, remainMb = packCap - 2048.0, totalMb = packCap)
        val spillCurr = makeSnapshot(
            accountId = "cmcc1",
            time = 3_000L,
            domUsed = 339968.0,
            dirUsed = 0.0,
            items = exhaustedPacks + listOf(newlyExhausted, spillPack) + unusedPacks.drop(1)
        )
        val spillDeltas = FlowCalculator.computeValueBucketSessionDeltas(base, spillCurr)
        assertEquals(2, spillCurr.items.distinct().sumOf { spillDeltas[it]?.changedItemCount ?: 0 })
        assertEquals(2, FlowCalculator.filterChangedSubPackages(spillCurr.items, spillDeltas).size)
        assertEquals(20480.0, spillCurr.items.distinct().sumOf { spillDeltas[it]?.totalDeltaMb ?: 0.0 }, 0.01)
    }

    @Test
    fun formatSessionBurnRate_handlesShortElapsedAndComputesHourlyRate() {
        assertNull(FlowCalculator.formatSessionBurnRate(1_000L, 60_000L, 50.0)) // < 2 min
        assertNull(FlowCalculator.formatSessionBurnRate(1_000L, 600_000L, 0.5)) // < 1 MB
        // 512 MB in 30 minutes (1_800_000 ms) => 1024 MB/h => 1.0G/h
        assertEquals("1.0G/h", FlowCalculator.formatSessionBurnRate(10_000L, 1_810_000L, 512.0))
    }

    @Test
    fun isNonTrafficResourceTitle_excludesVoiceAndSmsWhileKeepingTrickyFlowNames() {
        val nonFlow = listOf(
            "国内通话", "国内语音", "5G视频通话", "高清视频通话", "VoLTE语音",
            "5G套餐国内主叫", "国内通用主叫", "本地被叫免费", "全国亲情网", "家庭网互拨", "集团V网",
            "5G流量王套餐 · 国内通话", "天翼大流量卡-国内语音300分钟", "移动大流量卡(国内通话)",
            "其他流量不限量-国内语音", "国内短彩信", "点对点短信", "WLAN时长"
        )
        for (title in nonFlow) {
            org.junit.Assert.assertTrue("Expected non-traffic for: $title", FlowCalculator.isNonTrafficResourceTitle(title))
        }

        val realFlow = listOf(
            "国内通用流量", "5G国内通用流量", "微信语音定向流量", "视频通话专属免流包",
            "神州行语音王卡 · 国内通用", "全球通畅聊通话套餐", "30GB行业应用包", "畅享不限量"
        )
        for (title in realFlow) {
            org.junit.Assert.assertFalse("Expected valid traffic for: $title", FlowCalculator.isNonTrafficResourceTitle(title))
        }
    }

    @Test
    fun computeDiff_ignoresLegacyCachedVoiceItemsInJumpCalculation() {
        val base = makeSnapshot(
            accountId = "acc1",
            time = 1_000L,
            domUsed = 100.0,
            items = listOf(
                SubPackageItem("国内通用流量", BucketCategory.DOMESTIC, usedMb = 100.0, remainMb = 900.0, totalMb = 1000.0),
                SubPackageItem("5G畅享套餐-国内通话", BucketCategory.DOMESTIC, usedMb = 50.0, remainMb = 250.0, totalMb = 300.0)
            )
        )
        val curr = makeSnapshot(
            accountId = "acc1",
            time = 2_000L,
            domUsed = 110.0,
            items = listOf(
                SubPackageItem("国内通用流量", BucketCategory.DOMESTIC, usedMb = 110.0, remainMb = 890.0, totalMb = 1000.0),
                SubPackageItem("5G畅享套餐-国内通话", BucketCategory.DOMESTIC, usedMb = 95.0, remainMb = 205.0, totalMb = 300.0)
            )
        )
        val diff = FlowCalculator.computeDiff(base, base, curr)
        assertNotNull(diff)
        // Only the +10 MB real data delta counts, NOT the +45 min voice call delta
        assertEquals(10.0, diff!!.jumpFromBaselineMb, 0.001)
    }

    @Test
    fun maskIpForShare_masksIpv4AndIpv6Safely() {
        assertEquals("223.109.*.*", FlowCalculator.maskIpForShare("223.109.36.101"))
        assertEquals("2408:8456::*", FlowCalculator.maskIpForShare("2408:8456:1234:5678::1"))
        assertEquals("-", FlowCalculator.maskIpForShare("-"))
        assertEquals("-", FlowCalculator.maskIpForShare("  "))
    }

    @Test
    fun resolvePrimaryQuotaDisplay_distinguishesDepletedCappedFromUncapped() {
        val withRemain = makeSnapshot(
            accountId = "u1",
            time = 1_000L,
            domUsed = 500.0
        ).copy(domesticRemainMb = 397.03)
        val resRemain = FlowCalculator.resolvePrimaryQuotaDisplay(withRemain)
        assertEquals("通余", resRemain.label)
        assertEquals("397M", resRemain.valueText)
        assertEquals(false, resRemain.isDepleted)

        val depletedCapped = makeSnapshot(
            accountId = "u2",
            time = 1_000L,
            domUsed = 30720.0,
            items = listOf(
                SubPackageItem("国内通用流量", BucketCategory.DOMESTIC, usedMb = 30720.0, remainMb = 0.0, totalMb = 30720.0)
            )
        ).copy(domesticRemainMb = 0.0)
        val resDepleted = FlowCalculator.resolvePrimaryQuotaDisplay(depletedCapped)
        assertEquals("通余", resDepleted.label)
        assertEquals("0.00M", resDepleted.valueText)
        assertEquals(true, resDepleted.isDepleted)

        val uncapped = makeSnapshot(
            accountId = "u3",
            time = 1_000L,
            domUsed = 15360.0,
            items = listOf(
                SubPackageItem("国内通用不限量", BucketCategory.DOMESTIC, usedMb = 15360.0, remainMb = 0.0, totalMb = 0.0, isUnlimited = true)
            )
        ).copy(domesticRemainMb = 0.0)
        val resUncapped = FlowCalculator.resolvePrimaryQuotaDisplay(uncapped)
        assertEquals("通用", resUncapped.label)
        assertEquals("15.0G", resUncapped.valueText)
        assertEquals(false, resUncapped.isDepleted)
    }

    @Test
    fun maskPhoneForDisplay_and_buildMultiAccountShareSummary_maskPlus86AndAggregateCleanly() {
        assertEquals("138****8000", FlowCalculator.maskPhoneForDisplay("+86 138-0013-8000"))
        assertEquals("186****5678", FlowCalculator.maskPhoneForDisplay("18600005678"))
        assertEquals("", FlowCalculator.maskPhoneForDisplay("  "))

        val acc1 = com.iosflow.monitor.model.CarrierAccount(
            id = "u1",
            name = "主卡 18600005678",
            carrier = Carrier.UNICOM,
            authMode = com.iosflow.monitor.model.AuthMode.DIRECT_LOGIN,
            phone = "+86 186-0000-5678"
        )
        val acc2 = com.iosflow.monitor.model.CarrierAccount(
            id = "m1",
            name = "移动 1234",
            carrier = Carrier.MOBILE,
            authMode = com.iosflow.monitor.model.AuthMode.DIRECT_LOGIN,
            phone = "13500001234"
        )
        val snap1 = makeSnapshot("u1", 1000L, domUsed = 200.0, dirUsed = 1024.0)
            .copy(carrier = Carrier.UNICOM, domesticRemainMb = 500.0, balanceText = "12.50元")
        val snap2 = makeSnapshot("m1", 2000L, domUsed = 3072.0, dirUsed = 2048.0, items = listOf(
            SubPackageItem("国内通用流量", BucketCategory.DOMESTIC, usedMb = 3072.0, remainMb = 0.0, totalMb = 3072.0)
        )).copy(carrier = Carrier.MOBILE, domesticRemainMb = 0.0, balanceText = "20.00元")
        val base1 = snap1.copy(domesticUsedMb = 190.0)

        val summary = FlowCalculator.buildMultiAccountShareSummary(
            accounts = listOf(acc1, acc2),
            latestByAccount = mapOf("u1" to snap1, "m1" to snap2),
            baselineByAccount = mapOf("u1" to base1, "m1" to snap2)
        )
        org.junit.Assert.assertTrue(summary.contains("总话费 32.50元"))
        org.junit.Assert.assertTrue(summary.contains("186****5678"))
        org.junit.Assert.assertTrue(summary.contains("135****1234"))
        org.junit.Assert.assertFalse(summary.contains("18600005678"))
        org.junit.Assert.assertFalse(summary.contains("13500001234"))
        org.junit.Assert.assertTrue(summary.contains("通余 0.00M"))
    }

    @Test
    fun buildShareableSnapshotSummary_masksRawPhoneInAccountLabel() {
        val snap = makeSnapshot("u1", 1000L, domUsed = 120.0, dirUsed = 256.0)
            .copy(carrier = Carrier.UNICOM, packageName = "王卡", domesticRemainMb = 300.0)
        val out = FlowCalculator.buildShareableSnapshotSummary(
            accountLabel = "联通主卡 18600005678",
            snapshot = snap,
            flowDiff = null
        )
        org.junit.Assert.assertTrue(out.contains("186****5678"))
        org.junit.Assert.assertFalse(out.contains("18600005678"))
    }

    @Test
    fun isAuthExpiredErrorMessage_distinguishesExpiredCredentialsFromTransientNetworkFailures() {
        org.junit.Assert.assertTrue(FlowCalculator.isAuthExpiredErrorMessage("微厅App网关会话已过期（410000）"))
        org.junit.Assert.assertTrue(FlowCalculator.isAuthExpiredErrorMessage("未配置移动 Cookie 或 Token"))
        org.junit.Assert.assertTrue(FlowCalculator.isAuthExpiredErrorMessage("Cookie 已失效，请重新登录"))
        org.junit.Assert.assertFalse(FlowCalculator.isAuthExpiredErrorMessage("网络波动：SocketTimeoutException"))
        org.junit.Assert.assertFalse(FlowCalculator.isAuthExpiredErrorMessage("HTTP 502 Bad Gateway"))
        org.junit.Assert.assertFalse(FlowCalculator.isAuthExpiredErrorMessage(null))
    }

    @Test
    fun buildWidgetTitle_includesSafeAccountIdentityAndDeduplicatesPlanName() {
        val acc = com.iosflow.monitor.model.CarrierAccount(
            id = "m1",
            name = "主卡 13500001234",
            carrier = Carrier.MOBILE,
            authMode = com.iosflow.monitor.model.AuthMode.DIRECT_LOGIN,
            phone = "13500001234"
        )
        val snap = makeSnapshot("m1", 1000L, domUsed = 100.0).copy(
            carrier = Carrier.MOBILE,
            packageName = "自由选8元"
        )
        val title = FlowCalculator.buildWidgetTitle(acc, snap)
        org.junit.Assert.assertTrue(title.contains("135****1234"))
        org.junit.Assert.assertFalse(title.contains("13500001234"))
        org.junit.Assert.assertTrue(title.contains("自由选8元"))

        val samePlanAcc = acc.copy(name = "自由选8元")
        org.junit.Assert.assertEquals("自由选8元", FlowCalculator.buildWidgetTitle(samePlanAcc, snap))
    }

    @Test
    fun computeDaysLeftInBillingCycle_supports29To31AcrossShortAndLeapMonths() {
        val febNonLeap = java.util.Calendar.getInstance().apply {
            set(2025, java.util.Calendar.FEBRUARY, 20, 12, 0, 0)
        }
        assertEquals(8, FlowCalculator.computeDaysLeftInBillingCycle(31, febNonLeap))

        val febLeapEnd = java.util.Calendar.getInstance().apply {
            set(2024, java.util.Calendar.FEBRUARY, 29, 12, 0, 0)
        }
        assertEquals(31, FlowCalculator.computeDaysLeftInBillingCycle(31, febLeapEnd))

        val aprEnd = java.util.Calendar.getInstance().apply {
            set(2026, java.util.Calendar.APRIL, 30, 12, 0, 0)
        }
        assertEquals(31, FlowCalculator.computeDaysLeftInBillingCycle(31, aprEnd))
    }
}
