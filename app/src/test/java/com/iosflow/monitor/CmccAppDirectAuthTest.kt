package com.iosflow.monitor

import com.iosflow.monitor.data.FlowStorage
import com.iosflow.monitor.model.AuthMode
import com.iosflow.monitor.model.Carrier
import com.iosflow.monitor.model.CarrierAccount
import com.iosflow.monitor.network.CmccAppDirectAuth
import com.iosflow.monitor.network.CmccCaptchaLocalProxy
import com.iosflow.monitor.network.CredentialPasteParser
import com.iosflow.monitor.network.RedactedLogFormatter
import com.iosflow.monitor.network.SessionHealthAnalyzer
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.charset.StandardCharsets
import java.security.KeyPairGenerator
import java.security.interfaces.RSAPublicKey
import java.util.Base64
import java.util.Calendar
import java.util.TimeZone
import javax.crypto.Cipher

class CmccAppDirectAuthTest {

    @Test
    fun cryptoPrimitives_matchIndependentOfficialReferenceVectors() {
        assertEquals(
            "IHc0peiC5fw0/dox2VYw0g==",
            CmccAppDirectAuth.aesEncrypt("你好|login", CmccAppDirectAuth.REQUEST_KEY, CmccAppDirectAuth.IV)
        )
        assertEquals(
            "hegaOBvjTb9Ipg5zZ4scIg==",
            CmccAppDirectAuth.aesEncrypt("你好|login", CmccAppDirectAuth.REQUEST_KEY_14, CmccAppDirectAuth.IV_14)
        )
        assertEquals(
            "Ac3elAP8ZcjTQUlgJ5CVF4lzL1LapOBgKp1BP9CdwGjnPUDezAIx0iSnYcIH3foIPPAUWfwVEyJmLzu8f2/xJw==",
            CmccAppDirectAuth.clientId("0123456789abcdef")
        )
    }

    @Test
    fun encryptPhone_wrapsLeadeonPrefixPhoneAndUtc8TimestampIn1024BitRsa() {
        val kpg = KeyPairGenerator.getInstance("RSA")
        kpg.initialize(1024)
        val kp = kpg.generateKeyPair()
        val pub = kp.public as RSAPublicKey

        val cal = Calendar.getInstance(TimeZone.getTimeZone("UTC")).apply {
            clear()
            set(2026, Calendar.OCTOBER, 28, 3, 4, 5) // 11:04:05 UTC+8
        }
        val cipherB64 = CmccAppDirectAuth.encryptPhone(
            phone = "19900000000",
            nowMillis = cal.timeInMillis,
            modulusDecimal = pub.modulus.toString(),
            exponent = pub.publicExponent.toLong()
        )
        val decCipher = Cipher.getInstance("RSA/ECB/PKCS1Padding").apply {
            init(Cipher.DECRYPT_MODE, kp.private)
        }
        val clear = String(decCipher.doFinal(Base64.getDecoder().decode(cipherB64)), StandardCharsets.UTF_8)
        assertEquals("leadeon1990000000020261028110405", clear)

        val prodCipherBytes = Base64.getDecoder().decode(CmccAppDirectAuth.encryptPhone("19900000000", cal.timeInMillis))
        assertEquals(128, prodCipherBytes.size)
    }

    @Test
    fun wireRequest_usesLegacyAesForHeaderTokenAndVersion14ForBodyWithoutSlashCorruption() {
        val url = "https://client.app.coc.10086.cn/biz-orange/LN/test"
        val env = CmccAppDirectAuth.buildEnvelopeMap(
            body = mapOf("x" to "你好"),
            deviceId = "0123456789abcdef",
            xk = "key",
            cookie = "JSESSIONID= abc== ; UID=u",
            loginComponent = true
        )
        val (cipherBody, headers) = CmccAppDirectAuth.buildWireRequest(
            fullUrl = url,
            path = "/biz-orange/LN/test",
            envelope = env,
            xk = "key",
            cookie = "JSESSIONID= abc== ; UID=u",
            millis = 123L,
            nonce = "12345678",
            version = 14
        )
        assertEquals("14", headers["x-qen"])
        assertEquals(
            "key_/biz-orange/LN/test_123_12345678",
            CmccAppDirectAuth.aesDecrypt(headers.getValue("x-token"), CmccAppDirectAuth.REQUEST_KEY, CmccAppDirectAuth.IV)
        )
        assertEquals(
            CmccAppDirectAuth.md5Hex("${headers.getValue("x-token")}_123_12345678_abc=="),
            headers["x-sign"]
        )
        val clearJsonStr = CmccAppDirectAuth.aesDecrypt(
            cipherBody,
            CmccAppDirectAuth.REQUEST_KEY_14,
            CmccAppDirectAuth.IV_14
        )
        assertNotNull(clearJsonStr)
        assertFalse(clearJsonStr!!.contains("\\/"))
        assertEquals(
            CmccAppDirectAuth.md5Hex("${url}_${clearJsonStr}_Leadeon/SecurityOrganization"),
            headers["xs"]
        )
        val parsed = JSONObject(clearJsonStr)
        assertEquals("BI2021SA000055", parsed.getString("componentID"))
        assertEquals("99999999999", parsed.getString("tel"))
        assertEquals("你好", parsed.getJSONObject("reqBody").getString("x"))
    }

    @Test
    fun mergeAppCookie_preservesEmbeddedUidTicketIdAndSessionTypeAcrossRotations() {
        val initial = CmccAppDirectAuth.mergeAppCookie(
            "",
            listOf("JSESSIONID=old-sid; Path=/; HttpOnly; UID=uid-1; ticketID=ticket-1; SessionType=1")
        )
        assertTrue(initial.contains("JSESSIONID=old-sid"))
        assertTrue(initial.contains("UID=uid-1"))
        assertTrue(initial.contains("ticketID=ticket-1"))
        assertTrue(initial.contains("SessionType=1"))
        assertFalse(initial.contains("Path="))
        assertFalse(initial.contains("HttpOnly"))

        val rotated = CmccAppDirectAuth.mergeAppCookie(
            initial,
            listOf("JSESSIONID=new-sid; Path=/; HttpOnly", "ticketID=ticket-2")
        )
        assertTrue(rotated.contains("JSESSIONID=new-sid"))
        assertFalse(rotated.contains("JSESSIONID=old-sid"))
        assertTrue(rotated.contains("UID=uid-1"))
        assertTrue(rotated.contains("ticketID=ticket-2"))
        assertTrue(rotated.contains("SessionType=1"))
    }

    @Test
    fun refreshTokenLifecycle_roundTripsThroughStoragePasteParserHealthAndRedaction() {
        val ctx = CmccAppDirectAuth.RefreshContext(
            phone = "13800138000",
            deviceId = "0123456789abcdef",
            xk = "ssv-xk-token#1",
            refreshToken = "refresh-secret-token-998877",
            validityTerm = "2592000",
            provinceCode = "250",
            cityCode = "0250",
            refreshedAtMs = 1797600000000L
        )
        val serialized = CmccAppDirectAuth.serializeRefreshToken(ctx)
        val parsed = CmccAppDirectAuth.tryParseRefreshToken(serialized)
        assertNotNull(parsed)
        assertEquals(ctx, parsed)

        val account = CarrierAccount(
            id = "m-direct",
            name = "移动长效",
            carrier = Carrier.MOBILE,
            authMode = AuthMode.DIRECT_LOGIN,
            phone = "13800138000",
            cookie = "JSESSIONID=sid1; UID=u1; ticketID=t1; SessionType=1",
            token = serialized,
            extraJson = """{"cmccAppDirect":true,"provinceCode":"250"}"""
        )

        val health = SessionHealthAnalyzer.analyze(account)
        assertTrue(health.isLongLived)
        assertEquals("移动App 12.5 · 免抓包长效", health.badgeText)

        val h5ShortAccount = CarrierAccount(
            id = "m-h5",
            name = "移动微厅",
            carrier = Carrier.MOBILE,
            authMode = AuthMode.DIRECT_LOGIN,
            phone = "13800138000",
            cookie = "JSESSIONID=h5sid",
            extraJson = """{"mobileH5Gateway":true}"""
        )
        val h5Health = SessionHealthAnalyzer.analyze(h5ShortAccount)
        assertFalse(h5Health.isLongLived)
        assertTrue(h5Health.badgeText.contains("30分钟"))

        val rotatedCtx = ctx.copy(refreshToken = "rotated-refresh-token-112233#part2")
        val rotatedTokenStr = CmccAppDirectAuth.serializeRefreshToken(rotatedCtx)
        val rotatedAccount = FlowStorage.applyRotatedCredentialsToAccount(
            existing = account,
            updatedCookieRaw = "JSESSIONID=sid2; UID=u1; ticketID=t1; SessionType=1",
            updatedTokenRaw = rotatedTokenStr
        )
        assertEquals(rotatedTokenStr, rotatedAccount.token)
        assertEquals(rotatedCtx, CmccAppDirectAuth.tryParseRefreshToken(rotatedAccount.token))

        val pasteParsed = CredentialPasteParser.parse(
            rawInput = rotatedTokenStr,
            selectedCarrier = Carrier.UNICOM
        )
        assertEquals(Carrier.MOBILE, pasteParsed.carrier)
        assertTrue(pasteParsed.isCmccEnvelope)
        assertEquals("13800138000", pasteParsed.phone)

        val redacted = RedactedLogFormatter.redact(
            """{"retCode":"000000","rspBody":{"refreshToken":"MySuperSecretRefresh99","ssv":"ServerSessionKey88","riskToken":"SliderRiskToken77"}}"""
        )
        assertFalse(redacted.contains("MySuperSecretRefresh99"))
        assertFalse(redacted.contains("ServerSessionKey88"))
        assertFalse(redacted.contains("SliderRiskToken77"))
    }

    @Test
    fun cmccCaptchaLocalProxy_servesSameOriginHtmlForwardsCustomHeadersAndPostBodyWithout404() {
        val captured = java.util.concurrent.CopyOnWriteArrayList<CmccCaptchaLocalProxy.UpstreamRequest>()
        CmccCaptchaLocalProxy(
            appId = "02aecbb71abe2113e42a602056797e09",
            isDark = true,
            upstreamOrigin = "https://yxfk.market.chinamobile.com:8081",
            upstreamFetcher = { req ->
                captured += req
                CmccCaptchaLocalProxy.UpstreamResponse(
                    statusCode = 200,
                    contentType = "application/json",
                    body = """{"status":1,"token":"ok"}""".toByteArray(StandardCharsets.UTF_8)
                )
            }
        ).use { proxy ->
            // 1) Entry HTML loads 200 OK (and repeated reloads never 404)
            repeat(2) {
                val htmlConn = java.net.URL(proxy.entryUrl).openConnection() as java.net.HttpURLConnection
                assertEquals(200, htmlConn.responseCode)
                val html = htmlConn.inputStream.bufferedReader().readText()
                assertTrue(html.contains("/login-verification/mgt/"))
                assertTrue(html.contains("02aecbb71abe2113e42a602056797e09"))
            }

            // 2) Wrong secret token is rejected with 403
            val badConn = java.net.URL("http://127.0.0.1:${proxy.port}/login-captcha.html?k=wrong").openConnection() as java.net.HttpURLConnection
            assertEquals(403, badConn.responseCode)

            // 3) GET udid/m1 forwards appId & param headers + Origin: https://login.10086.cn without Cookie
            val devConn = java.net.URL("http://127.0.0.1:${proxy.port}/login-verification/mgt/decision-engine/udid/m1?ts=1")
                .openConnection() as java.net.HttpURLConnection
            devConn.setRequestProperty("appId", "02aecbb71abe2113e42a602056797e09")
            devConn.setRequestProperty("param", "enc-param-value")
            devConn.setRequestProperty("Cookie", "local_secret=should_not_leak")
            assertEquals(200, devConn.responseCode)

            // 4) POST api/v1 forwards full request body intact
            val postConn = java.net.URL("http://127.0.0.1:${proxy.port}/login-verification/mgt/decision-captcha/api/v1")
                .openConnection() as java.net.HttpURLConnection
            postConn.requestMethod = "POST"
            postConn.doOutput = true
            postConn.setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
            val postPayload = "sid=123&track=s_v3%23abc"
            postConn.outputStream.use { it.write(postPayload.toByteArray(StandardCharsets.UTF_8)) }
            assertEquals(200, postConn.responseCode)
            assertEquals("""{"status":1,"token":"ok"}""", postConn.inputStream.bufferedReader().readText())
        }

        assertEquals(2, captured.size)
        val devReq = captured[0]
        assertEquals("GET", devReq.method)
        assertEquals("https://yxfk.market.chinamobile.com:8081/mgt/decision-engine/udid/m1?ts=1", devReq.url)
        assertEquals("https://login.10086.cn", devReq.headers["Origin"])
        assertEquals("https://login.10086.cn/", devReq.headers["Referer"])
        assertEquals("02aecbb71abe2113e42a602056797e09", devReq.headers["appId"])
        assertEquals("enc-param-value", devReq.headers["param"])
        assertFalse(devReq.headers.containsKey("Cookie"))

        val verifyReq = captured[1]
        assertEquals("POST", verifyReq.method)
        assertEquals("https://yxfk.market.chinamobile.com:8081/mgt/decision-captcha/api/v1", verifyReq.url)
        assertEquals("sid=123&track=s_v3%23abc", String(verifyReq.body!!, StandardCharsets.UTF_8))
    }

    @Test
    fun cmccCaptchaLocalProxy_htmlLocksVerifyWidthToPreventDragFlexCollapse() {
        CmccCaptchaLocalProxy(
            appId = "02aecbb71abe2113e42a602056797e09",
            isDark = false
        ).use { proxy ->
            val htmlConn = java.net.URL(proxy.entryUrl).openConnection() as java.net.HttpURLConnection
            assertEquals(200, htmlConn.responseCode)
            val html = htmlConn.inputStream.bufferedReader().readText()

            val verifyRule = Regex("#verify\\s*\\{[^}]*\\}").find(html)?.value.orEmpty()
            assertTrue("Expected #verify CSS rule in HTML", verifyRule.isNotEmpty())
            assertTrue(verifyRule.contains("display: block;"))
            assertTrue(verifyRule.contains("flex: 0 0 auto;"))
            assertTrue(verifyRule.contains("width: 300px;"))
            assertFalse("#verify must not use display: flex (shrinks/collapses on drag)", verifyRule.contains("display: flex"))

            assertTrue(html.contains("#verify > div:not([class*=\"overlay\"]):not([class*=\"popup\"])"))
            assertTrue(html.contains("overflow-x: hidden;"))
            assertTrue(html.contains("min-height: 100%;"))
            assertTrue(html.contains("window.innerWidth || document.documentElement.clientWidth || 360"))
            assertTrue(html.contains("if (!vw || vw < 260) vw = 360;"))
            assertTrue(html.contains("verifyEl.style.width = w + 'px';"))
            assertTrue(html.contains(".zw_captcha_loading-style-popup"))
        }
    }
}
