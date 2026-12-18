package com.iosflow.monitor.model

data class UnicomRiskChallenge(
    val verificationId: String,
    val url: String,
    val contextJson: String,
    val action: String, // "send_sms", "login_sms", "login_pwd", or "cmcc_app_login_214100"
    val carrier: Carrier = Carrier.UNICOM
)

data class NativeSliderTrackPoint(
    val x: Int,
    val y: Int,
    val type: String, // "down" | "move" | "up"
    val t: Int
)

data class NativeSliderChallenge(
    val verificationId: String,
    val carrier: Carrier,
    val phone: String,
    val backgroundBase64: String,
    val sliderBase64: String,
    val bgWidth: Int = 600,
    val bgHeight: Int = 360,
    val sliderWidth: Int = 110,
    val sliderHeight: Int = 110,
    val tip: String = ""
)

sealed class SmsSendResult {
    data class Sent(val message: String) : SmsSendResult()
    data class NeedRiskVerify(val challenge: UnicomRiskChallenge, val message: String) : SmsSendResult()
    data class NeedNativeSlider(val challenge: NativeSliderChallenge, val message: String) : SmsSendResult()
    data class Failed(val message: String) : SmsSendResult()
}

sealed class DirectLoginResult {
    data class Success(
        val cookie: String = "",
        val token: String = "",
        val appId: String = "",
        val extraJson: String = "",
        val phone: String = "",
        val message: String = "登录成功，已自动写入凭证"
    ) : DirectLoginResult()

    data class NeedRiskVerify(
        val challenge: UnicomRiskChallenge,
        val message: String
    ) : DirectLoginResult()

    data class Failed(val message: String) : DirectLoginResult()
}
