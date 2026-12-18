package com.iosflow.monitor.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.iosflow.monitor.data.FlowCalculator
import com.iosflow.monitor.data.FlowStorage
import com.iosflow.monitor.model.BucketCategory
import com.iosflow.monitor.model.SubPackageItem
import com.iosflow.monitor.ui.theme.LocalLiquidColors
import kotlin.math.roundToLong

@Composable
internal fun CollapsibleBreakdownCard(
    title: String,
    items: List<SubPackageItem>,
    subPkgDeltas: Map<String, Double> = emptyMap(),
    valueBucketDeltas: Map<SubPackageItem, FlowCalculator.BucketValueDelta>? = null,
    accentColor: Color,
    activeAccountId: String = "",
    categoryOverrides: Map<String, BucketCategory> = emptyMap(),
    onLongPressPackage: ((SubPackageItem) -> Unit)? = null,
    showOverrideHint: Boolean = false,
    headerUsedOverrideMb: Double? = null,
    defaultExpanded: Boolean = true,
    emptyMessage: String? = null
) {
    val colors = LocalLiquidColors.current
    var expanded by rememberSaveable(activeAccountId, title, defaultExpanded) { mutableStateOf(defaultExpanded) }
    val chevronRotation by animateFloatAsState(
        targetValue = if (expanded) 180f else 0f,
        animationSpec = spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = Spring.StiffnessMedium),
        label = "section_chevron"
    )
    val sectionUsedMb = remember(items, headerUsedOverrideMb) {
        val summed = items.sumOf { it.usedMb }
        if (summed > 0.0 || headerUsedOverrideMb == null) summed else headerUsedOverrideMb
    }
    val foldedItems = remember(items) { foldItemsForDisplay(items) }

    OneTsCard(accentColor = accentColor) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { expanded = !expanded }
                    .padding(horizontal = 14.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = title,
                    color = colors.textPrimary,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = buildAnnotatedString {
                            withStyle(SpanStyle(color = colors.textSecondary, fontSize = 13.sp, fontWeight = FontWeight.Normal)) {
                                append("已用 ")
                            }
                            withStyle(SpanStyle(color = OVERVIEW_AMBER_USED_COLOR, fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold)) {
                                append(format1TsPkgSize(sectionUsedMb))
                            }
                        },
                        style = TextStyle(fontFeatureSettings = "tnum"),
                        maxLines = 1
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Icon(
                        imageVector = Icons.Rounded.KeyboardArrowDown,
                        contentDescription = if (expanded) "收起" else "展开",
                        tint = colors.textSecondary,
                        modifier = Modifier
                            .size(20.dp)
                            .rotate(chevronRotation)
                    )
                }
            }

            AnimatedVisibility(
                visible = expanded,
                enter = expandVertically(),
                exit = shrinkVertically()
            ) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    HorizontalDivider(thickness = 0.5.dp, color = colors.dividerColor)
                    if (foldedItems.isEmpty()) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 14.dp, vertical = 22.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = emptyMessage ?: "暂无数据",
                                color = colors.textSecondary,
                                fontSize = 13.5.sp
                            )
                        }
                    } else {
                        foldedItems.forEachIndexed { index, group ->
                            val safeGroupDelta = if (valueBucketDeltas != null) {
                                val distinctSources = group.children.ifEmpty { listOf(group.summary) }.distinct()
                                FlowCalculator.clampGroupSessionDeltaMb(
                                    rawDeltaMb = distinctSources.sumOf { valueBucketDeltas[it]?.totalDeltaMb ?: 0.0 },
                                    groupUsedMb = group.summary.usedMb
                                )
                            } else {
                                val rawGroupDelta = FlowCalculator.lookupGroupSessionDeltaMb(
                                    deltas = subPkgDeltas,
                                    category = group.summary.category,
                                    rawTitle = group.summary.title
                                )
                                FlowCalculator.clampGroupSessionDeltaMb(
                                    rawDeltaMb = rawGroupDelta,
                                    groupUsedMb = group.summary.usedMb
                                )
                            }
                            OneTsPackageBlock(
                                group = group,
                                sessionDeltaMb = safeGroupDelta,
                                accentColor = accentColor,
                                activeAccountId = activeAccountId,
                                categoryOverrides = categoryOverrides,
                                onLongPressPackage = onLongPressPackage
                            )
                            if (index < foldedItems.lastIndex) {
                                HorizontalDivider(
                                    modifier = Modifier.padding(horizontal = 14.dp),
                                    thickness = 0.5.dp,
                                    color = colors.dividerColor
                                )
                            }
                        }
                        if (showOverrideHint && onLongPressPackage != null) {
                            HorizontalDivider(
                                modifier = Modifier.padding(horizontal = 14.dp),
                                thickness = 0.5.dp,
                                color = colors.dividerColor
                            )
                            Text(
                                text = "提示：长按任意子套餐可手动切换「通用 / 定向 / 公免」归类",
                                color = colors.textTertiary,
                                fontSize = 11.sp,
                                modifier = Modifier.padding(horizontal = 14.dp, vertical = 9.dp)
                            )
                        }
                    }
                }
            }
        }
    }
}

private data class FoldedPackageGroup(
    val summary: SubPackageItem,
    val children: List<SubPackageItem> = emptyList()
)

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun OneTsPackageBlock(
    group: FoldedPackageGroup,
    sessionDeltaMb: Double = 0.0,
    accentColor: Color,
    activeAccountId: String = "",
    categoryOverrides: Map<String, BucketCategory> = emptyMap(),
    onLongPressPackage: ((SubPackageItem) -> Unit)? = null
) {
    val item = group.summary
    var childrenExpanded by rememberSaveable(item.title, group.children.size) { mutableStateOf(false) }
    val rawTitle = group.children.firstOrNull()?.title ?: item.title
    val customOverride = if (activeAccountId.isNotBlank()) {
        categoryOverrides[FlowStorage.overrideKey(activeAccountId, rawTitle)]
    } else {
        null
    }
    val colors = LocalLiquidColors.current
    val isDirectionalItem = item.category == BucketCategory.DIRECT ||
        (item.category == BucketCategory.UNLIMITED &&
            (item.title.contains("定向") || item.title.contains("免流") || item.title.contains("专属")))
    val isPublicFreeItem = item.category == BucketCategory.PUBLIC_FREE ||
        (item.category == BucketCategory.UNLIMITED && item.title.contains("公免"))

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .then(
                if (onLongPressPackage != null) {
                    Modifier.combinedClickable(
                        onClick = { if (group.children.size > 1) childrenExpanded = !childrenExpanded },
                        onLongClick = { onLongPressPackage(group.children.firstOrNull() ?: item) }
                    )
                } else if (group.children.size > 1) {
                    Modifier.clickable { childrenExpanded = !childrenExpanded }
                } else {
                    Modifier
                }
            )
            .padding(horizontal = 14.dp, vertical = 11.dp)
    ) {
        val hasCarryOver = item.carryOverTotalMb > 0.0
        val displayTitle = buildString {
            append(item.title.ifBlank { item.category.label })
            if (hasCarryOver && !item.title.contains("转结") && !item.title.contains("结转")) {
                append("（上月转结限本月使用）")
            }
        }

        Text(
            text = buildAnnotatedString {
                if (customOverride != null) {
                    withStyle(SpanStyle(color = Color(0xFF5856D6), fontWeight = FontWeight.Bold)) {
                        append("[自定义] ")
                    }
                }
                if (isPublicFreeItem) {
                    withStyle(SpanStyle(color = OVERVIEW_HEALTHY_GREEN_COLOR, fontWeight = FontWeight.Bold)) {
                        append("[公免] ")
                    }
                } else if (isDirectionalItem) {
                    withStyle(SpanStyle(color = Color(0xFF007AFF), fontWeight = FontWeight.Bold)) {
                        append("[定向] ")
                    }
                }
                append(displayTitle)
            },
            color = colors.textPrimary,
            fontSize = 14.sp,
            fontWeight = FontWeight.SemiBold,
            lineHeight = 19.sp,
            maxLines = 3,
            overflow = TextOverflow.Ellipsis
        )

        if (sessionDeltaMb >= 0.01) {
            Spacer(modifier = Modifier.height(4.dp))
            val isExemptDelta = isDirectionalItem || isPublicFreeItem
            val deltaColor = if (isExemptDelta) OVERVIEW_HEALTHY_GREEN_COLOR else OVERVIEW_ALERT_RED_COLOR
            val deltaLabel = if (isExemptDelta) {
                "本次免 +${format1TsMetric(sessionDeltaMb)}"
            } else {
                "本次跳 +${format1TsMetric(sessionDeltaMb)}"
            }
            Text(
                text = deltaLabel,
                color = deltaColor,
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold,
                style = TextStyle(fontFeatureSettings = "tnum"),
                modifier = Modifier
                    .clip(CircleShape)
                    .background(deltaColor.copy(alpha = if (colors.isDark) 0.18f else 0.11f))
                    .padding(horizontal = 8.dp, vertical = 2.dp)
            )
        }

        Spacer(modifier = Modifier.height(6.dp))

        if (hasCarryOver) {
            PackageProgressRow(
                usedMb = item.carryOverUsedMb.coerceAtLeast(0.0),
                remainMb = item.carryOverRemainMb.coerceAtLeast(0.0),
                totalMb = item.carryOverTotalMb,
                isUnlimited = false,
                isDirectOrPublic = isDirectionalItem || isPublicFreeItem,
                accentColor = accentColor,
                barLabel = "carry_${item.title}"
            )
            Spacer(modifier = Modifier.height(7.dp))
        }

        PackageProgressRow(
            usedMb = item.usedMb,
            remainMb = item.remainMb,
            totalMb = item.totalMb,
            isUnlimited = item.isUnlimited,
            isDirectOrPublic = isDirectionalItem || isPublicFreeItem,
            accentColor = accentColor,
            barLabel = "cur_${item.title}"
        )

        if (item.sharedCards.isNotEmpty()) {
            Spacer(modifier = Modifier.height(8.dp))
            val cols = if (item.sharedCards.size >= 4) 4 else 3
            val chunkedCards = item.sharedCards.chunked(cols)
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                chunkedCards.forEach { rowCards ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        rowCards.forEach { card ->
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = card.label,
                                    color = colors.textSecondary,
                                    fontSize = 10.5.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = format1TsPkgSize(card.usedMb),
                                    color = colors.textPrimary,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Medium,
                                    style = TextStyle(fontFeatureSettings = "tnum"),
                                    maxLines = 1
                                )
                            }
                        }
                        repeat(cols - rowCards.size) {
                            Spacer(modifier = Modifier.weight(1f))
                        }
                    }
                }
            }
        }

        if (item.endDate.isNotBlank()) {
            Spacer(modifier = Modifier.height(5.dp))
            val daysLeft = remember(item.endDate) {
                FlowCalculator.parseDaysUntilExpiry(item.endDate)
            }
            val expiringSoon = daysLeft != null && daysLeft in 0..3 && !item.isUnlimited && item.remainMb > 0.5
            Text(
                text = if (expiringSoon) "即将到期（余 ${daysLeft} 天）· ${item.endDate}" else "有效期：${item.endDate}",
                color = if (expiringSoon) OVERVIEW_AMBER_USED_COLOR else colors.textTertiary,
                fontSize = 11.sp,
                fontWeight = if (expiringSoon) FontWeight.SemiBold else FontWeight.Normal,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }

        if (group.children.size > 1) {
            var showAllChildren by rememberSaveable(item.title, group.children.size) { mutableStateOf(false) }
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = if (childrenExpanded) "收起 ${group.children.size} 个子包明细 ▴" else "查看全部 ${group.children.size} 个子包明细 ▾",
                color = accentColor,
                fontSize = 11.5.sp,
                fontWeight = FontWeight.Medium,
                modifier = Modifier
                    .clip(RoundedCornerShape(6.dp))
                    .background(accentColor.copy(alpha = if (colors.isDark) 0.14f else 0.08f))
                    .clickable { childrenExpanded = !childrenExpanded }
                    .padding(horizontal = 8.dp, vertical = 3.dp)
            )
            AnimatedVisibility(visible = childrenExpanded) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 6.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(colors.pillTrack)
                        .padding(horizontal = 10.dp, vertical = 6.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    val previewLimit = 15
                    val visibleChildren = if (showAllChildren) group.children else group.children.take(previewLimit)
                    visibleChildren.forEachIndexed { idx, child ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "#${idx + 1} ${child.title}",
                                color = colors.textSecondary,
                                fontSize = 11.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = if (child.isUnlimited) "不限量" else "剩 ${format1TsPkgSize(child.remainMb)}/${format1TsPkgSize(child.totalMb)}",
                                color = colors.textPrimary,
                                fontSize = 11.sp,
                                style = TextStyle(fontFeatureSettings = "tnum"),
                                maxLines = 1
                            )
                        }
                    }
                    if (group.children.size > previewLimit) {
                        Text(
                            text = if (showAllChildren) "收起至前 $previewLimit 项 ▴" else "显示全部 ${group.children.size} 项同规格子包 ▾",
                            color = accentColor,
                            fontSize = 10.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier
                                .clip(RoundedCornerShape(6.dp))
                                .clickable { showAllChildren = !showAllChildren }
                                .padding(vertical = 2.dp)
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun PackageProgressRow(
    usedMb: Double,
    remainMb: Double,
    totalMb: Double,
    isUnlimited: Boolean,
    isDirectOrPublic: Boolean,
    accentColor: Color,
    barLabel: String
) {
    val colors = LocalLiquidColors.current
    val safeTotal = if (totalMb > 0.0) totalMb else (usedMb + remainMb).coerceAtLeast(1.0)
    val computedFraction = if (isUnlimited) 0f else (usedMb / safeTotal).toFloat().coerceIn(0f, 1f)
    val animFrac by animateFloatAsState(
        targetValue = computedFraction,
        animationSpec = spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = Spring.StiffnessLow),
        label = barLabel
    )

    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(
            text = buildAnnotatedString {
                withStyle(SpanStyle(color = colors.textSecondary, fontSize = 12.sp)) {
                    append("已用 ")
                }
                withStyle(SpanStyle(color = OVERVIEW_AMBER_USED_COLOR, fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold)) {
                    append(format1TsPkgSize(usedMb))
                }
            },
            style = TextStyle(fontFeatureSettings = "tnum"),
            maxLines = 1
        )

        if (isUnlimited) {
            Text(
                text = if (isDirectOrPublic) "专享免流" else "不限量",
                color = if (isDirectOrPublic) Color(0xFF007AFF) else colors.textSecondary,
                fontSize = 12.sp,
                maxLines = 1
            )
        } else {
            val remainColor = if (remainMb <= 1024.0) OVERVIEW_ALERT_RED_COLOR else colors.textPrimary
            Text(
                text = buildAnnotatedString {
                    withStyle(SpanStyle(color = colors.textSecondary, fontSize = 12.sp)) {
                        append("剩余 ")
                    }
                    withStyle(SpanStyle(color = remainColor, fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold)) {
                        append(format1TsPkgSize(remainMb))
                    }
                    withStyle(SpanStyle(color = colors.textSecondary, fontSize = 12.sp)) {
                        append("/共 ${format1TsPkgSize(totalMb)}")
                    }
                },
                style = TextStyle(fontFeatureSettings = "tnum"),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }

    Spacer(modifier = Modifier.height(6.dp))

    val barShape = RoundedCornerShape(2.5.dp)
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(4.5.dp)
            .clip(barShape)
            .background(accentColor.copy(alpha = 0.14f), barShape)
    ) {
        if (animFrac > 0.002f) {
            Box(
                modifier = Modifier
                    .fillMaxWidth(animFrac)
                    .height(4.5.dp)
                    .clip(barShape)
                    .background(accentColor, barShape)
            )
        }
    }
}

private data class FoldKey(
    val title: String,
    val category: BucketCategory,
    val isUnlimited: Boolean,
    val usedTenths: Long,
    val remainTenths: Long,
    val totalTenths: Long,
    val endDate: String
)

private fun foldItemsForDisplay(items: List<SubPackageItem>): List<FoldedPackageGroup> {
    if (items.isEmpty()) return emptyList()

    val noFold = mutableListOf<SubPackageItem>()
    val activePartial = mutableListOf<SubPackageItem>()
    val unused = mutableListOf<SubPackageItem>()
    val exhausted = mutableListOf<SubPackageItem>()

    for (item in items) {
        when {
            item.sharedCards.isNotEmpty() || item.carryOverTotalMb > 0.0 -> noFold.add(item)
            item.usedMb > 0.01 && item.remainMb > 0.01 -> activePartial.add(item)
            item.remainMb > 0.01 && item.usedMb <= 0.01 -> unused.add(item)
            else -> exhausted.add(item)
        }
    }

    fun foldGroup(group: List<SubPackageItem>): List<FoldedPackageGroup> {
        if (group.size <= 1) return group.map { FoldedPackageGroup(it) }
        val buckets = linkedMapOf<FoldKey, MutableList<SubPackageItem>>()
        for (item in group) {
            val key = FoldKey(
                title = item.title,
                category = item.category,
                isUnlimited = item.isUnlimited,
                usedTenths = (item.usedMb * 10.0).roundToLong(),
                remainTenths = (item.remainMb * 10.0).roundToLong(),
                totalTenths = (item.totalMb * 10.0).roundToLong(),
                endDate = item.endDate
            )
            buckets.getOrPut(key) { mutableListOf() }.add(item)
        }
        return buckets.values.map { list ->
            val first = list.first()
            if (list.size > 1) {
                FoldedPackageGroup(
                    summary = first.copy(
                        title = "${first.title} ×${list.size}包",
                        usedMb = list.sumOf { it.usedMb },
                        remainMb = list.sumOf { it.remainMb },
                        totalMb = list.sumOf { it.totalMb }
                    ),
                    children = list
                )
            } else {
                FoldedPackageGroup(first)
            }
        }
    }

    return noFold.map { FoldedPackageGroup(it) } +
        activePartial.map { FoldedPackageGroup(it) } +
        foldGroup(unused) +
        foldGroup(exhausted)
}

@Composable
internal fun PackageCategoryOverrideDialog(
    packageTitle: String,
    currentOverride: BucketCategory?,
    accentColor: Color,
    onSelect: (BucketCategory?) -> Unit,
    onDismiss: () -> Unit
) {
    val colors = LocalLiquidColors.current
    val sheetBg = colors.glassSurfaceStrong.copy(
        alpha = colors.glassSurfaceStrong.alpha.coerceAtLeast(0.94f)
    )
    val options: List<Pair<String, BucketCategory?>> = listOf(
        "自动识别（恢复默认）" to null,
        "归为国内通用（消耗计入跳点）" to BucketCategory.DOMESTIC,
        "归为定向免流（消耗计入本免）" to BucketCategory.DIRECT,
        "归为公免流量（消耗计入公免）" to BucketCategory.PUBLIC_FREE
    )

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = true)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(18.dp))
                .background(sheetBg)
                .border(0.6.dp, colors.dividerColor, RoundedCornerShape(18.dp))
                .padding(horizontal = 16.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                text = "自定义子套餐归类",
                color = colors.textPrimary,
                fontSize = 16.sp,
                fontWeight = FontWeight.Bold
            )
            Text(
                text = packageTitle,
                color = colors.textSecondary,
                fontSize = 12.5.sp,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
            HorizontalDivider(thickness = 0.5.dp, color = colors.dividerColor)

            options.forEach { (label, targetCat) ->
                val selected = currentOverride == targetCat
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(
                            if (selected) accentColor.copy(alpha = if (colors.isDark) 0.20f else 0.10f)
                            else Color.Transparent
                        )
                        .clickable { onSelect(targetCat) }
                        .padding(horizontal = 10.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = label,
                        color = if (selected) accentColor else colors.textPrimary,
                        fontSize = 13.5.sp,
                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                        modifier = Modifier.weight(1f)
                    )
                    if (selected) {
                        Icon(
                            imageVector = Icons.Rounded.Check,
                            contentDescription = "已选中",
                            tint = accentColor,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
            }

            HorizontalDivider(thickness = 0.5.dp, color = colors.dividerColor)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End
            ) {
                Text(
                    text = "取消",
                    color = colors.textSecondary,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Medium,
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .clickable(onClick = onDismiss)
                        .padding(horizontal = 14.dp, vertical = 6.dp)
                )
            }
        }
    }
}
