package com.iosflow.monitor.ui.screens

import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.iosflow.monitor.model.AuthMode
import com.iosflow.monitor.model.Carrier
import com.iosflow.monitor.model.CarrierAccount
import com.iosflow.monitor.model.DirectLoginResult
import com.iosflow.monitor.model.NativeSliderChallenge
import com.iosflow.monitor.model.NativeSliderTrackPoint
import com.iosflow.monitor.model.QueryResult
import com.iosflow.monitor.model.SmsSendResult
import com.iosflow.monitor.model.UnicomRiskChallenge
import com.iosflow.monitor.network.CarrierAuthService
import com.iosflow.monitor.network.CredentialPasteParser
import com.iosflow.monitor.network.MobileClient
import com.iosflow.monitor.network.MultiCarrierRepository
import com.iosflow.monitor.ui.components.IosGroupedSection
import com.iosflow.monitor.ui.components.IosRowDivider
import com.iosflow.monitor.ui.components.IosSegmentedControl
import com.iosflow.monitor.ui.components.IosTextFieldRow
import com.iosflow.monitor.ui.components.LiquidGlassCard
import com.iosflow.monitor.ui.components.NativeSliderVerifyDialog
import com.iosflow.monitor.ui.theme.ConfigureEdgeToEdgeDialogWindow
import com.iosflow.monitor.ui.theme.LocalLiquidColors
import com.iosflow.monitor.ui.theme.rememberAdaptiveBottomOrImeInset
import com.iosflow.monitor.ui.theme.rememberAdaptiveTopInset
import com.iosflow.monitor.ui.webview.UnicomRiskVerifyDialog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.UUID

private val CHINA_PHONE_REGEX = Regex("^1[3-9]\\d{9}$")
private val IOS_BLUE = Color(0xFF007AFF)

internal fun updateSavedServicePasswordInExtraJson(
    existingExtraJson: String,
    carrier: Carrier,
    rawPassword: String
): String {
    if (carrier != Carrier.MOBILE && carrier != Carrier.TELECOM) return existingExtraJson
    val cleanPwd = rawPassword.trim()
    return runCatching {
        val trimmed = existingExtraJson.trim()
        val obj = if (trimmed.startsWith("{")) org.json.JSONObject(trimmed) else org.json.JSONObject()
        when (carrier) {
            Carrier.MOBILE -> obj.put("mobilePassword", cleanPwd)
            Carrier.TELECOM -> {
                obj.put("telecomPassword", cleanPwd)
                obj.put("password", cleanPwd)
            }
            Carrier.UNICOM -> Unit
        }
        obj.toString()
    }.getOrDefault(existingExtraJson)
}

private enum class SimpleEntryMode {
    SMS,
    PASSWORD,
    PASTE
}

private enum class MobileSmsChannel {
    APP_DIRECT,
    H5_APP_GATEWAY,
    WEB_SSO
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AccountEditorSheet(
    editingAccount: CarrierAccount?,
    onDismiss: () -> Unit,
    onOpenWebLogin: (Carrier, String, String) -> Unit,
    webExtractSeq: Int = 0,
    prefilledCookie: String?,
    prefilledExtraJson: String?,
    prefilledPhone: String?,
    onSave: (CarrierAccount) -> Unit
) {
    val colors = LocalLiquidColors.current
    val clipboardManager = LocalClipboardManager.current
    val context = LocalContext.current
    val coroutineScope = rememberCoroutineScope()

    var carrier by remember(editingAccount) {
        mutableStateOf(editingAccount?.carrier ?: Carrier.UNICOM)
    }
    var entryMode by remember(editingAccount) {
        mutableStateOf(
            when (editingAccount?.authMode) {
                AuthMode.MANUAL_COOKIE, AuthMode.PHONE_TOKEN -> SimpleEntryMode.PASTE
                else -> SimpleEntryMode.SMS
            }
        )
    }
    var name by remember(editingAccount) {
        mutableStateOf(editingAccount?.name ?: "")
    }
    var phone by remember(editingAccount) {
        mutableStateOf(editingAccount?.phone ?: "")
    }
    var cookie by remember(editingAccount) {
        mutableStateOf(editingAccount?.cookie ?: "")
    }
    var token by remember(editingAccount) {
        mutableStateOf(editingAccount?.token ?: "")
    }
    var rawPasteInput by remember(editingAccount) {
        mutableStateOf(
            when {
                editingAccount == null -> ""
                editingAccount.authMode == AuthMode.PHONE_TOKEN && editingAccount.token.isNotBlank() -> editingAccount.token
                editingAccount.cookie.isNotBlank() -> editingAccount.cookie
                else -> editingAccount.token
            }
        )
    }
    var extraJson by remember(editingAccount) {
        mutableStateOf(editingAccount?.extraJson ?: "")
    }

    var smsCode by remember(editingAccount) { mutableStateOf("") }
    var mobileSmsChannel by remember(editingAccount) {
        val activeChannel = CarrierAuthService.activeMobileSmsChannelForPhone(
            editingAccount?.phone.orEmpty()
        )
        val initial = when (activeChannel) {
            "H5_APP_GATEWAY" -> MobileSmsChannel.H5_APP_GATEWAY
            "WEB_SSO" -> MobileSmsChannel.WEB_SSO
            else -> MobileSmsChannel.APP_DIRECT
        }
        mutableStateOf(initial)
    }
    var passwordInput by remember(editingAccount) { mutableStateOf("") }
    var optionalMobileServicePwd by remember(editingAccount) {
        val saved = runCatching {
            val raw = editingAccount?.extraJson?.trim().orEmpty()
            if (raw.startsWith("{")) {
                val obj = org.json.JSONObject(raw)
                obj.optString("mobilePassword", "")
                    .ifBlank { obj.optString("telecomPassword", "") }
                    .ifBlank { obj.optString("password", "") }
            } else ""
        }.getOrDefault("")
        mutableStateOf(saved)
    }
    var showPassword by remember { mutableStateOf(false) }
    var activeRiskChallenge by remember { mutableStateOf<UnicomRiskChallenge?>(null) }
    var activeNativeSlider by remember { mutableStateOf<NativeSliderChallenge?>(null) }
    var sliderErrorHint by remember { mutableStateOf<String?>(null) }
    var isSliderSubmitting by remember { mutableStateOf(false) }

    var smsCountdownSec by remember { mutableIntStateOf(0) }
    var isSendingSms by remember { mutableStateOf(false) }
    var isLoggingIn by remember { mutableStateOf(false) }
    var statusFeedback by remember { mutableStateOf<String?>(null) }
    var validationError by remember { mutableStateOf<String?>(null) }

    var lastHandledExtractSeq by remember(editingAccount) {
        mutableIntStateOf(webExtractSeq)
    }

    val harImportLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        isLoggingIn = true
        validationError = null
        statusFeedback = "正在后台解析抓包文件…"
        coroutineScope.launch {
            val outcome = withContext(Dispatchers.IO) {
                runCatching {
                    val bytes = context.contentResolver.openInputStream(uri)?.use { input ->
                        val out = java.io.ByteArrayOutputStream()
                        val buf = ByteArray(8192)
                        var total = 0
                        while (true) {
                            val n = input.read(buf)
                            if (n <= 0) break
                            total += n
                            if (total > 15 * 1024 * 1024) {
                                throw IllegalStateException("抓包文件超过 15MB 上限，请导出单条请求或精简 HAR")
                            }
                            out.write(buf, 0, n)
                        }
                        out.toString(Charsets.UTF_8.name())
                    } ?: throw IllegalStateException("无法读取所选文件")

                    val harExtracted = MobileClient.tryExtractCmccEnvelopeFromHarOrJson(bytes)
                    if (harExtracted != null) {
                        val extractedPhone = MobileClient.tryExtractPhoneFromCmccEnvelope(harExtracted.first).orEmpty()
                        Triple(harExtracted.first, extractedPhone, "已从抓包文件提取移动 App autoLogin 长效凭证，请点下方「保存账号」验证")
                    } else if (MobileClient.tryParseCmccAutoLoginEnvelope(bytes) != null) {
                        val cleanBytes = bytes.trim()
                        val extractedPhone = MobileClient.tryExtractPhoneFromCmccEnvelope(cleanBytes).orEmpty()
                        Triple(cleanBytes, extractedPhone, "已读取移动 App autoLogin 凭证")
                    } else {
                        null
                    }
                }
            }
            isLoggingIn = false
            outcome.onSuccess { triple ->
                if (triple != null) {
                    rawPasteInput = triple.first
                    if (triple.second.isNotBlank() && phone.isBlank()) {
                        phone = triple.second
                    }
                    validationError = null
                    statusFeedback = triple.third
                } else {
                    statusFeedback = null
                    validationError = "未在文件中找到可解密的移动 autoLogin 请求（需在抓包工具中对 client.app.coc.10086.cn 开启 HTTPS 解密）"
                }
            }.onFailure { err ->
                statusFeedback = null
                validationError = "导入抓包文件失败：${err.message ?: err.javaClass.simpleName}"
            }
        }
    }

    LaunchedEffect(smsCountdownSec) {
        if (smsCountdownSec > 0) {
            delay(1000L)
            smsCountdownSec--
        }
    }

    // Receive automatic capture from CarrierWebLoginDialog
    LaunchedEffect(webExtractSeq, prefilledCookie, prefilledExtraJson, prefilledPhone) {
        if (!prefilledExtraJson.isNullOrBlank()) {
            extraJson = com.iosflow.monitor.data.FlowStorage.mergePreservedCredentialsJson(
                extraJson,
                prefilledExtraJson
            )
        }
        if (!prefilledPhone.isNullOrBlank()) phone = prefilledPhone
        if (webExtractSeq > lastHandledExtractSeq && !prefilledCookie.isNullOrBlank()) {
            lastHandledExtractSeq = webExtractSeq
            cookie = prefilledCookie
            rawPasteInput = prefilledCookie
            validationError = null

            val resolvedPhone = (prefilledPhone?.takeIf { it.isNotBlank() } ?: phone).trim()
            val resolvedExtraJson = com.iosflow.monitor.data.FlowStorage.mergePreservedCredentialsJson(
                extraJson,
                prefilledExtraJson.orEmpty().trim()
            ).trim()
            val autoSaved = CarrierAccount(
                id = editingAccount?.id ?: UUID.randomUUID().toString(),
                name = name.trim().ifBlank {
                    "${carrier.shortName} ${resolvedPhone.takeLast(4).ifBlank { "账号" }}"
                },
                carrier = carrier,
                authMode = AuthMode.DIRECT_LOGIN,
                phone = resolvedPhone,
                cookie = prefilledCookie.trim(),
                token = token.trim(),
                appId = editingAccount?.appId ?: "",
                extraJson = resolvedExtraJson,
                lastRefreshTime = editingAccount?.lastRefreshTime ?: 0L,
                statusNote = "网页登录自动写入"
            )
            onSave(autoSaved)
        }
    }

    fun saveDirectLoginResult(res: DirectLoginResult.Success, fallbackPhone: String) {
        val resolvedPhone = res.phone.ifBlank { fallbackPhone.trim() }
        val resolvedName = name.trim().ifBlank {
            "${carrier.shortName} ${resolvedPhone.takeLast(4).ifBlank { "账号" }}"
        }
        val account = CarrierAccount(
            id = editingAccount?.id ?: UUID.randomUUID().toString(),
            name = resolvedName,
            carrier = carrier,
            authMode = AuthMode.DIRECT_LOGIN,
            phone = resolvedPhone,
            cookie = res.cookie,
            token = res.token,
            appId = res.appId,
            extraJson = res.extraJson,
            lastRefreshTime = editingAccount?.lastRefreshTime ?: 0L,
            statusNote = res.message
        )
        onSave(account)
    }

    val hasExistingCredential =
        editingAccount != null && (cookie.isNotBlank() || token.isNotBlank())
    val canNavSave = entryMode == SimpleEntryMode.PASTE || hasExistingCredential

    fun saveFromPasteOrExisting() {
        val cleanPaste = rawPasteInput.trim()
        var finalPhone = phone.trim()

        if (entryMode != SimpleEntryMode.PASTE && hasExistingCredential) {
            val updatedExtraJson = updateSavedServicePasswordInExtraJson(
                existingExtraJson = editingAccount!!.extraJson,
                carrier = carrier,
                rawPassword = optionalMobileServicePwd
            )
            val saved = editingAccount.copy(
                name = name.trim().ifBlank { editingAccount.name },
                phone = finalPhone.ifBlank { editingAccount.phone },
                extraJson = updatedExtraJson
            )
            onSave(saved)
            return
        }

        if (cleanPaste.isBlank()) {
            validationError = "请先粘贴 Cookie 或凭证内容"
            return
        }

        val parsedCred = CredentialPasteParser.parse(
            rawInput = cleanPaste,
            selectedCarrier = carrier,
            fallbackPhone = finalPhone,
            existingCookie = cookie,
            existingExtraJson = extraJson
        )
        if (parsedCred.phone.isNotBlank() && phone.isBlank()) {
            phone = parsedCred.phone
            finalPhone = parsedCred.phone
        }
        val resolvedCarrier = parsedCred.carrier
        val resolvedPhone = parsedCred.phone.ifBlank { finalPhone }

        if (parsedCred.isCmccEnvelope) {
            val candidate = CarrierAccount(
                id = editingAccount?.id ?: UUID.randomUUID().toString(),
                name = name.trim().ifBlank {
                    "${resolvedCarrier.shortName} ${resolvedPhone.takeLast(4).ifBlank { "账号" }}"
                },
                carrier = resolvedCarrier,
                authMode = parsedCred.authMode,
                phone = resolvedPhone,
                cookie = parsedCred.cookie,
                token = parsedCred.token,
                appId = parsedCred.appId,
                extraJson = parsedCred.extraJson,
                lastRefreshTime = editingAccount?.lastRefreshTime ?: 0L,
                statusNote = parsedCred.statusNote
            )
            isLoggingIn = true
            coroutineScope.launch {
                when (val res = MultiCarrierRepository.queryFlow(candidate)) {
                    is QueryResult.Success -> {
                        isLoggingIn = false
                        onSave(
                            candidate.copy(
                                cookie = res.snapshot.updatedCookie ?: candidate.cookie,
                                token = res.snapshot.updatedToken ?: candidate.token
                            )
                        )
                    }
                    is QueryResult.Error -> {
                        isLoggingIn = false
                        val rotatedCandidate = candidate.copy(
                            cookie = res.updatedCookie?.takeIf { it.isNotBlank() } ?: candidate.cookie,
                            token = res.updatedToken?.takeIf { it.isNotBlank() } ?: candidate.token
                        )
                        if (res.authExpired) {
                            validationError = res.message
                        } else {
                            statusFeedback = "提示：${res.message}；已保存凭证"
                            onSave(rotatedCandidate)
                        }
                    }
                }
            }
            return
        }

        if (resolvedCarrier == Carrier.MOBILE &&
            parsedCred.statusNote == "移动App 12.5 Cookie" &&
            resolvedPhone.isBlank()
        ) {
            validationError = "使用移动 App 12.5 cURL/Cookie 时请填写 11 位手机号"
            return
        }
        if (resolvedCarrier == Carrier.TELECOM &&
            parsedCred.authMode == AuthMode.PHONE_TOKEN &&
            resolvedPhone.isBlank()
        ) {
            validationError = "使用电信 Token 时请填写 11 位手机号码"
            return
        }

        onSave(
            CarrierAccount(
                id = editingAccount?.id ?: UUID.randomUUID().toString(),
                name = name.trim().ifBlank {
                    "${resolvedCarrier.shortName} ${resolvedPhone.takeLast(4).ifBlank { "账号" }}"
                },
                carrier = resolvedCarrier,
                authMode = parsedCred.authMode,
                phone = resolvedPhone,
                cookie = parsedCred.cookie,
                token = parsedCred.token,
                appId = parsedCred.appId,
                extraJson = parsedCred.extraJson,
                lastRefreshTime = editingAccount?.lastRefreshTime ?: 0L,
                statusNote = parsedCred.statusNote
            )
        )
    }

    fun triggerSendSms() {
        val cleanPhone = phone.trim()
        if (!CHINA_PHONE_REGEX.matches(cleanPhone)) {
            validationError = "请输入正确的 11 位${carrier.shortName}手机号"
            return
        }
        validationError = null
        statusFeedback = null
        isSendingSms = true
        coroutineScope.launch {
            val res = when (carrier) {
                Carrier.UNICOM -> CarrierAuthService.sendUnicomSms(cleanPhone)
                Carrier.MOBILE -> when (mobileSmsChannel) {
                    MobileSmsChannel.APP_DIRECT -> CarrierAuthService.requestMobileAppDirectSms(cleanPhone)
                    MobileSmsChannel.H5_APP_GATEWAY -> CarrierAuthService.requestMobileH5AppSms(cleanPhone)
                    MobileSmsChannel.WEB_SSO -> CarrierAuthService.requestMobileNativeSms(cleanPhone)
                }
                Carrier.TELECOM -> CarrierAuthService.requestTelecomAppSms(cleanPhone)
            }
            when (res) {
                is SmsSendResult.Sent -> {
                    isSendingSms = false
                    smsCountdownSec = 60
                    statusFeedback = res.message
                }
                is SmsSendResult.NeedRiskVerify -> {
                    isSendingSms = false
                    activeRiskChallenge = res.challenge
                }
                is SmsSendResult.NeedNativeSlider -> {
                    isSendingSms = false
                    sliderErrorHint = null
                    activeNativeSlider = res.challenge
                }
                is SmsSendResult.Failed -> {
                    isSendingSms = false
                    validationError = res.message
                }
            }
        }
    }

    fun triggerSmsLogin() {
        val cleanPhone = phone.trim()
        val cleanCode = smsCode.trim()
        if (!CHINA_PHONE_REGEX.matches(cleanPhone)) {
            validationError = "请输入正确的 11 位${carrier.shortName}手机号"
            return
        }
        if (cleanCode.length < 4) {
            validationError = "请输入收到的短信验证码"
            return
        }
        validationError = null
        statusFeedback = null
        isLoggingIn = true
        coroutineScope.launch {
            val res = when (carrier) {
                Carrier.UNICOM -> CarrierAuthService.loginUnicomSms(cleanPhone, cleanCode)
                Carrier.MOBILE -> when (mobileSmsChannel) {
                    MobileSmsChannel.APP_DIRECT -> CarrierAuthService.loginMobileAppDirectSms(
                        phone = cleanPhone,
                        code = cleanCode,
                        savedServicePassword = optionalMobileServicePwd.trim()
                    )
                    MobileSmsChannel.H5_APP_GATEWAY -> CarrierAuthService.loginMobileH5AppSms(
                        phone = cleanPhone,
                        code = cleanCode,
                        savedServicePassword = optionalMobileServicePwd.trim()
                    )
                    MobileSmsChannel.WEB_SSO -> CarrierAuthService.loginMobileNative(
                        phone = cleanPhone,
                        secret = cleanCode,
                        isPasswordLogin = false,
                        savedServicePassword = optionalMobileServicePwd.trim()
                    )
                }
                Carrier.TELECOM -> CarrierAuthService.loginTelecomAppSms(cleanPhone, cleanCode)
            }
            when (res) {
                is DirectLoginResult.Success -> {
                    isLoggingIn = false
                    val enrichedRes = if (carrier == Carrier.TELECOM && optionalMobileServicePwd.isNotBlank()) {
                        val patchedExtra = runCatching {
                            val obj = if (res.extraJson.trim().startsWith("{")) {
                                org.json.JSONObject(res.extraJson)
                            } else {
                                org.json.JSONObject()
                            }
                            obj.put("telecomPassword", optionalMobileServicePwd.trim())
                            obj.put("password", optionalMobileServicePwd.trim())
                            obj.toString()
                        }.getOrDefault(res.extraJson)
                        res.copy(extraJson = patchedExtra)
                    } else {
                        res
                    }
                    saveDirectLoginResult(enrichedRes, cleanPhone)
                }
                is DirectLoginResult.NeedRiskVerify -> {
                    isLoggingIn = false
                    activeRiskChallenge = res.challenge
                }
                is DirectLoginResult.Failed -> {
                    isLoggingIn = false
                    validationError = res.message
                }
            }
        }
    }

    fun triggerPasswordLogin() {
        val cleanPhone = phone.trim()
        if (!CHINA_PHONE_REGEX.matches(cleanPhone)) {
            validationError = "请输入正确的 11 位${carrier.shortName}手机号"
            return
        }
        if (carrier == Carrier.UNICOM && (passwordInput.length < 8 || passwordInput.length > 20)) {
            validationError = "请输入 8-20 位联通 App 登录密码"
            return
        }
        if (carrier != Carrier.UNICOM && passwordInput.trim().isEmpty()) {
            validationError = "请输入 6 位${carrier.shortName}服务密码"
            return
        }
        validationError = null
        statusFeedback = null
        isLoggingIn = true
        coroutineScope.launch {
            val res = when (carrier) {
                Carrier.UNICOM -> CarrierAuthService.loginUnicomPassword(cleanPhone, passwordInput)
                Carrier.TELECOM -> CarrierAuthService.loginTelecomPassword(cleanPhone, passwordInput.trim())
                Carrier.MOBILE -> CarrierAuthService.loginMobileNative(
                    phone = cleanPhone,
                    secret = passwordInput.trim(),
                    isPasswordLogin = true
                )
            }
            when (res) {
                is DirectLoginResult.Success -> {
                    isLoggingIn = false
                    passwordInput = ""
                    saveDirectLoginResult(res, cleanPhone)
                }
                is DirectLoginResult.NeedRiskVerify -> {
                    isLoggingIn = false
                    activeRiskChallenge = res.challenge
                }
                is DirectLoginResult.Failed -> {
                    isLoggingIn = false
                    validationError = res.message
                }
            }
        }
    }

    val sheetCanvasBg = colors.glassSurfaceStrong.copy(
        alpha = colors.glassSurfaceStrong.alpha.coerceAtLeast(0.94f)
    )
    val maxSheetHeight = (LocalConfiguration.current.screenHeightDp.dp * 0.90f).coerceAtLeast(420.dp)

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false,
            dismissOnBackPress = true,
            dismissOnClickOutside = true
        )
    ) {
        ConfigureEdgeToEdgeDialogWindow(allowImeResize = true)
        val topInset = rememberAdaptiveTopInset()
        val bottomOrImeInset = rememberAdaptiveBottomOrImeInset()

        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = 0.42f))
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = onDismiss
                )
                .padding(top = topInset + 8.dp)
        ) {
            Column(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .heightIn(max = maxSheetHeight)
                    .clip(RoundedCornerShape(topStart = 22.dp, topEnd = 22.dp))
                    .background(sheetCanvasBg)
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = {}
                    )
            ) {
                // Top iOS pill grabber
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 8.dp, bottom = 4.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Box(
                        modifier = Modifier
                            .size(width = 36.dp, height = 5.dp)
                            .clip(CircleShape)
                            .background(colors.textTertiary.copy(alpha = 0.55f))
                    )
                }

                // 48dp iOS Navigation Bar
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp)
                        .padding(horizontal = 16.dp)
                ) {
                    Text(
                        text = "取消",
                        color = IOS_BLUE,
                        fontSize = 16.sp,
                        modifier = Modifier
                            .align(Alignment.CenterStart)
                            .clip(RoundedCornerShape(6.dp))
                            .clickable(onClick = onDismiss)
                            .padding(vertical = 6.dp, horizontal = 2.dp)
                    )

                    Text(
                        text = if (editingAccount == null) "添加账号" else "编辑账号",
                        color = colors.textPrimary,
                        fontSize = 17.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.align(Alignment.Center)
                    )

                    Text(
                        text = "保存",
                        color = IOS_BLUE.copy(alpha = if (canNavSave) 1f else 0.40f),
                        fontSize = 16.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier
                            .align(Alignment.CenterEnd)
                            .clip(RoundedCornerShape(6.dp))
                            .clickable(enabled = canNavSave, onClick = ::saveFromPasteOrExisting)
                            .padding(vertical = 6.dp, horizontal = 2.dp)
                    )
                }

                HorizontalDivider(thickness = 0.5.dp, color = colors.dividerColor)

                // Scrollable Minimal Form with Adaptive Bottom & IME Padding
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f, fill = false)
                        .verticalScroll(rememberScrollState())
                        .padding(
                            start = 16.dp,
                            end = 16.dp,
                            top = 14.dp,
                            bottom = 16.dp
                        ),
                    verticalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    // Single Clean Carrier Segmented Bar
                    IosSegmentedControl(
                        items = Carrier.entries.map { it.displayName },
                        selectedIndex = Carrier.entries.indexOf(carrier),
                        onSelect = { index ->
                            val nextCarrier = Carrier.entries[index]
                            if (nextCarrier != carrier) {
                                carrier = nextCarrier
                                validationError = null
                                statusFeedback = null
                                passwordInput = ""
                                optionalMobileServicePwd = ""
                                smsCode = ""
                            }
                        }
                    )

                    if (carrier == Carrier.MOBILE) {
                        val mobileModes = remember {
                            listOf(SimpleEntryMode.SMS, SimpleEntryMode.PASTE, SimpleEntryMode.PASSWORD)
                        }
                        IosSegmentedControl(
                            items = remember { listOf("免抓包验证码", "App长效(挤号)", "服务密码续登") },
                            selectedIndex = mobileModes.indexOf(entryMode).coerceAtLeast(0),
                            onSelect = { idx ->
                                entryMode = mobileModes[idx]
                                validationError = null
                                statusFeedback = null
                            }
                        )
                        if (entryMode == SimpleEntryMode.SMS) {
                            val smsChannels = remember {
                                listOf(
                                    MobileSmsChannel.APP_DIRECT,
                                    MobileSmsChannel.H5_APP_GATEWAY,
                                    MobileSmsChannel.WEB_SSO
                                )
                            }
                            IosSegmentedControl(
                                items = remember {
                                    listOf("App长效直连", "微厅(30分钟)", "网厅(2小时)")
                                },
                                selectedIndex = smsChannels.indexOf(mobileSmsChannel).coerceAtLeast(0),
                                onSelect = { idx ->
                                    mobileSmsChannel = smsChannels[idx]
                                    validationError = null
                                    statusFeedback = null
                                }
                            )
                            LiquidGlassCard(cornerRadius = 14.dp, strong = false) {
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 14.dp, vertical = 10.dp),
                                    verticalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    when (mobileSmsChannel) {
                                        MobileSmsChannel.APP_DIRECT -> {
                                            Text(
                                                text = "移动 App 12.5.6 免抓包直连 · 数周至数月自动换票",
                                                color = IOS_BLUE,
                                                fontSize = 12.5.sp,
                                                fontWeight = FontWeight.SemiBold
                                            )
                                            Text(
                                                text = "⚠️ 会顶掉中国移动官方 App（官方 420000 单设备互斥，期间勿开官方移动 App）",
                                                color = colors.accentOrange,
                                                fontSize = 11.5.sp,
                                                fontWeight = FontWeight.SemiBold
                                            )
                                            Text(
                                                text = "免 Root、免抓包：直接调用官方 App 登录网关签发长期 refreshToken；每 30 分钟会话到期时后台自动通过 newuamauthlogin/login 静默换取新 JSESSIONID 并轮换票据，彻底突破 30 分钟硬断线。",
                                                color = colors.textSecondary,
                                                fontSize = 11.5.sp,
                                                lineHeight = 16.sp
                                            )
                                        }

                                        MobileSmsChannel.H5_APP_GATEWAY -> {
                                            Text(
                                                text = "微厅 App 网关 · 独立会话不顶官方 App（约 30 分钟上限）",
                                                color = IOS_BLUE,
                                                fontSize = 12.5.sp,
                                                fontWeight = FontWeight.SemiBold
                                            )
                                            Text(
                                                text = "走 h.app.coc.10086.cn 独立网关，不挤掉官方移动 App 且免滑块；但移动服务端按创建时间约 30 分钟强制回收会话（发心跳也无法突破），仅适合临时不挤号查询。",
                                                color = colors.textSecondary,
                                                fontSize = 11.5.sp,
                                                lineHeight = 16.sp
                                            )
                                        }

                                        MobileSmsChannel.WEB_SSO -> {
                                            Text(
                                                text = "网厅 SSO 通道 · 不顶官方 App（约 2 小时上限）",
                                                color = IOS_BLUE,
                                                fontSize = 12.5.sp,
                                                fontWeight = FontWeight.SemiBold
                                            )
                                            Text(
                                                text = "走 login.10086.cn 拼图滑块验证码登录，不挤掉官方移动 App，服务端 SSO 凭证最长约 2 小时。",
                                                color = colors.textSecondary,
                                                fontSize = 11.5.sp,
                                                lineHeight = 16.sp
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }

                    // Single Clean Grouped Card
                    IosGroupedSection(title = "账号信息") {
                        IosTextFieldRow(
                            label = "账号名称",
                            value = name,
                            onValueChange = { name = it },
                            placeholder = "如：备注名（留空按尾号命名）"
                        )

                        IosRowDivider()

                        IosTextFieldRow(
                            label = "手机号码",
                            value = phone,
                            onValueChange = {
                                phone = it
                                validationError = null
                            },
                            placeholder = if (entryMode == SimpleEntryMode.PASTE) {
                                "可选（移动端密文可自动识别）"
                            } else {
                                "11位${carrier.shortName}手机号"
                            },
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone)
                        )

                        when (entryMode) {
                            SimpleEntryMode.SMS -> {
                                IosRowDivider()
                                IosTextFieldRow(
                                    label = "短信验证码",
                                    value = smsCode,
                                    onValueChange = {
                                        smsCode = it
                                        validationError = null
                                    },
                                    placeholder = "输入短信验证码",
                                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                    trailing = {
                                        val btnEnabled = smsCountdownSec == 0 && !isSendingSms && !isLoggingIn
                                        Box(
                                            modifier = Modifier
                                                .clip(CircleShape)
                                                .background(
                                                    if (btnEnabled) IOS_BLUE
                                                    else if (colors.isDark) Color(0xFF2C2C2E) else Color(0xFFE5E5EA)
                                                )
                                                .clickable(enabled = btnEnabled) { triggerSendSms() }
                                                .padding(horizontal = 12.dp, vertical = 6.dp),
                                            contentAlignment = Alignment.Center
                                        ) {
                                            Text(
                                                text = when {
                                                    isSendingSms -> "发送中..."
                                                    smsCountdownSec > 0 -> "${smsCountdownSec}s"
                                                    else -> "获取验证码"
                                                },
                                                color = if (btnEnabled) Color.White else colors.textSecondary,
                                                fontSize = 12.sp,
                                                fontWeight = FontWeight.SemiBold
                                            )
                                        }
                                    }
                                )
                                if (carrier == Carrier.TELECOM || carrier == Carrier.MOBILE) {
                                    IosRowDivider()
                                    IosTextFieldRow(
                                        label = "服务密码",
                                        value = optionalMobileServicePwd,
                                        onValueChange = { optionalMobileServicePwd = it },
                                        placeholder = "选填（填入后凭证过期可后台静默续期）",
                                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                                        visualTransformation = PasswordVisualTransformation()
                                    )
                                }
                            }

                            SimpleEntryMode.PASSWORD -> {
                                IosRowDivider()
                                IosTextFieldRow(
                                    label = if (carrier == Carrier.UNICOM) "登录密码" else "服务密码",
                                    value = passwordInput,
                                    onValueChange = {
                                        passwordInput = it
                                        validationError = null
                                    },
                                    placeholder = when (carrier) {
                                        Carrier.TELECOM -> "6位电信服务密码"
                                        Carrier.MOBILE -> "6位中国移动服务密码（支持长效续登）"
                                        Carrier.UNICOM -> "8-20位联通App登录密码"
                                    },
                                    keyboardOptions = KeyboardOptions(
                                        keyboardType = if (carrier == Carrier.UNICOM) {
                                            KeyboardType.Password
                                        } else {
                                            KeyboardType.NumberPassword
                                        }
                                    ),
                                    visualTransformation = if (showPassword) {
                                        VisualTransformation.None
                                    } else {
                                        PasswordVisualTransformation()
                                    },
                                    trailing = {
                                        Icon(
                                            imageVector = if (showPassword) {
                                                Icons.Rounded.VisibilityOff
                                            } else {
                                                Icons.Rounded.Visibility
                                            },
                                            contentDescription = if (showPassword) "隐藏密码" else "显示密码",
                                            tint = colors.textSecondary,
                                            modifier = Modifier
                                                .size(20.dp)
                                                .clickable { showPassword = !showPassword }
                                        )
                                    }
                                )
                            }

                            SimpleEntryMode.PASTE -> Unit
                        }
                    }

                    if (entryMode == SimpleEntryMode.PASTE) {
                        if (carrier == Carrier.MOBILE) {
                            LiquidGlassCard(cornerRadius = 14.dp, strong = false) {
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 14.dp, vertical = 12.dp),
                                    verticalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Text(
                                        text = "移动 App 12.5 原生 autoLogin 长效保活（数月免验证码）",
                                        color = IOS_BLUE,
                                        fontSize = 12.5.sp,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                    Text(
                                        text = "⚠️ 会顶掉中国移动官方 App（官方 420000 单设备互斥）",
                                        color = colors.accentOrange,
                                        fontSize = 11.5.sp,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                    Text(
                                        text = "无需 Root 或抓包可直接用左侧「免抓包验证码 → App长效直连」一键收短信签发 refreshToken！若你已有抓包工具（安卓 Reqable / HttpCanary，iOS Stream，BoxJS）导出的 .har / JSON 或 autoLogin 请求体，也可在此直接导入使用。",
                                        color = colors.textSecondary,
                                        fontSize = 11.5.sp,
                                        lineHeight = 16.5.sp
                                    )
                                    FlowRow(
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        verticalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .clip(CircleShape)
                                                .background(colors.accentOrange.copy(alpha = 0.14f))
                                                .clickable {
                                                    if (launchChinaMobileApp(context)) {
                                                        statusFeedback = "已打开中国移动 App，请抓取 autoLogin 请求后导入或粘贴"
                                                    } else {
                                                        validationError = "未检测到中国移动官方 App（com.greenpoint.android.mc10086.activity）"
                                                    }
                                                }
                                                .padding(horizontal = 11.dp, vertical = 5.dp)
                                        ) {
                                            Text(
                                                text = "打开中国移动App",
                                                color = colors.accentOrange,
                                                fontSize = 11.5.sp,
                                                fontWeight = FontWeight.SemiBold
                                            )
                                        }
                                        Box(
                                            modifier = Modifier
                                                .clip(CircleShape)
                                                .background(IOS_BLUE.copy(alpha = 0.14f))
                                                .clickable {
                                                    clipboardManager.setText(AnnotatedString("client.app.coc.10086.cn"))
                                                    statusFeedback = "已复制域名 client.app.coc.10086.cn"
                                                }
                                                .padding(horizontal = 11.dp, vertical = 5.dp)
                                        ) {
                                            Text(
                                                text = "复制抓包域名",
                                                color = IOS_BLUE,
                                                fontSize = 11.5.sp,
                                                fontWeight = FontWeight.SemiBold
                                            )
                                        }
                                        Box(
                                            modifier = Modifier
                                                .clip(CircleShape)
                                                .background(colors.accentGreen.copy(alpha = 0.15f))
                                                .clickable {
                                                    validationError = null
                                                    harImportLauncher.launch(arrayOf("*/*"))
                                                }
                                                .padding(horizontal = 11.dp, vertical = 5.dp)
                                        ) {
                                            Text(
                                                text = "导入 .har / JSON 抓包文件",
                                                color = colors.accentGreen,
                                                fontSize = 11.5.sp,
                                                fontWeight = FontWeight.SemiBold
                                            )
                                        }
                                    }
                                }
                            }
                        }
                        MultilineCredentialEditor(
                            title = when (carrier) {
                                Carrier.UNICOM -> "Cookie 或 Token (ecs_token / token_online)"
                                Carrier.MOBILE -> "Cookie 或移动 App autoLogin 凭证"
                                Carrier.TELECOM -> "Cookie 或电信 Token"
                            },
                            value = rawPasteInput,
                            onValueChange = {
                                rawPasteInput = it
                                if (it.isNotBlank()) {
                                    val det = CredentialPasteParser.parse(
                                        rawInput = it,
                                        selectedCarrier = carrier,
                                        fallbackPhone = phone,
                                        existingCookie = cookie,
                                        existingExtraJson = extraJson
                                    )
                                    if (editingAccount == null && det.carrier != carrier) {
                                        carrier = det.carrier
                                    }
                                    if (phone.isBlank() && det.phone.length == 11) {
                                        phone = det.phone
                                    }
                                }
                                validationError = null
                            },
                            placeholder = when (carrier) {
                                Carrier.UNICOM -> "粘贴 Cookie / cURL / Fetch / PowerShell / token_online#appId"
                                Carrier.MOBILE -> "粘贴移动 cURL / Fetch / PowerShell / Cookie / autoLogin 密文"
                                Carrier.TELECOM -> "粘贴电信 Cookie / cURL / Fetch / PowerShell / Token"
                            },
                            onPaste = {
                                clipboardManager.getText()?.text?.let { pasted ->
                                    val clean = pasted.trim()
                                    rawPasteInput = clean
                                    if (clean.isNotBlank()) {
                                        val det = CredentialPasteParser.parse(
                                            rawInput = clean,
                                            selectedCarrier = carrier,
                                            fallbackPhone = phone,
                                            existingCookie = cookie,
                                            existingExtraJson = extraJson
                                        )
                                        if (editingAccount == null && det.carrier != carrier) {
                                            carrier = det.carrier
                                        }
                                        if (phone.isBlank() && det.phone.length == 11) {
                                            phone = det.phone
                                        }
                                    }
                                    validationError = null
                                }
                            }
                        )
                        if (rawPasteInput.isNotBlank()) {
                            val detected = remember(rawPasteInput, carrier, phone, cookie, extraJson) {
                                CredentialPasteParser.parse(
                                    rawInput = rawPasteInput,
                                    selectedCarrier = carrier,
                                    fallbackPhone = phone,
                                    existingCookie = cookie,
                                    existingExtraJson = extraJson
                                )
                            }
                            StatusNotePill(
                                text = "智能识别：${detected.previewLabel}",
                                color = IOS_BLUE
                            )
                        }
                    }

                    if (hasExistingCredential && entryMode != SimpleEntryMode.PASTE) {
                        StatusNotePill(
                            text = "当前已有有效凭证，可直接点右上角「保存」或重新验证码登录",
                            color = colors.accentGreen
                        )
                    }

                    if (!statusFeedback.isNullOrBlank()) {
                        Text(
                            text = statusFeedback!!,
                            color = colors.accentGreen,
                            fontSize = 12.5.sp,
                            fontWeight = FontWeight.Medium,
                            modifier = Modifier.padding(horizontal = 4.dp)
                        )
                    }

                    if (!validationError.isNullOrBlank()) {
                        Text(
                            text = validationError!!,
                            color = colors.accentRed,
                            fontSize = 12.5.sp,
                            fontWeight = FontWeight.Medium,
                            modifier = Modifier.padding(horizontal = 4.dp)
                        )
                    }

                    // Single Prominent Blue CTA Button
                    when (entryMode) {
                        SimpleEntryMode.SMS -> {
                            IosPrimaryCtaButton(
                                text = if (isLoggingIn) "正在登录并保存..." else "登录并保存",
                                loading = isLoggingIn,
                                enabled = !isLoggingIn && !isSendingSms,
                                onClick = ::triggerSmsLogin
                            )
                        }

                        SimpleEntryMode.PASSWORD -> {
                            IosPrimaryCtaButton(
                                text = if (isLoggingIn) "正在登录并保存..." else "密码登录并保存",
                                loading = isLoggingIn,
                                enabled = !isLoggingIn,
                                onClick = ::triggerPasswordLogin
                            )
                        }

                        SimpleEntryMode.PASTE -> {
                            IosPrimaryCtaButton(
                                text = if (isLoggingIn) "正在验证凭证..." else "保存账号",
                                loading = isLoggingIn,
                                enabled = !isLoggingIn,
                                onClick = ::saveFromPasteOrExisting
                            )
                        }
                    }

                    // Clean Inline Text Links (only useful fallbacks, zero stacked bars)
                    FlowRow(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 2.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        when (entryMode) {
                            SimpleEntryMode.SMS -> {
                                if (carrier == Carrier.UNICOM) {
                                    CompactLinkText("密码登录") {
                                        entryMode = SimpleEntryMode.PASSWORD
                                        validationError = null
                                        statusFeedback = null
                                    }
                                    CompactLinkText("去联通App取码") {
                                        if (launchUnicomApp(context)) {
                                            statusFeedback = "已打开联通 App，获取验证码后回到此页填入即可"
                                        } else {
                                            validationError = "未检测到中国联通 App"
                                        }
                                    }
                                } else {
                                    CompactLinkText("服务密码直连") {
                                        entryMode = SimpleEntryMode.PASSWORD
                                        validationError = null
                                        statusFeedback = null
                                    }
                                }
                                CompactLinkText("导入Cookie/凭证") {
                                    entryMode = SimpleEntryMode.PASTE
                                    validationError = null
                                    statusFeedback = null
                                }
                                CompactLinkText("网页登录提取") {
                                    onOpenWebLogin(carrier, phone.trim(), "")
                                }
                            }

                            SimpleEntryMode.PASSWORD -> {
                                CompactLinkText("返回验证码登录") {
                                    entryMode = SimpleEntryMode.SMS
                                    validationError = null
                                    statusFeedback = null
                                }
                                CompactLinkText("导入Cookie/凭证") {
                                    entryMode = SimpleEntryMode.PASTE
                                    validationError = null
                                    statusFeedback = null
                                }
                                CompactLinkText("网页登录提取") {
                                    onOpenWebLogin(carrier, phone.trim(), "")
                                }
                            }

                            SimpleEntryMode.PASTE -> {
                                CompactLinkText("返回验证码登录") {
                                    entryMode = SimpleEntryMode.SMS
                                    validationError = null
                                    statusFeedback = null
                                }
                                CompactLinkText("网页登录提取") {
                                    onOpenWebLogin(carrier, phone.trim(), "")
                                }
                            }
                        }
                    }
                }
                Spacer(modifier = Modifier.height(bottomOrImeInset + 8.dp))
            }
        }
    }

    // Native Compose Security Slider Verification Dialog (Telecom App v2 & Mobile HTTP)
    val pendingSlider = activeNativeSlider
    if (pendingSlider != null) {
        NativeSliderVerifyDialog(
            challenge = pendingSlider,
            isSubmitting = isSliderSubmitting,
            errorHint = sliderErrorHint,
            onRefresh = {
                isSliderSubmitting = true
                sliderErrorHint = null
                coroutineScope.launch {
                    val refreshed = CarrierAuthService.refreshNativeSlider(pendingSlider.verificationId)
                    isSliderSubmitting = false
                    when (refreshed) {
                        is SmsSendResult.NeedNativeSlider -> activeNativeSlider = refreshed.challenge
                        is SmsSendResult.Failed -> {
                            activeNativeSlider = null
                            validationError = refreshed.message
                        }
                        is SmsSendResult.Sent -> {
                            activeNativeSlider = null
                            smsCountdownSec = 60
                            statusFeedback = refreshed.message
                        }
                        is SmsSendResult.NeedRiskVerify -> Unit
                    }
                }
            },
            onDismiss = {
                activeNativeSlider = null
                isSliderSubmitting = false
                sliderErrorHint = null
            },
            onSubmit = { dragFraction, startMs, stopMs, track ->
                isSliderSubmitting = true
                sliderErrorHint = null
                coroutineScope.launch {
                    val res = CarrierAuthService.submitNativeSlider(
                        verificationId = pendingSlider.verificationId,
                        dragFraction = dragFraction,
                        startTimeMs = startMs,
                        stopTimeMs = stopMs,
                        track = track
                    )
                    isSliderSubmitting = false
                    when (res) {
                        is SmsSendResult.Sent -> {
                            activeNativeSlider = null
                            smsCountdownSec = 60
                            statusFeedback = res.message
                        }
                        is SmsSendResult.NeedNativeSlider -> {
                            activeNativeSlider = res.challenge
                            sliderErrorHint = res.message
                        }
                        is SmsSendResult.Failed -> {
                            activeNativeSlider = null
                            validationError = res.message
                        }
                        is SmsSendResult.NeedRiskVerify -> {
                            activeNativeSlider = null
                            activeRiskChallenge = res.challenge
                        }
                    }
                }
            }
        )
    }

    // Official Unicom Risk Verification Dialog
    val pendingChallenge = activeRiskChallenge
    if (pendingChallenge != null) {
        UnicomRiskVerifyDialog(
            challenge = pendingChallenge,
            onDismiss = {
                activeRiskChallenge = null
                validationError = if (pendingChallenge.carrier == Carrier.MOBILE) {
                    "已取消中国移动官方滑块验证"
                } else {
                    "已取消联通安全验证"
                }
            },
            onResultToken = { resultToken ->
                activeRiskChallenge = null
                val cleanPhone = phone.trim()
                coroutineScope.launch {
                    when (pendingChallenge.action) {
                        "cmcc_app_login_214100" -> {
                            isLoggingIn = true
                            when (
                                val res = CarrierAuthService.loginMobileAppDirectSms(
                                    phone = cleanPhone,
                                    code = smsCode.trim(),
                                    savedServicePassword = optionalMobileServicePwd.trim(),
                                    challengeId = pendingChallenge.verificationId,
                                    riskToken = resultToken
                                )
                            ) {
                                is DirectLoginResult.Success -> {
                                    isLoggingIn = false
                                    saveDirectLoginResult(res, cleanPhone)
                                }
                                is DirectLoginResult.NeedRiskVerify -> {
                                    isLoggingIn = false
                                    activeRiskChallenge = res.challenge
                                }
                                is DirectLoginResult.Failed -> {
                                    isLoggingIn = false
                                    validationError = res.message
                                }
                            }
                        }
                        "send_sms" -> {
                            isSendingSms = true
                            when (val res = CarrierAuthService.sendUnicomSms(cleanPhone, pendingChallenge.verificationId, resultToken)) {
                                is SmsSendResult.Sent -> {
                                    isSendingSms = false
                                    smsCountdownSec = 60
                                    statusFeedback = res.message
                                }
                                is SmsSendResult.NeedRiskVerify -> {
                                    isSendingSms = false
                                    activeRiskChallenge = res.challenge
                                }
                                is SmsSendResult.NeedNativeSlider -> {
                                    isSendingSms = false
                                    activeNativeSlider = res.challenge
                                }
                                is SmsSendResult.Failed -> {
                                    isSendingSms = false
                                    validationError = res.message
                                }
                            }
                        }
                        "login_pwd" -> {
                            isLoggingIn = true
                            when (val res = CarrierAuthService.loginUnicomPassword(cleanPhone, passwordInput, pendingChallenge.verificationId, resultToken)) {
                                is DirectLoginResult.Success -> {
                                    isLoggingIn = false
                                    passwordInput = ""
                                    saveDirectLoginResult(res, cleanPhone)
                                }
                                is DirectLoginResult.NeedRiskVerify -> {
                                    isLoggingIn = false
                                    activeRiskChallenge = res.challenge
                                }
                                is DirectLoginResult.Failed -> {
                                    isLoggingIn = false
                                    validationError = res.message
                                }
                            }
                        }
                        else -> {
                            isLoggingIn = true
                            when (val res = CarrierAuthService.loginUnicomSms(cleanPhone, smsCode.trim(), pendingChallenge.verificationId, resultToken)) {
                                is DirectLoginResult.Success -> {
                                    isLoggingIn = false
                                    saveDirectLoginResult(res, cleanPhone)
                                }
                                is DirectLoginResult.NeedRiskVerify -> {
                                    isLoggingIn = false
                                    activeRiskChallenge = res.challenge
                                }
                                is DirectLoginResult.Failed -> {
                                    isLoggingIn = false
                                    validationError = res.message
                                }
                            }
                        }
                    }
                }
            }
        )
    }
}

@Composable
private fun CompactLinkText(
    text: String,
    onClick: () -> Unit
) {
    Text(
        text = text,
        color = IOS_BLUE,
        fontSize = 12.5.sp,
        fontWeight = FontWeight.Medium,
        maxLines = 1,
        modifier = Modifier
            .clip(RoundedCornerShape(6.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 4.dp, vertical = 4.dp)
    )
}

@Composable
private fun MultilineCredentialEditor(
    title: String,
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    onPaste: () -> Unit
) {
    val colors = LocalLiquidColors.current
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 4.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = title,
                color = colors.textSecondary,
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                modifier = Modifier.weight(1f)
            )
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                text = "粘贴剪贴板",
                color = IOS_BLUE,
                fontSize = 13.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                softWrap = false,
                modifier = Modifier
                    .clip(RoundedCornerShape(6.dp))
                    .clickable(onClick = onPaste)
                    .padding(horizontal = 4.dp, vertical = 2.dp)
            )
        }

        LiquidGlassCard(cornerRadius = 14.dp, strong = false) {
            BasicTextField(
                value = value,
                onValueChange = onValueChange,
                textStyle = TextStyle(
                    color = colors.textPrimary,
                    fontSize = 14.sp,
                    lineHeight = 20.sp
                ),
                cursorBrush = SolidColor(IOS_BLUE),
                minLines = 4,
                maxLines = 6,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(14.dp),
                decorationBox = { innerTextField ->
                    Box {
                        if (value.isEmpty()) {
                            Text(
                                text = placeholder,
                                color = colors.textTertiary,
                                fontSize = 14.sp,
                                lineHeight = 20.sp
                            )
                        }
                        innerTextField()
                    }
                }
            )
        }
    }
}

@Composable
private fun IosPrimaryCtaButton(
    text: String,
    loading: Boolean = false,
    enabled: Boolean = true,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(48.dp)
            .alpha(if (enabled) 1f else 0.55f)
            .clip(RoundedCornerShape(12.dp))
            .background(IOS_BLUE)
            .clickable(enabled = enabled && !loading, onClick = onClick)
            .padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center
    ) {
        if (loading) {
            CircularProgressIndicator(
                color = Color.White,
                strokeWidth = 2.dp,
                modifier = Modifier.size(18.dp)
            )
            Spacer(modifier = Modifier.width(8.dp))
        }
        Text(
            text = text,
            color = Color.White,
            fontSize = 16.sp,
            fontWeight = FontWeight.SemiBold
        )
    }
}

@Composable
private fun StatusNotePill(
    text: String,
    color: Color
) {
    val colors = LocalLiquidColors.current
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(color.copy(alpha = if (colors.isDark) 0.18f else 0.10f))
            .padding(horizontal = 12.dp, vertical = 8.dp)
    ) {
        Text(
            text = text,
            color = color,
            fontSize = 12.sp,
            fontWeight = FontWeight.Medium
        )
    }
}

private const val UNICOM_PACKAGE_NAME = "com.sinovatech.unicom.ui"
private const val UNICOM_MAIN_ACTIVITY = "com.sinovatech.unicom.basic.ui.activity.WelcomeClient"

private fun resolveUnicomAppIntent(context: android.content.Context): Intent? {
    context.packageManager.getLaunchIntentForPackage(UNICOM_PACKAGE_NAME)?.let { return it }
    val explicit = Intent(Intent.ACTION_MAIN).apply {
        addCategory(Intent.CATEGORY_LAUNCHER)
        setClassName(UNICOM_PACKAGE_NAME, UNICOM_MAIN_ACTIVITY)
    }
    return if (context.packageManager.resolveActivity(explicit, 0) != null) explicit else null
}

private fun launchUnicomApp(context: android.content.Context): Boolean {
    val intent = resolveUnicomAppIntent(context) ?: return false
    intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    return runCatching { context.startActivity(intent) }.isSuccess
}

private const val CMCC_PACKAGE_NAME = "com.greenpoint.android.mc10086.activity"

private fun launchChinaMobileApp(context: android.content.Context): Boolean {
    val intent = context.packageManager.getLaunchIntentForPackage(CMCC_PACKAGE_NAME) ?: return false
    intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    return runCatching { context.startActivity(intent) }.isSuccess
}
