package com.iosflow.monitor.ui.screens

import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.CardGiftcard
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.iosflow.monitor.model.Carrier
import com.iosflow.monitor.model.CarrierAccount
import com.iosflow.monitor.ui.components.IosGroupedSection
import com.iosflow.monitor.ui.components.IosSegmentedControl
import com.iosflow.monitor.ui.components.LiquidGlassCard
import com.iosflow.monitor.ui.theme.LiquidBackground
import com.iosflow.monitor.ui.theme.ConfigureEdgeToEdgeDialogWindow
import com.iosflow.monitor.ui.theme.LocalLiquidColors
import com.iosflow.monitor.ui.theme.rememberAdaptiveBottomOrImeInset
import com.iosflow.monitor.ui.theme.rememberAdaptiveTopInset
import kotlinx.coroutines.delay

private data class ClaimWelfareItem(
    val title: String,
    val quotaBadge: String,
    val desc: String,
    val url: String,
    val sampleHost: String
)

private val MOBILE_WELFARE_ITEMS = listOf(
    ClaimWelfareItem(
        title = "咪咕视频定向流量包",
        quotaBadge = "50GB/月",
        desc = "官方0元领取咪咕视频专属定向流量",
        url = "https://m.miguvideo.com/m/provincevml/e0fa9f12a77b471c9cdbb7a439b86679?needLazyimg=0&sharefrom=miguvideoapp&pwId=c195ee02662b436fbc533939e99e127c",
        sampleHost = "vod.miguvideo.com"
    ),
    ClaimWelfareItem(
        title = "咪咕快游定向流量包",
        quotaBadge = "50GB/月",
        desc = "官方活动页直领咪咕快游专属免流包",
        url = "https://www.migufun.com/miguplay/html/personalTraffic/personalTrafficUp50?statisticChannel=bSj&channel=40257748296&from=778135&appChannel=40257748296",
        sampleHost = "www.migufun.com"
    ),
    ClaimWelfareItem(
        title = "移动云盘定向流量包",
        quotaBadge = "30GB/月",
        desc = "中国移动云盘0元购定向流量权益",
        url = "https://caiyun.feixin.10086.cn:7071/portal/caiyunOfficialAccount/index.html?path=zeroPurchase&sourceid=1283#/zeroPurchase",
        sampleHost = "caiyun.feixin.10086.cn"
    ),
    ClaimWelfareItem(
        title = "咪咕音乐定向流量包",
        quotaBadge = "30GB/月",
        desc = "咪咕音乐客户端专属定向流量领取",
        url = "https://h5.nf.migu.cn/app/v4/zt/2021/directed-flow/index.html#/home",
        sampleHost = "freetyst.nf.migu.cn"
    ),
    ClaimWelfareItem(
        title = "咪咕阅读定向流量包",
        quotaBadge = "30GB/月",
        desc = "咪咕阅读专属30GB定向流量福利",
        url = "https://n.cmread.com/nap/p/dh25hl.jsp?cm=D0022802&mbid=2bJNkIDFqp6ak7ZTm+qhh0q8OivyoMI2aOHP3YCC1T8%3D&is_np=1",
        sampleHost = "wap.cmread.com"
    ),
    ClaimWelfareItem(
        title = "咪咕悦看定向流量包",
        quotaBadge = "30GB/月",
        desc = "咪咕阅读悦看30GB定向免流包",
        url = "https://n.cmread.com/nap/p/mlln30G.jsp?z=1&ln=100975_1015599_3801_8_380_L1&cm=00000000&vt=3&key=1&isShare=1",
        sampleHost = "n.cmread.com"
    ),
    ClaimWelfareItem(
        title = "中国移动微厅每日签到",
        quotaBadge = "签到流量",
        desc = "官方微信营业厅签到抽流量与话费券",
        url = "https://wx.10086.cn/qwhdhub/leadin/1021122301",
        sampleHost = "wx.10086.cn"
    )
)

private val UNICOM_WELFARE_ITEMS = listOf(
    ClaimWelfareItem(
        title = "中国联通每日签到中心",
        quotaBadge = "签到流量",
        desc = "手厅每日签到领免费日包与积分兑换流量",
        url = "https://img.client.10010.com/qiandao/",
        sampleHost = "m.client.10010.com"
    ),
    ClaimWelfareItem(
        title = "联通沃视频免流专区",
        quotaBadge = "定向权益",
        desc = "沃视频/畅视定向免流权益与公免入口",
        url = "https://m.wo.cn/",
        sampleHost = "pull.free.video.10010.com"
    ),
    ClaimWelfareItem(
        title = "联通微厅福利活动中心",
        quotaBadge = "官方福利",
        desc = "查询当月可领流量包、话费购与定向包",
        url = "https://m.10010.com/",
        sampleHost = "pan.wo.cn"
    )
)

private val TELECOM_WELFARE_ITEMS = listOf(
    ClaimWelfareItem(
        title = "电信营业厅签到领金豆",
        quotaBadge = "签到兑流量",
        desc = "每日签到领金豆兑换通用/定向流量包",
        url = "https://wapact.189.cn:9001/signIn/index.html",
        sampleHost = "e.189.cn"
    ),
    ClaimWelfareItem(
        title = "天翼云盘定向免流专区",
        quotaBadge = "定向权益",
        desc = "天翼云盘官方定向流量与会员权益中心",
        url = "https://m.cloud.189.cn/",
        sampleHost = "cloud.189.cn"
    ),
    ClaimWelfareItem(
        title = "天翼超高清视讯专区",
        quotaBadge = "视讯免流",
        desc = "天翼超高清客户端定向流量活动入口",
        url = "https://m.tv189.com/",
        sampleHost = "ltetp.tv189.com"
    )
)

@Composable
fun FreeFlowClaimSheet(
    activeCarrier: Carrier,
    activeAccountId: String? = null,
    accounts: List<CarrierAccount> = emptyList(),
    onLaunchSpeedVerify: ((String) -> Unit)? = null,
    onDismiss: () -> Unit
) {
    val colors = LocalLiquidColors.current
    val clipboardManager = LocalClipboardManager.current

    val initialTab = remember(activeCarrier) {
        when (activeCarrier) {
            Carrier.MOBILE -> 0
            Carrier.UNICOM -> 1
            Carrier.TELECOM -> 2
        }
    }
    var selectedTab by remember { mutableIntStateOf(initialTab) }
    var copiedTip by remember { mutableStateOf<String?>(null) }
    var activeClaimWebTarget by remember { mutableStateOf<ClaimWelfareItem?>(null) }

    LaunchedEffect(copiedTip) {
        if (copiedTip != null) {
            delay(1800L)
            copiedTip = null
        }
    }

    val selectedCarrier = when (selectedTab) {
        0 -> Carrier.MOBILE
        1 -> Carrier.UNICOM
        else -> Carrier.TELECOM
    }
    val currentItems = when (selectedTab) {
        0 -> MOBILE_WELFARE_ITEMS
        1 -> UNICOM_WELFARE_ITEMS
        else -> TELECOM_WELFARE_ITEMS
    }

    val barBg = colors.glassSurfaceStrong.copy(alpha = colors.glassSurfaceStrong.alpha.coerceAtLeast(0.88f))
    val badgeGreen = Color(0xFF34C759)

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false
        )
    ) {
        ConfigureEdgeToEdgeDialogWindow()
        val topInset = rememberAdaptiveTopInset()
        val bottomInset = rememberAdaptiveBottomOrImeInset()

        LiquidBackground(modifier = Modifier.fillMaxSize()) {
            Column(modifier = Modifier.fillMaxSize()) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(barBg)
                        .padding(top = topInset)
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(52.dp)
                        .padding(horizontal = 16.dp)
                ) {
                    Text(
                        text = "关闭",
                        color = colors.accentBlue,
                        fontSize = 16.sp,
                        modifier = Modifier
                            .align(Alignment.CenterStart)
                            .clip(RoundedCornerShape(6.dp))
                            .clickable(onClick = onDismiss)
                            .padding(vertical = 6.dp, horizontal = 2.dp)
                    )
                    Column(
                        modifier = Modifier
                            .align(Alignment.Center)
                            .padding(horizontal = 64.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Text(
                            text = "免流福利领取中心",
                            color = colors.textPrimary,
                            fontSize = 16.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = copiedTip ?: "官方免费定向流量包 · 签到 · Host",
                            color = if (copiedTip != null) badgeGreen else colors.textSecondary,
                            fontSize = 11.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
                HorizontalDivider(thickness = 0.5.dp, color = colors.dividerColor)
            }

            LazyColumn(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                item {
                    Spacer(Modifier.height(4.dp))
                    IosSegmentedControl(
                        items = listOf("中国移动", "中国联通", "中国电信"),
                        selectedIndex = selectedTab,
                        onSelect = { selectedTab = it }
                    )
                }

                items(currentItems, key = { it.title }) { item ->
                    ClaimWelfareCard(
                        item = item,
                        badgeGreen = badgeGreen,
                        onCopyHost = {
                            clipboardManager.setText(AnnotatedString(item.sampleHost))
                            copiedTip = "已复制 Host: ${item.sampleHost}"
                        },
                        onVerifyHost = onLaunchSpeedVerify?.let { cb -> { cb(item.sampleHost) } },
                        onOpenUrl = {
                            activeClaimWebTarget = item
                        }
                    )
                }

                item {
                    IosGroupedSection(title = "使用说明") {
                        Text(
                            text = "提示：点击「去领取」将在应用内自动注入当前对应运营商登录态打开活动页（右上角亦可切外部浏览器）；领取成功后回「概览」刷新即可看到新流量包。",
                            color = colors.textSecondary,
                            fontSize = 12.5.sp,
                            lineHeight = 18.sp,
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp)
                        )
                    }
                    Spacer(Modifier.height(bottomInset + 20.dp))
                }
            }
            }

            activeClaimWebTarget?.let { target ->
                val matchedAccount = remember(accounts, selectedCarrier, activeAccountId) {
                    accounts.firstOrNull { it.id == activeAccountId && it.carrier == selectedCarrier && it.cookie.isNotBlank() }
                        ?: accounts.firstOrNull { it.carrier == selectedCarrier && it.cookie.isNotBlank() }
                        ?: accounts.firstOrNull { it.carrier == selectedCarrier }
                }
                AuthenticatedServiceWebDialog(
                    title = target.title,
                    url = target.url,
                    carrier = selectedCarrier,
                    cookie = matchedAccount?.cookie.orEmpty(),
                    onDismiss = { activeClaimWebTarget = null }
                )
            }
        }
    }
}

@Composable
private fun ClaimWelfareCard(
    item: ClaimWelfareItem,
    badgeGreen: Color,
    onCopyHost: () -> Unit,
    onVerifyHost: (() -> Unit)? = null,
    onOpenUrl: () -> Unit
) {
    val colors = LocalLiquidColors.current

    LiquidGlassCard(cornerRadius = 14.dp) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.weight(1f)
            ) {
                Icon(
                    imageVector = Icons.Rounded.CardGiftcard,
                    contentDescription = null,
                    tint = colors.accentBlue,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = item.title,
                    color = colors.textPrimary,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                text = item.quotaBadge,
                color = badgeGreen,
                fontSize = 11.5.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier
                    .clip(CircleShape)
                    .background(badgeGreen.copy(alpha = if (colors.isDark) 0.18f else 0.12f))
                    .padding(horizontal = 9.dp, vertical = 3.dp)
            )
        }

        Text(
            text = item.desc,
            color = colors.textSecondary,
            fontSize = 12.5.sp,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis
        )

        Text(
            text = "Host: ${item.sampleHost}",
            color = colors.textTertiary,
            fontSize = 11.5.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.fillMaxWidth()
        )

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (onVerifyHost != null) {
                Text(
                    text = "测速验跳",
                    color = colors.accentOrange,
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier
                        .clip(CircleShape)
                        .background(colors.accentOrange.copy(alpha = 0.14f))
                        .clickable(onClick = onVerifyHost)
                        .padding(horizontal = 10.dp, vertical = 5.dp)
                )
            }

            Row(
                modifier = Modifier
                    .clip(CircleShape)
                    .background(colors.pillTrack)
                    .clickable(onClick = onCopyHost)
                    .padding(horizontal = 10.dp, vertical = 5.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    imageVector = Icons.Rounded.ContentCopy,
                    contentDescription = "复制Host",
                    tint = colors.textSecondary,
                    modifier = Modifier.size(13.dp)
                )
                Spacer(modifier = Modifier.width(4.dp))
                Text(
                    text = "复制Host",
                    color = colors.textSecondary,
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.Medium
                )
            }

            Row(
                modifier = Modifier
                    .clip(CircleShape)
                    .background(colors.accentBlue)
                    .clickable(onClick = onOpenUrl)
                    .padding(horizontal = 11.dp, vertical = 5.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "去领取",
                    color = Color.White,
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.SemiBold
                )
                Spacer(modifier = Modifier.width(3.dp))
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.OpenInNew,
                    contentDescription = "去领取",
                    tint = Color.White,
                    modifier = Modifier.size(12.dp)
                )
            }
        }
        }
    }
}
