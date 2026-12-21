package com.iosflow.monitor

import com.iosflow.monitor.data.FlowCalculator
import com.iosflow.monitor.model.AuthMode
import com.iosflow.monitor.model.BucketCategory
import com.iosflow.monitor.model.Carrier
import com.iosflow.monitor.model.CarrierAccount
import com.iosflow.monitor.model.QueryResult
import com.iosflow.monitor.model.SubPackageItem
import com.iosflow.monitor.network.CmccAppDirectAuth
import com.iosflow.monitor.network.CmccCaptchaLocalProxy
import com.iosflow.monitor.network.HttpClientProvider
import com.iosflow.monitor.network.MobileClient
import com.iosflow.monitor.network.MultiCarrierRepository
import com.iosflow.monitor.network.TelecomClient
import com.iosflow.monitor.network.UnicomClient
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.HttpURLConnection
import java.net.URL
import java.nio.charset.StandardCharsets

class ProtocolSentinelAndRotationTest {

    @Test
    fun cmcc20085_handles9999GbUnlimitedSentinelDirectionalUnlimitedWlanFilterAnd99999VoiceSentinel() {
        val rspBody = JSONObject(
            """
            {
              "newPlanRemainQryRes": {
                "planRemianFlowListRes": {
                  "planRemianFlowRes": [
                    {
                      "flowtype": "0",
                      "unit": "04",
                      "planRemianFlowInfoRes": [
                        {
                          "planName": "全球通无限尊享版",
                          "flowInfoRes": [
                            {
                              "flowName": "国内通用流量",
                              "unit": "04",
                              "totalRes": "9999",
                              "usedRes": "12.5",
                              "remainRes": "9986.5"
                            }
                          ]
                        }
                      ]
                    },
                    {
                      "flowtype": "1",
                      "unit": "04",
                      "planRemianFlowInfoRes": [
                        {
                          "planName": "咪咕视频畅看包",
                          "flowInfoRes": [
                            {
                              "flowName": "咪咕专属流量",
                              "unit": "04",
                              "totalRes": "N",
                              "usedRes": "3.0",
                              "remainRes": "N"
                            }
                          ]
                        }
                      ]
                    },
                    {
                      "flowtype": "3",
                      "unit": "04",
                      "flowSumNum": "50",
                      "flowUsdNum": "1",
                      "flowRemainNum": "49"
                    }
                  ]
                },
                "planRemianVoiceListRes": {
                  "planRemianVoiceInfoRes": [
                    { "voiceRemainNum": "320" },
                    { "voiceRemainNum": "99999" }
                  ]
                }
              }
            }
            """.trimIndent()
        )

        val items = mutableListOf<SubPackageItem>()
        val voiceMins = MobileClient.parseCmccAppPlanRemainRowsForTest(rspBody, items)
        assertEquals(320.0, voiceMins, 0.01)
        assertEquals(2, items.size)

        val dom = items[0]
        assertTrue(dom.isUnlimited)
        assertEquals(BucketCategory.UNLIMITED, dom.category)
        assertEquals(0.0, dom.remainMb, 0.01)
        assertEquals(12.5 * 1024.0, dom.usedMb, 0.1)

        val dir = items[1]
        assertTrue(dir.isUnlimited)
        assertEquals(BucketCategory.DIRECT, dir.category)
        assertEquals(3.0 * 1024.0, dir.usedMb, 0.1)
    }

    @Test
    fun cmcc20085_preservesCappedChangXiangAndIdenticalSiblingPacks() {
        val rspBody = JSONObject(
            """
            {
              "newPlanRemainQryRes": {
                "planRemianFlowListRes": {
                  "planRemianFlowRes": [
                    {
                      "flowtype": "0",
                      "unit": "04",
                      "planRemianFlowInfoRes": [
                        {
                          "planName": "5G畅享280元套餐",
                          "flowInfoRes": [
                            {
                              "flowName": "国内通用流量(不限APP)",
                              "unit": "04",
                              "totalRes": "30",
                              "usedRes": "5",
                              "remainRes": "25"
                            }
                          ]
                        },
                        {
                          "planName": "30GB行业应用流量包",
                          "flowInfoRes": [
                            {
                              "flowName": "国内通用流量",
                              "unit": "04",
                              "totalRes": "30",
                              "usedRes": "0",
                              "remainRes": "30"
                            }
                          ]
                        },
                        {
                          "planName": "30GB行业应用流量包",
                          "flowInfoRes": [
                            {
                              "flowName": "国内通用流量",
                              "unit": "04",
                              "totalRes": "30",
                              "usedRes": "0",
                              "remainRes": "30"
                            }
                          ]
                        }
                      ]
                    }
                  ]
                }
              }
            }
            """.trimIndent()
        )

        val items = mutableListOf<SubPackageItem>()
        MobileClient.parseCmccAppPlanRemainRowsForTest(rspBody, items)
        assertEquals(3, items.size)
        assertFalse(items[0].isUnlimited)
        assertEquals(BucketCategory.DOMESTIC, items[0].category)
        assertEquals(25.0 * 1024.0, items[0].remainMb, 0.1)
        assertEquals(85.0 * 1024.0, items.sumOf { it.remainMb }, 0.1)
    }

    @Test
    fun unicom_twAndRzbOverageNotMisclassifiedAsUnlimited_andViceCardRoleRespected() {
        val account = CarrierAccount(
            id = "u-edge",
            name = "联通测试",
            carrier = Carrier.UNICOM,
            authMode = AuthMode.MANUAL_COOKIE,
            phone = "18600001234",
            cookie = "ecs_token=t1"
        )
        val rawJson = """
            {
              "packageName": "联通冰激凌套餐",
              "resources": [
                {
                  "type": "flow",
                  "details": [
                    {
                      "flowType": "1",
                      "feePolicyName": "套餐内通用流量",
                      "total": "10240",
                      "use": "10240",
                      "remain": "0",
                      "beforeTotal": "0",
                      "beforeUse": "0",
                      "beforeRemain": "0",
                      "viceCardlist": [
                        { "usernumber": "18600009999", "use": "2048", "mainCard": "0", "cardType": "副卡" }
                      ]
                    }
                  ]
                }
              ],
              "TwResources": [
                {
                  "type": "flow",
                  "details": [
                    {
                      "flowType": "1",
                      "feePolicyName": "套餐外国内流量",
                      "total": "0",
                      "use": "256",
                      "remain": "0"
                    }
                  ]
                }
              ],
              "RzbResources": [
                {
                  "type": "flow",
                  "details": [
                    {
                      "flowType": "1",
                      "feePolicyName": "1元1GB日租包",
                      "total": "0",
                      "use": "512",
                      "remain": "0"
                    }
                  ]
                }
              ]
            }
        """.trimIndent()

        val result = UnicomClient.parseFlowResponseForTest(account, rawJson)
        assertTrue(result is QueryResult.Success)
        val snap = (result as QueryResult.Success).snapshot
        assertEquals(3, snap.items.size)

        val inPlan = snap.items[0]
        assertEquals(-1.0, inPlan.carryOverRemainMb, 0.01)
        assertEquals(1, inPlan.sharedCards.size)
        assertTrue(inPlan.sharedCards[0].label.startsWith("副卡"))

        val tw = snap.items.first { it.category == BucketCategory.OUT_OF_PLAN }
        assertFalse(tw.isUnlimited)
        assertEquals(256.0, tw.usedMb, 0.01)

        val rzb = snap.items.first { it.category == BucketCategory.DAILY_RENT }
        assertFalse(rzb.isUnlimited)
        assertEquals(512.0, rzb.usedMb, 0.01)

        // Paid overage + daily rent must contribute to domesticUsedMb and never be hidden as unlimited free traffic
        assertEquals(10240.0 + 256.0 + 512.0, snap.domesticUsedMb, 0.01)
    }

    @Test
    fun unicom_viceCardflagDistinguishesPrimaryFromCurrentLogin_andNeverGuessesIndexZero() {
        val secondaryAccount = CarrierAccount(
            id = "u-vice-login",
            name = "联通 0002",
            carrier = Carrier.UNICOM,
            authMode = AuthMode.MANUAL_COOKIE,
            phone = "13200000002",
            cookie = "ecs_token=t2"
        )
        // Secondary number is currently logged in and placed at index 0 by Unicom OCS,
        // while the real primary card (`viceCardflag == "1"`) sits at index 1.
        val ocsWithViceFirst = """
            {
              "packageName": "联通共享套餐",
              "resources": [
                {
                  "type": "flow",
                  "details": [
                    {
                      "flowType": "1",
                      "feePolicyName": "共享通用流量",
                      "total": "20480",
                      "use": "2048",
                      "remain": "18432",
                      "viceCardlist": [
                        { "usernumber": "132****0002", "use": "1536", "viceCardflag": "0", "currentLoginFlag": "1" },
                        { "usernumber": "131****0001", "use": "512", "viceCardflag": "1", "currentLoginFlag": "0" },
                        { "usernumber": "133****0003", "use": "0", "viceCardflag": "0", "currentLoginFlag": "0" }
                      ]
                    }
                  ]
                }
              ]
            }
        """.trimIndent()
        val res1 = UnicomClient.parseFlowResponseForTest(secondaryAccount, ocsWithViceFirst)
        assertTrue(res1 is QueryResult.Success)
        val cards1 = (res1 as QueryResult.Success).snapshot.items[0].sharedCards
        assertEquals(3, cards1.size)
        assertEquals("主卡131****0001", cards1[0].label)
        assertEquals(512.0, cards1[0].usedMb, 0.01)
        assertEquals("副卡132****0002", cards1[1].label)
        assertEquals(1536.0, cards1[1].usedMb, 0.01)
        assertEquals("副卡133****0003", cards1[2].label)
        assertEquals(0.0, cards1[2].usedMb, 0.01)

        // When no explicit role flag is present, never falsely promote index 0 to 主卡.
        val ocsNoRoleFlags = """
            {
              "packageName": "联通共享套餐",
              "resources": [
                {
                  "type": "flow",
                  "details": [
                    {
                      "flowType": "1",
                      "feePolicyName": "共享通用流量",
                      "total": "20480",
                      "use": "2048",
                      "remain": "18432",
                      "viceCardlist": [
                        { "usernumber": "132****0002", "use": "1536", "currentLoginFlag": "1" },
                        { "usernumber": "131****0001", "use": "512", "currentLoginFlag": "0" }
                      ]
                    }
                  ]
                }
              ]
            }
        """.trimIndent()
        val res2 = UnicomClient.parseFlowResponseForTest(secondaryAccount, ocsNoRoleFlags)
        assertTrue(res2 is QueryResult.Success)
        val cards2 = (res2 as QueryResult.Success).snapshot.items[0].sharedCards
        assertEquals(2, cards2.size)
        assertEquals("当前132****0002", cards2[0].label)
        assertEquals("131****0001", cards2[1].label)
        assertFalse(cards2.any { it.label.startsWith("主卡") })

        // Ambiguous duplicate primary flags must also stay neutral instead of labeling multiple cards as 主卡.
        val ocsDupPrimary = """
            {
              "packageName": "联通共享套餐",
              "resources": [
                {
                  "type": "flow",
                  "details": [
                    {
                      "flowType": "1",
                      "feePolicyName": "共享通用流量",
                      "total": "20480",
                      "use": "1024",
                      "remain": "19456",
                      "viceCardList": [
                        { "usernumber": "132****0002", "use": "512", "viceCardflag": 1, "currentLoginFlag": 1 },
                        { "usernumber": "131****0001", "use": "512", "viceCardflag": 1, "currentLoginFlag": 0 }
                      ]
                    }
                  ]
                }
              ]
            }
        """.trimIndent()
        val res3 = UnicomClient.parseFlowResponseForTest(secondaryAccount, ocsDupPrimary)
        assertTrue(res3 is QueryResult.Success)
        val cards3 = (res3 as QueryResult.Success).snapshot.items[0].sharedCards
        assertEquals(2, cards3.size)
        assertFalse(cards3.any { it.label.startsWith("主卡") })
        assertEquals("当前132****0002", cards3[0].label)
        assertEquals("131****0001", cards3[1].label)
    }

    @Test
    fun telecom_9999BusyCodeNotAuthExpired_andCarryOverDisambiguated() {
        val busyJson = JSONObject("""{"resultCode":"9999","resultMsg":"系统繁忙，请稍后再试"}""")
        assertFalse(TelecomClient.isTelecomErrorAuthExpired(busyJson))
        val expiredJson = JSONObject("""{"resultCode":"X201","resultMsg":"会话已过期，请重新登录"}""")
        assertTrue(TelecomClient.isTelecomErrorAuthExpired(expiredJson))

        val v2Data = JSONObject(
            """
            {
              "ratableResourcePackages": [
                {
                  "title": "流量",
                  "productInfos": [
                    {
                      "productOFFName": "5G畅享129元套餐",
                      "ratableResourceName": "国内通用流量",
                      "unit": "MB",
                      "ratableAmount": "30720",
                      "usageAmount": "0",
                      "balanceAmount": "30720"
                    },
                    {
                      "productOFFName": "5G畅享129元套餐",
                      "ratableResourceName": "上月结转国内通用流量",
                      "unit": "MB",
                      "ratableAmount": "10240",
                      "usageAmount": "0",
                      "balanceAmount": "10240"
                    },
                    {
                      "productOFFName": "家庭网互拨",
                      "ratableResourceName": "亲情通话",
                      "unit": "分钟",
                      "balanceAmount": "99999"
                    }
                  ]
                }
              ]
            }
            """.trimIndent()
        )
        val (items, _, voiceMins) = TelecomClient.parseTelecomV2UserPackageForTest(v2Data)
        assertEquals(2, items.size)
        assertFalse(items[0].isUnlimited)
        assertEquals(40960.0, items.sumOf { it.remainMb }, 0.1)
        assertEquals(-1.0, voiceMins, 0.01)
    }

    @Test
    fun cookieMergeProxyOriginAndRepositoryBlankGuard_workCorrectly() {
        val mergedApp = CmccAppDirectAuth.mergeAppCookie(
            previous = "JSESSIONID=oldSid; UID=u1; ticketID=t1; tempKey=abc",
            setCookieHeaders = listOf(
                "tempKey=abc; Max-Age=0; Path=/",
                "JSESSIONID=newSid; Path=/"
            )
        )
        assertTrue(mergedApp.contains("JSESSIONID=newSid"))
        assertTrue(mergedApp.contains("UID=u1"))
        assertFalse(mergedApp.contains("tempKey"))

        val mergedHttp = HttpClientProvider.mergeCookies(
            oldCookie = "foo=bar; ecs_token=keepme",
            setCookieHeaders = listOf("foo=old; Expires=Wed, 01 Jan 2020 00:00:00 GMT")
        )
        assertFalse(mergedHttp.contains("foo="))
        assertTrue(mergedHttp.contains("ecs_token=keepme"))

        MultiCarrierRepository.clearForwardedCacheForTest()
        MultiCarrierRepository.recordCredentialRotation(
            accountId = "acc-blank-guard",
            previousCookie = "",
            updatedCookie = "JSESSIONID=rot1",
            previousToken = "tok0",
            updatedToken = "tok1"
        )
        val clearedByUser = CarrierAccount(
            id = "acc-blank-guard",
            name = "测试",
            carrier = Carrier.MOBILE,
            authMode = AuthMode.MANUAL_COOKIE,
            cookie = "",
            token = ""
        )
        val effective = MultiCarrierRepository.resolveEffectiveAccount(clearedByUser)
        assertEquals("", effective.cookie)
        assertEquals("", effective.token)

        CmccCaptchaLocalProxy(
            upstreamFetcher = {
                CmccCaptchaLocalProxy.UpstreamResponse(200, "application/json", "{}".toByteArray())
            }
        ).use { proxy ->
            java.net.Socket("127.0.0.1", proxy.port).use { sock ->
                val req = "POST /login-verification/mgt/decision-captcha/api/v1 HTTP/1.1\r\n" +
                    "Host: 127.0.0.1:${proxy.port}\r\n" +
                    "Origin: https://evil.example.com\r\n" +
                    "Content-Length: 0\r\n\r\n"
                sock.getOutputStream().write(req.toByteArray(StandardCharsets.ISO_8859_1))
                val statusLine = sock.getInputStream().bufferedReader(StandardCharsets.ISO_8859_1).readLine()
                assertTrue(statusLine.contains("403"))
            }
        }

        assertTrue(FlowCalculator.isNonTrafficUnit("天"))
        assertTrue(FlowCalculator.isNonTrafficResourceTitle("套餐有效天数"))
    }
}
