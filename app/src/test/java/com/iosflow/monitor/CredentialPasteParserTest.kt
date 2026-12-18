package com.iosflow.monitor

import com.iosflow.monitor.model.AuthMode
import com.iosflow.monitor.model.Carrier
import com.iosflow.monitor.network.CredentialPasteParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CredentialPasteParserTest {

    @Test
    fun parse_unicomJsessionIdCookieNeverHijacksCarrierToMobile() {
        val parsed = CredentialPasteParser.parse(
            rawInput = "JSESSIONID=UNI_SESSION_001; JUT=long_wt_token; userprocode=051",
            selectedCarrier = Carrier.UNICOM,
            fallbackPhone = "18600005678"
        )
        assertEquals(Carrier.UNICOM, parsed.carrier)
        assertEquals(AuthMode.MANUAL_COOKIE, parsed.authMode)
        assertFalse(parsed.isCmccEnvelope)
    }

    @Test
    fun parse_telecomCurlWithJsessionIdPreservesTelecomCarrierAndExtractsCookie() {
        val curl = "curl 'https://e.189.cn/store/user/package_detail.do' \\\n  -H 'Cookie: JSESSIONID=TEL_9988; userId=189' "
        val parsed = CredentialPasteParser.parse(
            rawInput = curl,
            selectedCarrier = Carrier.TELECOM
        )
        assertEquals(Carrier.TELECOM, parsed.carrier)
        assertEquals(AuthMode.MANUAL_COOKIE, parsed.authMode)
        assertEquals("JSESSIONID=TEL_9988; userId=189", parsed.cookie)
    }

    @Test
    fun parse_unicomOneTsTokenAppIdFormat() {
        val parsed = CredentialPasteParser.parse(
            rawInput = "tok_abcdef123456#ChinaunicomMobileBusiness",
            selectedCarrier = Carrier.UNICOM,
            fallbackPhone = "18600005678"
        )
        assertEquals(Carrier.UNICOM, parsed.carrier)
        assertEquals(AuthMode.PHONE_TOKEN, parsed.authMode)
        assertEquals("ChinaunicomMobileBusiness", parsed.appId)
    }

    @Test
    fun parse_mobileApp125CurlDetectsMobileNativeCookie() {
        val curl = "curl 'https://clientaccess.10086.cn/biz-orange/BH/newPlanRemainQry/getNewPlanRemainQry' -b 'JSESSIONID=CMCC_APP_777'"
        val parsed = CredentialPasteParser.parse(
            rawInput = curl,
            selectedCarrier = Carrier.MOBILE,
            fallbackPhone = "13500001234"
        )
        assertEquals(Carrier.MOBILE, parsed.carrier)
        assertEquals(AuthMode.MANUAL_COOKIE, parsed.authMode)
        assertTrue(parsed.cookie.contains("CMCC_APP_777"))
    }

    @Test
    fun parse_reqableHttpHeaderBlockExtractsCleanCookieAndHostCarrier() {
        val rawHeaders = """
            GET /servicequerybusiness/query/getOnlineRecordList HTTP/2
            Host: m.client.10010.com
            Cookie: ecs_token=UNI_HDR_001
            Cookie: mut=UNI_MUT_002; u_account=18600005678
            User-Agent: ChinaUnicom/13.3
        """.trimIndent()
        val parsed = CredentialPasteParser.parse(
            rawInput = rawHeaders,
            selectedCarrier = Carrier.MOBILE
        )
        assertEquals(Carrier.UNICOM, parsed.carrier)
        assertEquals(AuthMode.MANUAL_COOKIE, parsed.authMode)
        assertEquals("ecs_token=UNI_HDR_001; mut=UNI_MUT_002; u_account=18600005678", parsed.cookie)
        assertEquals("18600005678", parsed.phone)
        assertFalse(parsed.cookie.contains("\n"))
        assertFalse(parsed.cookie.contains("User-Agent"))
    }

    @Test
    fun parse_leadingCookieColonPrefixStrippedCleanly() {
        val parsed = CredentialPasteParser.parse(
            rawInput = "Cookie: JSESSIONID=TEL_88; userId=189",
            selectedCarrier = Carrier.TELECOM
        )
        assertEquals(Carrier.TELECOM, parsed.carrier)
        assertEquals(AuthMode.MANUAL_COOKIE, parsed.authMode)
        assertEquals("JSESSIONID=TEL_88; userId=189", parsed.cookie)
    }

    @Test
    fun parse_multilineWrappedRawCookieStripsCrLfForOkHttpSafety() {
        val parsed = CredentialPasteParser.parse(
            rawInput = "ecs_token=abc123;\r\ntoken_online=xyz789",
            selectedCarrier = Carrier.UNICOM
        )
        assertEquals(Carrier.UNICOM, parsed.carrier)
        assertEquals(AuthMode.MANUAL_COOKIE, parsed.authMode)
        assertFalse(parsed.cookie.contains("\n"))
        assertFalse(parsed.cookie.contains("\r"))
        assertEquals("ecs_token=abc123; token_online=xyz789", parsed.cookie)
    }

    @Test
    fun parse_cmccAutoLoginCurlDataRawExtractsVerbatimEnvelopeAndPathAndUa() {
        val envelope = """{"tel":"13500001234","xk":"XK_9988","cv":"12.6.0","sv":"26.1","st":"2"}"""
        val curl = """
            curl -X POST 'https://client.app.coc.10086.cn/biz-orange/LN/uamonekeylogin/autoLogin' \
              -H 'User-Agent: ChinaMobile/12.6.0 (iPhone; iOS 26.1; Scale/3.00)' \
              --data-raw '$envelope'
        """.trimIndent()
        val parsed = CredentialPasteParser.parse(
            rawInput = curl,
            selectedCarrier = Carrier.UNICOM
        )
        assertEquals(Carrier.MOBILE, parsed.carrier)
        assertEquals(AuthMode.PHONE_TOKEN, parsed.authMode)
        assertTrue(parsed.isCmccEnvelope)
        assertEquals("13500001234", parsed.phone)
        assertEquals(envelope, parsed.token)
        assertTrue(parsed.extraJson.contains("/biz-orange/LN/uamonekeylogin/autoLogin"))
        assertTrue(parsed.extraJson.contains("ChinaMobile/12.6.0"))
    }

    @Test
    fun parse_cmccAutoLoginRawHttpDumpExtractsEnvelopeAndDnPath() {
        val envelope = """{"tel":"13800138000","cid":"abc123","cv":"12.7.0","sv":"15","st":"1"}"""
        val dump = """
            POST /biz-orange/DN/uamrandcodelogin/autoLogin HTTP/1.1
            Host: client.app.coc.10086.cn
            User-Agent: ChinaMobile/12.7.0 (Linux; Android 15)

            $envelope
        """.trimIndent()
        val parsed = CredentialPasteParser.parse(
            rawInput = dump,
            selectedCarrier = Carrier.MOBILE
        )
        assertEquals(Carrier.MOBILE, parsed.carrier)
        assertEquals(AuthMode.PHONE_TOKEN, parsed.authMode)
        assertTrue(parsed.isCmccEnvelope)
        assertEquals("13800138000", parsed.phone)
        assertEquals(envelope, parsed.token)
        assertTrue(parsed.extraJson.contains("/biz-orange/DN/uamrandcodelogin/autoLogin"))
        assertTrue(parsed.extraJson.contains("ChinaMobile/12.7.0 (Linux; Android 15)"))
    }

    @Test
    fun parse_cmccHarAndBoxJsExportsExtractAutoLoginEnvelope() {
        val envelope = """{"tel":"13900139000","xk":"xk-har-key","cv":"12.5.5","sv":"18.0","st":"2"}"""
        val har = """
            {
              "log": {
                "entries": [
                  {
                    "request": {
                      "url": "https://client.app.coc.10086.cn/biz-orange/LN/uamonekeylogin/autoLogin",
                      "headers": [
                        {"name": "x-token", "value": "tok"},
                        {"name": "User-Agent", "value": "ChinaMobile/12.5.5 (iPhone; iOS 18.0; Scale/3.00)"}
                      ],
                      "postData": {
                        "text": ${org.json.JSONObject.quote(envelope)}
                      }
                    }
                  }
                ]
              }
            }
        """.trimIndent()
        val parsedHar = CredentialPasteParser.parse(rawInput = har, selectedCarrier = Carrier.UNICOM)
        assertEquals(Carrier.MOBILE, parsedHar.carrier)
        assertEquals(AuthMode.PHONE_TOKEN, parsedHar.authMode)
        assertTrue(parsedHar.isCmccEnvelope)
        assertEquals("13900139000", parsedHar.phone)
        assertTrue(parsedHar.extraJson.contains("/biz-orange/LN/uamonekeylogin/autoLogin"))

        val boxJs = """{"cmcc_login": ${org.json.JSONObject.quote(envelope)}}"""
        val parsedBox = CredentialPasteParser.parse(rawInput = boxJs, selectedCarrier = Carrier.MOBILE)
        assertTrue(parsedBox.isCmccEnvelope)
        assertEquals("13900139000", parsedBox.phone)
        assertTrue(parsedBox.previewLabel.contains("139****9000"))
        assertFalse(parsedBox.previewLabel.contains("13900139000"))
    }

    @Test
    fun parse_mobileH5GatewayCurlAndHttpHeadersExtractXkAndFlag() {
        val h5Curl = """
            curl 'https://h.app.coc.10086.cn/biz-orange/BH/newPlanRemainQry/getNewPlanRemainQry' \
              -H 'Cookie: JSESSIONID=H5_JSID_ABC' \
              -H 'xk: XK_H5_SECRET_888'
        """.trimIndent()
        val parsedCurl = CredentialPasteParser.parse(rawInput = h5Curl, selectedCarrier = Carrier.UNICOM)
        assertEquals(Carrier.MOBILE, parsedCurl.carrier)
        assertEquals(AuthMode.MANUAL_COOKIE, parsedCurl.authMode)
        assertEquals("JSESSIONID=H5_JSID_ABC", parsedCurl.cookie)
        val curlExtra = org.json.JSONObject(parsedCurl.extraJson)
        assertTrue(curlExtra.optBoolean("mobileH5Gateway"))
        assertEquals("XK_H5_SECRET_888", curlExtra.optString("mobileH5Xk"))
        assertTrue(parsedCurl.previewLabel.contains("微厅网关(xk)"))

        val rawHeaders = """
            POST /biz-orange/BH/newPlanRemainQry/getNewPlanRemainQry HTTP/2
            Host: h.app.coc.10086.cn
            Cookie: JSESSIONID=H5_HDR_JSID
            xk: XK_HDR_999
        """.trimIndent()
        val parsedHdr = CredentialPasteParser.parse(rawInput = rawHeaders, selectedCarrier = Carrier.MOBILE)
        assertEquals(Carrier.MOBILE, parsedHdr.carrier)
        assertEquals("JSESSIONID=H5_HDR_JSID", parsedHdr.cookie)
        val hdrExtra = org.json.JSONObject(parsedHdr.extraJson)
        assertTrue(hdrExtra.optBoolean("mobileH5Gateway"))
        assertEquals("XK_HDR_999", hdrExtra.optString("mobileH5Xk"))
        assertTrue(parsedHdr.previewLabel.contains("微厅网关(xk)"))
    }

    @Test
    fun parse_prefixed2TsCmccAppV1EncryptedEnvelopeExtractsPhoneAndCleanCiphertext() {
        val plain = """{"tel":"13800138000","xk":"xkEnv123","cid":"cid99","cv":"12.5.0"}"""
        val cipher = com.iosflow.monitor.network.MobileClient.encryptCmccAppEnvelopeForTest(plain)
        val prefixed = "2TS_CMCC_APP_V1:$cipher"
        assertTrue(com.iosflow.monitor.network.MobileClient.tryParseCmccAutoLoginEnvelope(prefixed) != null)
        val parsed = CredentialPasteParser.parse(
            rawInput = prefixed,
            selectedCarrier = Carrier.UNICOM
        )
        assertEquals(Carrier.MOBILE, parsed.carrier)
        assertTrue(parsed.isCmccEnvelope)
        assertEquals("13800138000", parsed.phone)
        assertEquals(cipher, parsed.token)
    }

    @Test
    fun parse_windowsCmdCaretEscapedCurlExtractsUrlAndCookieCleanly() {
        val cmdCurl = """
            curl ^"https://m.client.10010.com/servicequerybusiness/operationservice/queryOcsPackageFlowLeftContentRevisedInJune^" ^
              -H ^"cookie: ecs_token=CMD_123; mut=2^"
        """.trimIndent()
        val parsed = CredentialPasteParser.parse(
            rawInput = cmdCurl,
            selectedCarrier = Carrier.MOBILE
        )
        assertEquals(Carrier.UNICOM, parsed.carrier)
        assertEquals("ecs_token=CMD_123; mut=2", parsed.cookie)
    }

    @Test
    fun parse_rawUnambiguousEcsTokenAndCmccSsoAutoSwitchCarrierWithoutTouchingGenericJsessionId() {
        val ecsParsed = CredentialPasteParser.parse(
            rawInput = "ecs_token=abc; mut=1",
            selectedCarrier = Carrier.MOBILE
        )
        assertEquals(Carrier.UNICOM, ecsParsed.carrier)

        val ssoParsed = CredentialPasteParser.parse(
            rawInput = "cmccssotoken=sso1; jsessionid-cmcc=j1",
            selectedCarrier = Carrier.TELECOM
        )
        assertEquals(Carrier.MOBILE, ssoParsed.carrier)

        val genericParsed = CredentialPasteParser.parse(
            rawInput = "JSESSIONID=GENERIC_1",
            selectedCarrier = Carrier.TELECOM
        )
        assertEquals(Carrier.TELECOM, genericParsed.carrier)
    }

    @Test
    fun parse_proxymanDoubleBase64HarAndTokenUnwrapToSingleLayerCiphertext() {
        val plain = """{"tel":"13800138000","xk":"xkProxy1","cid":"cidP1","cv":"12.5.5"}"""
        val singleCipher = com.iosflow.monitor.network.MobileClient.encryptCmccAppEnvelopeForTest(plain)
        val doubleB64 = java.util.Base64.getEncoder().encodeToString(singleCipher.toByteArray(Charsets.UTF_8))

        val har = """
            {
              "log": {
                "entries": [
                  {
                    "request": {
                      "url": "https://client.app.coc.10086.cn/biz-orange/LN/uamonekeylogin/autoLogin",
                      "headers": [
                        {"name": "x-token", "value": "tok"},
                        {"name": "User-Agent", "value": "ChinaMobile/12.5.5 (iPhone; iOS 26.1; Scale/3.00)"}
                      ],
                      "postData": {
                        "text": ${org.json.JSONObject.quote(doubleB64)}
                      }
                    }
                  }
                ]
              }
            }
        """.trimIndent()
        val parsedHar = CredentialPasteParser.parse(rawInput = har, selectedCarrier = Carrier.UNICOM)
        assertEquals(Carrier.MOBILE, parsedHar.carrier)
        assertTrue(parsedHar.isCmccEnvelope)
        assertEquals("13800138000", parsedHar.phone)
        assertEquals(singleCipher, parsedHar.token)

        val parsedRawDouble = CredentialPasteParser.parse(rawInput = doubleB64, selectedCarrier = Carrier.UNICOM)
        assertEquals(Carrier.MOBILE, parsedRawDouble.carrier)
        assertTrue(parsedRawDouble.isCmccEnvelope)
        assertEquals(singleCipher, parsedRawDouble.token)
    }

    @Test
    fun parse_browserFetchWithTraceHeaderExtractsMobileH5GatewayXkAndAutoSwitchesCarrier() {
        val fetchText = """
            fetch("https://h.app.coc.10086.cn/biz-orange/BH/newPlanRemainQry/getNewPlanRemainQry", {
              "headers": {
                "accept": "application/json, text/plain, */*",
                "cookie": "JSESSIONID=FETCH_H5_SID_01; telNum=enc",
                "trace": "XK_FROM_TRACE_8899_/biz-orange/BH/newPlanRemainQry/getNewPlanRemainQry_1700000000_abcd"
              },
              "body": "ENC_REQ",
              "method": "POST"
            });
        """.trimIndent()
        val parsed = CredentialPasteParser.parse(rawInput = fetchText, selectedCarrier = Carrier.UNICOM)
        assertEquals(Carrier.MOBILE, parsed.carrier)
        assertEquals(AuthMode.MANUAL_COOKIE, parsed.authMode)
        assertEquals("JSESSIONID=FETCH_H5_SID_01; telNum=enc", parsed.cookie)
        val extra = org.json.JSONObject(parsed.extraJson)
        assertTrue(extra.optBoolean("mobileH5Gateway"))
        assertEquals("XK_FROM_TRACE_8899", extra.optString("mobileH5Xk"))
        assertTrue(parsed.previewLabel.contains("Fetch"))
        assertTrue(parsed.previewLabel.contains("微厅网关(xk)"))
    }

    @Test
    fun parse_windowsPowerShellInvokeWebRequestExtractsSystemNetCookiesAndHeaders() {
        val psText = """
            ${'$'}session = New-Object Microsoft.PowerShell.Commands.WebRequestSession
            ${'$'}session.Cookies.Add((New-Object System.Net.Cookie("ecs_token", "PS_ECS_999", "/", ".10010.com")))
            ${'$'}session.Cookies.Add((New-Object System.Net.Cookie("mut", "PS_MUT_1", "/", ".10010.com")))
            Invoke-WebRequest -UseBasicParsing -Uri "https://m.client.10010.com/servicequerybusiness/operationservice/queryOcsPackageFlowLeftContentRevisedInJune" `
              -Method "POST" -WebSession ${'$'}session -Headers @{"x-token"="PS_XTOK_1"}
        """.trimIndent()
        val parsed = CredentialPasteParser.parse(rawInput = psText, selectedCarrier = Carrier.MOBILE)
        assertEquals(Carrier.UNICOM, parsed.carrier)
        assertTrue(parsed.cookie.contains("ecs_token=PS_ECS_999"))
        assertTrue(parsed.cookie.contains("mut=PS_MUT_1"))
        assertEquals("PS_XTOK_1", parsed.token)
        assertTrue(parsed.previewLabel.contains("PowerShell"))
    }
}
