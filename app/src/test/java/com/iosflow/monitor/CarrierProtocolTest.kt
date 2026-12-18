package com.iosflow.monitor

import com.iosflow.monitor.data.BackupCodec
import com.iosflow.monitor.data.FlowCalculator
import com.iosflow.monitor.data.FlowStorage
import com.iosflow.monitor.model.AuthMode
import com.iosflow.monitor.model.BucketCategory
import com.iosflow.monitor.model.Carrier
import com.iosflow.monitor.model.CarrierAccount
import com.iosflow.monitor.model.DailyFlowStat
import com.iosflow.monitor.model.FlowHistoryEntry
import com.iosflow.monitor.model.FlowSnapshot
import com.iosflow.monitor.model.MonitorSettings
import com.iosflow.monitor.model.QueryResult
import com.iosflow.monitor.model.SubPackageItem
import com.iosflow.monitor.network.CarrierAuthService
import com.iosflow.monitor.network.KeepAliveCookieInspector
import com.iosflow.monitor.network.MobileClient
import com.iosflow.monitor.network.NetworkEnvInspector
import com.iosflow.monitor.network.RedactedLogFormatter
import com.iosflow.monitor.network.SessionHealthAnalyzer
import com.iosflow.monitor.network.TelecomClient
import com.iosflow.monitor.network.UnicomClient
import com.iosflow.monitor.network.WebhookNotifier
import java.security.MessageDigest
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

class CarrierProtocolTest {

    @Test
    fun telecomTransNumber_roundTripsPhoneAndCode() {
        val phone = "18900001234"
        val encoded = CarrierAuthService.transNumber(phone, encode = true)
        assertEquals("3:;22223456", encoded)
        assertEquals(phone, CarrierAuthService.transNumber(encoded, encode = false))
    }

    @Test
    fun mobileWxUniFingerprint_matchesFivePartFormat() {
        val fp = MobileClient.generateWxUniFingerprint("Chrome/130.0.0.0")
        val parts = fp.split("-")
        assertEquals(5, parts.size)
        assertEquals(15, parts[4].length)
        assertTrue(parts[4].all { it.isDigit() })
    }

    @Test
    fun mobileWxDecrypt_handlesBase64AndHexAndPlainJson() {
        val sampleJson = """{"data":{"resultData":{"curPlanName":"神州行自由选8元"}}}"""
        val keySpec = SecretKeySpec("1234123412ABCDEF".toByteArray(Charsets.UTF_8), "AES")
        val ivSpec = IvParameterSpec("ABCDEF1234123412".toByteArray(Charsets.UTF_8))
        val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
        cipher.init(Cipher.ENCRYPT_MODE, keySpec, ivSpec)
        val encrypted = cipher.doFinal(sampleJson.toByteArray(Charsets.UTF_8))

        val b64 = Base64.getEncoder().encodeToString(encrypted).trimEnd('=')
        assertEquals(sampleJson, MobileClient.decryptWxPayload(b64))

        val hex = encrypted.joinToString("") { "%02x".format(it) }
        assertEquals(sampleJson, MobileClient.decryptWxPayload(hex))

        assertEquals(sampleJson, MobileClient.decryptWxPayload(sampleJson))
    }

    @Test
    fun unicomParseOnlineRecordJson_parsesRecordsAndNormalizesWarmTip() {
        val raw = """
            {
              "code": "0000",
              "data": {
                "queryTime": "2026-12-16 23:40:00",
                "onlineRecordNum": 2,
                "warmTip": "第一行提示<br/>第二行提示<br>第三行",
                "onlineRecord": [
                  {"flowType": "定向免流", "webSite": "v.qq.com", "urlType": "视频", "startTime": "23:10:00"},
                  {"flowType": "国内通用", "webSite": "example.com", "urlType": "网页", "startTime": "23:12:00"}
                ]
              }
            }
        """.trimIndent()
        val res = UnicomClient.parseOnlineRecordJson(raw)
        assertTrue(res.isSuccess)
        val report = res.getOrThrow()
        assertEquals(2, report.totalCount)
        assertEquals(2, report.records.size)
        assertEquals("定向免流", report.records[0].flowType)
        assertEquals("v.qq.com", report.records[0].webSite)
        assertTrue(report.warmTip.contains("\n"))
        assertFalse(report.warmTip.contains("<br"))
    }

    @Test
    fun unicomParseOnlineRecordJson_detects999999AuthExpiredSentinel() {
        val res = UnicomClient.parseOnlineRecordJson("999999")
        assertTrue(res.isFailure)
        assertEquals("AUTH_999999", res.exceptionOrNull()?.message)
    }

    @Test
    fun unicomParseOnlineRecordJson_extractsBusinessRspDescError() {
        val raw = """{"code":"9001","data":{"rspdesc":"系统繁忙，请稍后再试"}}"""
        val res = UnicomClient.parseOnlineRecordJson(raw)
        assertTrue(res.isFailure)
        assertEquals("系统繁忙，请稍后再试", res.exceptionOrNull()?.message)
    }

    @Test
    fun unicomParseFlowResponse_excludesInPlanAndUnsharedVoiceAndSmsFromTraffic() {
        val acc = CarrierAccount(
            id = "u_voice_test",
            name = "联通测试",
            carrier = Carrier.UNICOM,
            authMode = AuthMode.DIRECT_LOGIN
        )
        val raw = """
            {
              "packageName": "5G畅爽冰激凌129元套餐",
              "time": "2026-12-17 22:20:00",
              "resources": [
                {
                  "type": "flow",
                  "details": [
                    {"flowType": "1", "elemType": "3", "feePolicyName": "5G流量王套餐", "addUpItemName": "国内通用流量", "total": "30720", "use": "2048", "remain": "28672", "unit": "MB"},
                    {"flowType": "2", "elemType": "3", "feePolicyName": "微信语音定向流量", "addUpItemName": "微信语音定向流量", "total": "10240", "use": "512", "remain": "9728", "unit": "MB"}
                  ]
                },
                {
                  "type": "voice",
                  "details": [
                    {"elemType": "1", "feePolicyName": "5G流量王套餐", "addUpItemName": "国内语音", "total": "500", "use": "120", "remain": "380", "unit": "分钟"}
                  ]
                },
                {
                  "type": "sms",
                  "details": [
                    {"elemType": "2", "feePolicyName": "国内短彩信", "addUpItemName": "国内短信", "total": "100", "use": "5", "remain": "95", "unit": "条"}
                  ]
                }
              ],
              "unshared": [
                {
                  "details": [
                    {"feePolicyName": "全国亲情网互拨", "total": "300", "use": "30", "remain": "270"}
                  ]
                }
              ]
            }
        """.trimIndent()

        val res = UnicomClient.parseFlowResponseForTest(acc, raw)
        assertTrue(res is QueryResult.Success)
        val snap = (res as QueryResult.Success).snapshot
        assertEquals(listOf("5G流量王套餐", "微信语音定向流量"), snap.items.map { it.title })
        assertEquals(2048.0, snap.domesticUsedMb, 0.01)
        assertEquals(28672.0, snap.domesticRemainMb, 0.01)
        assertEquals(512.0, snap.directUsedMb, 0.01)
        assertEquals(2560.0, snap.totalUsedMb, 0.01)
        assertEquals("650分钟", snap.voiceText)
    }

    @Test
    fun telecomV2AndGeneralParsers_excludeVoiceAndSmsRatablePackagesFromTraffic() {
        val v2Data = JSONObject(
            """
            {
              "productOFFRatable": {
                "ratableResourcePackages": [
                  {
                    "title": "国内通话",
                    "ratableResourceType": "1",
                    "unitName": "分钟",
                    "usageAmount": "85",
                    "balanceAmount": "415",
                    "productInfos": [
                      {
                        "productOFFName": "5G畅享129元套餐",
                        "ratableResourceName": "国内通话",
                        "usageAmount": "85",
                        "balanceAmount": "415",
                        "ratableAmount": "500"
                      }
                    ]
                  },
                  {
                    "title": "国内通用流量",
                    "ratableResourceType": "3",
                    "usageAmount": "1048576",
                    "balanceAmount": "29360128",
                    "productInfos": [
                      {
                        "productOFFName": "5G畅享129元套餐",
                        "ratableResourceName": "5G国内通用流量",
                        "usageAmount": "1048576",
                        "balanceAmount": "29360128",
                        "ratableAmount": "30408704"
                      },
                      {
                        "productOFFName": "5G畅享129元套餐-国内通话",
                        "usageAmount": "60",
                        "balanceAmount": "240",
                        "ratableAmount": "300"
                      }
                    ]
                  },
                  {
                    "title": "国内短彩信",
                    "ratableResourceType": "2",
                    "unitName": "条",
                    "usageAmount": "3",
                    "balanceAmount": "97",
                    "productInfos": []
                  }
                ]
              }
            }
            """.trimIndent()
        )

        val (v2Items, v2Totals, v2Voice) = TelecomClient.parseTelecomV2UserPackageForTest(v2Data)
        assertEquals(1, v2Items.size)
        assertEquals("5G畅享129元套餐", v2Items[0].title)
        assertEquals(BucketCategory.DOMESTIC, v2Items[0].category)
        assertEquals(1024.0, v2Items[0].usedMb, 0.01)
        assertEquals(28672.0, v2Items[0].remainMb, 0.01)
        assertEquals(1024.0, v2Totals[0], 0.01)
        assertEquals(28672.0, v2Totals[1], 0.01)
        assertEquals(655.0, v2Voice, 0.01)

        val h5Root = JSONObject(
            """
            {
              "responseData": {
                "data": {
                  "productName": "天翼畅享套餐",
                  "flowInfo": {
                    "flowList": [
                      {"title": "国内通用流量", "leftTitle": "已用", "leftTitleHh": "2GB", "rightTitle": "剩余", "rightTitleHh": "18GB"},
                      {"title": "5G视频通话", "leftTitle": "已用", "leftTitleHh": "15分钟", "rightTitle": "剩余", "rightTitleHh": "285分钟"},
                      {"title": "套餐内国内主叫", "used": "50", "balance": "150", "unit": "分钟"}
                    ]
                  }
                }
              }
            }
            """.trimIndent()
        )
        val snap = TelecomClient.parseTelecomJsonForTest(h5Root)
        assertEquals(listOf("国内通用流量"), snap.items.map { it.title })
        assertEquals(2048.0, snap.domesticUsedMb, 0.01)
    }

    @Test
    fun mobileShopAndGenericParsers_excludeVoiceVideoCallAndCallerMinutesWhileKeepingTariffFlow() {
        val shopArr = JSONArray(
            """
            [
              {
                "type": "1",
                "arr": [
                  {
                    "mealName": "全球通畅聊通话套餐",
                    "resInfos": [
                      {
                        "resCode": "04",
                        "resConName": "移动数据流量",
                        "resConInfo": {"useMeal": "1024", "balMeal": "9216", "totalMeal": "10240", "unit": "04"}
                      },
                      {
                        "resCode": "",
                        "resConName": "5G视频通话",
                        "resConInfo": {"useMeal": "20", "balMeal": "180", "totalMeal": "200"}
                      },
                      {
                        "resCode": "",
                        "resConName": "套餐内资源",
                        "secResInfos": [
                          {"resConName": "国内主叫通话", "resConInfo": {"useMeal": "80", "balMeal": "220", "totalMeal": "300"}},
                          {"resConName": "10-抖音定向流量", "resConInfo": {"useMeal": "500", "balMeal": "9740", "totalMeal": "10240", "unit": "04"}}
                        ]
                      }
                    ]
                  }
                ]
              }
            ]
            """.trimIndent()
        )
        val shopSnap = MobileClient.parseShopPlanBalForTest(shopArr, "全球通畅聊通话套餐")
        assertEquals(
            listOf("全球通畅聊通话套餐", "全球通畅聊通话套餐 · 抖音定向流量"),
            shopSnap.items.map { it.title }
        )
        assertEquals(1024.0, shopSnap.domesticUsedMb, 0.01)
        assertEquals(500.0, shopSnap.directUsedMb, 0.01)

        val appRoot = JSONObject(
            """
            {
              "newPlanRemainQryRes": {
                "planRemianFlowListRes": {
                  "planRemianFlowRes": [
                    {"flowtype": "1", "flowTypeDesc": "国内通用流量", "flowSumNum": "20", "flowUsdNum": "5", "flowRemainNum": "15", "unit": "04"},
                    {"flowtype": "9", "flowTypeDesc": "国内通话", "flowSumNum": "300", "flowUsdNum": "40", "flowRemainNum": "260", "unit": "01"}
                  ]
                },
                "planRemianVoiceListRes": {
                  "planRemianVoiceInfoRes": [
                    {"voiceSumNum": "300", "voiceUsdNum": "40", "voiceRemainNum": "260"}
                  ]
                }
              },
              "resourcesInfo": [
                {
                  "resourcesCode": "01",
                  "resourcesName": "语音资源",
                  "secResourcesInfo": [
                    {"secResourcesName": "5G套餐国内主叫", "resConInfo": {"totalRes": "300", "usedRes": "40", "remainRes": "260"}},
                    {"secResourcesName": "国内通用主叫", "resConInfo": {"totalRes": "100", "usedRes": "10", "remainRes": "90"}}
                  ]
                }
              ]
            }
            """.trimIndent()
        )
        val appSnap = MobileClient.parseMobileJsonForTest(appRoot)
        assertTrue(appSnap.items.none { it.title.contains("主叫") || it.title.contains("通话") })
        assertEquals(1, appSnap.items.size)
        assertEquals(5120.0, appSnap.domesticUsedMb, 0.01)
        assertEquals("260分钟", appSnap.voiceText)
    }

    @Test
    fun mobileH5Gateway_cryptoAndSignedHeaders_matchOfficialProtocol() {
        val xk = "11111111-2222-3333-4444-555555555555"
        val path = "/biz-orange/LH/uamrandcodeH5/sendMsgLoginH5"
        val fixedTime = "1797520000000"
        val fixedNonce = "12345678"

        val headersNoSid = MobileClient.buildCmccH5SignedHeaders(
            path = path,
            xk = xk,
            jsessionId = null,
            fixedTime = fixedTime,
            fixedNonce = fixedNonce
        )
        assertEquals("1", headersNoSid["x-qen"])
        assertEquals(fixedTime, headersNoSid["x-time"])
        assertEquals(fixedNonce, headersNoSid["x-nonce"])
        assertEquals("https://wx.10086.cn", headersNoSid["Origin"])

        val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
        cipher.init(
            Cipher.DECRYPT_MODE,
            SecretKeySpec("foorettD7vcBawt3".toByteArray(Charsets.UTF_8), "AES"),
            IvParameterSpec("9791027341711819".toByteArray(Charsets.UTF_8))
        )
        val decodedToken = String(cipher.doFinal(Base64.getDecoder().decode(headersNoSid["x-token"])), Charsets.UTF_8)
        assertEquals("${xk}_${path}_${fixedTime}_${fixedNonce}", decodedToken)

        fun md5Hex(s: String): String = MessageDigest.getInstance("MD5")
            .digest(s.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }

        assertEquals(md5Hex("${headersNoSid["x-token"]}_${fixedTime}_${fixedNonce}_null"), headersNoSid["x-sign"])

        val headersWithSid = MobileClient.buildCmccH5SignedHeaders(
            path = "/biz-orange/BH/newPlanRemainQry/getNewPlanRemainQry",
            xk = xk,
            jsessionId = "JSID_ABC_123",
            fixedTime = fixedTime,
            fixedNonce = fixedNonce
        )
        assertEquals(md5Hex("${headersWithSid["x-token"]}_${fixedTime}_${fixedNonce}_JSID_ABC_123"), headersWithSid["x-sign"])

        val sampleJson = """{"retCode":"000000","rspBody":{"sx":"sx_ok"}}"""
        val encRespCipher = Cipher.getInstance("AES/CBC/PKCS5Padding").apply {
            init(
                Cipher.ENCRYPT_MODE,
                SecretKeySpec("UVic06tpXgMNiApm".toByteArray(Charsets.UTF_8), "AES"),
                IvParameterSpec("9791027341711819".toByteArray(Charsets.UTF_8))
            )
        }
        val encB64 = Base64.getEncoder().encodeToString(encRespCipher.doFinal(sampleJson.toByteArray(Charsets.UTF_8)))
        assertEquals(sampleJson, MobileClient.decryptCmccH5Response("""{"body":"$encB64"}"""))
    }

    @Test
    fun mobileH5PlanRemainParser_parsesLeafPackagesAndFlowTypesWithoutDoubleCounting() {
        val rspBody = JSONObject(
            """
            {
              "newPlanRemainQryRes": {
                "planRemianFlowListRes": [
                  {
                    "planRemianFlowRes": [
                      {
                        "flowtype": "0",
                        "flowSumNum": "30",
                        "flowUsdNum": "5",
                        "flowRemainNum": "25",
                        "unit": "04",
                        "planRemianFlowInfoRes": [
                          {
                            "planName": "5G智享套餐",
                            "flowInfoRes": [
                              {"flowName": "套内国内通用流量", "totalRes": "30", "usedRes": "5", "remainRes": "25", "unit": "04"}
                            ]
                          }
                        ]
                      },
                      {
                        "flowtype": "1",
                        "flowSumNum": "30",
                        "flowUsdNum": "2",
                        "flowRemainNum": "28",
                        "unit": "04",
                        "planRemianFlowInfoRes": [
                          {
                            "planName": "咪咕定向礼包",
                            "flowInfoRes": [
                              {"flowName": "咪咕视频定向流量", "totalRes": "30", "usedRes": "2", "remainRes": "28", "unit": "04"}
                            ]
                          }
                        ]
                      }
                    ]
                  }
                ],
                "planRemianVoiceListRes": [
                  {
                    "planRemianVoiceInfoRes": [
                      {"voiceSumNum": "500", "voiceUsdNum": "120", "voiceRemainNum": "380"}
                    ]
                  }
                ]
              }
            }
            """.trimIndent()
        )
        val items = mutableListOf<SubPackageItem>()
        val voice = MobileClient.parseCmccAppPlanRemainRowsForTest(rspBody, items)
        assertEquals(2, items.size)
        assertEquals("5G智享套餐 · 套内国内通用流量", items[0].title)
        assertEquals(BucketCategory.DOMESTIC, items[0].category)
        assertEquals(5120.0, items[0].usedMb, 0.01)
        assertEquals("咪咕定向礼包 · 咪咕视频定向流量", items[1].title)
        assertEquals(BucketCategory.DIRECT, items[1].category)
        assertEquals(2048.0, items[1].usedMb, 0.01)
        assertEquals(380.0, voice, 0.01)
    }

    @Test
    fun mobileH5Gateway_accountDetectionHealthAndPreservation() {
        val account = CarrierAccount(
            id = "m_h5",
            name = "移动微厅",
            carrier = Carrier.MOBILE,
            authMode = AuthMode.DIRECT_LOGIN,
            phone = "13800138000",
            cookie = "JSESSIONID=sid123; UID=u1; ticketID=t1; telNum=enc",
            extraJson = """{"mobileH5Gateway":true,"mobileH5Xk":"xk-uuid","provinceCode":"200","cityCode":"020"}"""
        )
        assertTrue(MobileClient.isCmccH5GatewayAccount(account))
        assertEquals(null, MobileClient.tryParseCmccAutoLoginEnvelope(account.token))

        val health = SessionHealthAnalyzer.analyze(account)
        org.junit.Assert.assertFalse(health.isLongLived)
        assertEquals("微厅App网关 · 约30分钟", health.badgeText)

        val keys = KeepAliveCookieInspector.inspectPresentKeys(
            account.carrier, account.cookie, account.token, account.extraJson
        )
        assertTrue(keys.contains("微厅App网关 ✓"))
        assertTrue(keys.contains("UID/ticketID ✓"))
        assertEquals("微厅App网关 (h.app.coc)", KeepAliveCookieInspector.classifyChannelLabel(Carrier.MOBILE, "Mobile 微厅App网关 (2项)"))

        val merged = FlowStorage.mergePreservedCredentialsJson(
            account.extraJson,
            """{"provinceCode":"200"}"""
        )
        val mergedObj = JSONObject(merged)
        assertTrue(mergedObj.optBoolean("mobileH5Gateway", false))
        assertEquals("xk-uuid", mergedObj.optString("mobileH5Xk"))
    }

    @Test
    fun mobileH5Gateway_planNameBalanceAndSiblingPacks_areParsedAccurately() {
        val userPlanResp = JSONObject(
            """
            {
              "planQryInfos": [
                {"type": "1", "curPlanName": "家庭共享主套餐"},
                {"type": "0", "curPlanName": "5G畅享280元套餐"}
              ]
            }
            """.trimIndent()
        )
        assertEquals("5G畅享280元套餐", MobileClient.parseCmccUserPlanNameForTest(userPlanResp))

        assertEquals("123.45元", MobileClient.parseCmccBalanceTextForTest(JSONObject("""{"realBalanceFee":"123.45"}""")))
        assertEquals(
            "68.90元",
            MobileClient.parseCmccBalanceTextForTest(JSONObject("""{"realFeeQryRsp":{"curFee":"68.9"}}"""))
        )

        val siblingRoot = JSONObject(
            """
            {
              "newPlanRemainQryRes": {
                "planRemianFlowListRes": [
                  {
                    "planRemianFlowRes": [
                      {
                        "flowtype": "0",
                        "planRemianFlowInfoRes": [
                          {
                            "planName": "30GB行业应用流量包",
                            "flowInfoRes": [
                              {"flowName": "国内通用流量", "totalRes": "30", "usedRes": "0", "remainRes": "30", "unit": "04"}
                            ]
                          },
                          {
                            "planName": "30GB行业应用流量包",
                            "flowInfoRes": [
                              {"flowName": "国内通用流量", "totalRes": "30", "usedRes": "0", "remainRes": "30", "unit": "04"}
                            ]
                          },
                          {
                            "planName": "赠予流量专用套餐（280元）",
                            "flowInfoRes": [
                              {"flowName": "国内通用流量", "totalRes": "11", "usedRes": "0", "remainRes": "11", "unit": "04"}
                            ]
                          }
                        ]
                      }
                    ]
                  }
                ]
              }
            }
            """.trimIndent()
        )
        val snap = MobileClient.parseMobileJsonForTest(siblingRoot)
        assertEquals(3, snap.items.size)
        assertFalse(snap.packageName.contains("赠予流量专用套餐"))
        assertEquals(72704.0, snap.domesticRemainMb, 0.01)
    }

    @Test
    fun wave1Fixes_groupDeltaClampAndStructuralRebasePreventFakeJump() {
        assertEquals(0.0, FlowCalculator.clampGroupSessionDeltaMb(270410.0, 0.0), 0.001)
        assertEquals(5250.0, FlowCalculator.clampGroupSessionDeltaMb(270410.0, 5250.0), 0.01)
        assertEquals(120.0, FlowCalculator.clampGroupSessionDeltaMb(120.0, 5250.0), 0.01)

        val oldBase = FlowSnapshot(
            accountId = "m1",
            carrier = Carrier.MOBILE,
            packageName = "自由选8元",
            queryTimeMillis = 1000L,
            totalUsedMb = 35500.0,
            totalRemainMb = 67800.0,
            totalQuotaMb = 103300.0,
            domesticUsedMb = 35500.0,
            domesticRemainMb = 67800.0,
            directUsedMb = 0.0,
            directRemainMb = 0.0,
            publicFreeUsedMb = 0.0,
            items = List(4) { SubPackageItem("pack$it", BucketCategory.DOMESTIC, 100.0, 200.0, 300.0) }
        )
        val newStruct = oldBase.copy(
            queryTimeMillis = 2000L,
            totalUsedMb = 312450.0,
            totalRemainMb = 2586500.0,
            totalQuotaMb = 2898950.0,
            domesticUsedMb = 312450.0,
            domesticRemainMb = 2586500.0,
            directUsedMb = 0.0,
            directRemainMb = 0.0,
            publicFreeUsedMb = 0.0,
            items = List(95) { SubPackageItem("pack$it", BucketCategory.DOMESTIC, 100.0, 200.0, 300.0) }
        )
        assertTrue(FlowStorage.shouldAutoRebaseBaseline(oldBase, newStruct))

        val normalPoll = oldBase.copy(
            queryTimeMillis = 2000L,
            totalUsedMb = 35600.0,
            totalRemainMb = 67700.0,
            totalQuotaMb = 103300.0,
            domesticUsedMb = 35600.0,
            domesticRemainMb = 67700.0
        )
        assertFalse(FlowStorage.shouldAutoRebaseBaseline(oldBase, normalPoll))
    }

    @Test
    fun wave2Fixes_customPackageCategoryOverrideShiftsBucketsSymmetricallyAndRestoresAuto() {
        assertEquals("咪咕视频流量包", FlowStorage.normalizeCategoryOverrideTitle("咪咕视频流量包 ×3包"))

        val base = FlowSnapshot(
            accountId = "m1",
            carrier = Carrier.MOBILE,
            packageName = "自由选8元",
            queryTimeMillis = 1000L,
            totalUsedMb = 400.0,
            totalRemainMb = 1600.0,
            totalQuotaMb = 2000.0,
            domesticUsedMb = 200.0,
            domesticRemainMb = 1600.0,
            directUsedMb = 0.0,
            directRemainMb = 0.0,
            publicFreeUsedMb = 200.0,
            items = listOf(
                SubPackageItem("基础通用包", BucketCategory.DOMESTIC, usedMb = 100.0, remainMb = 900.0, totalMb = 1000.0),
                SubPackageItem("咪咕视频流量包", BucketCategory.DOMESTIC, usedMb = 100.0, remainMb = 700.0, totalMb = 800.0)
            )
        )
        val curr = base.copy(
            queryTimeMillis = 2000L,
            totalUsedMb = 450.0,
            totalRemainMb = 1550.0,
            domesticUsedMb = 250.0,
            domesticRemainMb = 1550.0,
            items = listOf(
                SubPackageItem("基础通用包", BucketCategory.DOMESTIC, usedMb = 100.0, remainMb = 900.0, totalMb = 1000.0),
                SubPackageItem("咪咕视频流量包", BucketCategory.DOMESTIC, usedMb = 150.0, remainMb = 650.0, totalMb = 800.0)
            )
        )

        val overrides = mapOf("咪咕视频流量包" to BucketCategory.DIRECT)
        val overriddenBase = FlowStorage.applyCategoryOverridesToSnapshot(base, overrides)
        val overriddenCurr = FlowStorage.applyCategoryOverridesToSnapshot(curr, overrides)

        assertEquals(BucketCategory.DIRECT, overriddenCurr.items[1].category)
        assertEquals(BucketCategory.DOMESTIC, overriddenCurr.items[1].originalCategory)
        assertEquals(100.0, overriddenCurr.domesticUsedMb, 0.001)
        assertEquals(900.0, overriddenCurr.domesticRemainMb, 0.001)
        assertEquals(150.0, overriddenCurr.directUsedMb, 0.001)
        assertEquals(650.0, overriddenCurr.directRemainMb, 0.001)
        assertEquals(200.0, overriddenCurr.publicFreeUsedMb, 0.001)

        val diff = FlowCalculator.computeDiff(overriddenBase, overriddenBase, overriddenCurr)!!
        assertEquals(0.0, diff.jumpFromBaselineMb, 0.001)
        assertEquals(50.0, diff.directDeltaFromBaselineMb, 0.001)

        val restoredBase = FlowStorage.applyCategoryOverridesToSnapshot(overriddenBase, emptyMap())
        val restoredCurr = FlowStorage.applyCategoryOverridesToSnapshot(overriddenCurr, emptyMap())
        assertEquals(BucketCategory.DOMESTIC, restoredCurr.items[1].category)
        assertEquals(base.domesticUsedMb, restoredBase.domesticUsedMb, 0.001)
        assertEquals(base.directUsedMb, restoredBase.directUsedMb, 0.001)
        assertEquals(curr.domesticUsedMb, restoredCurr.domesticUsedMb, 0.001)
        assertEquals(curr.directUsedMb, restoredCurr.directUsedMb, 0.001)
    }

    @Test
    fun wave3Fixes_networkEnvClassifierVpnDropLowQuotaAndYuanParser() {
        val cellVpn = NetworkEnvInspector.classify(hasCellular = true, hasWifi = false, hasVpn = true)
        assertTrue(cellVpn.isSafeCellularVpn)
        assertFalse(cellVpn.isDirectCellularWarning)
        assertEquals("数据 · VPN代理", cellVpn.shortBadge)

        val cellDirect = NetworkEnvInspector.classify(hasCellular = true, hasWifi = false, hasVpn = false)
        assertFalse(cellDirect.isSafeCellularVpn)
        assertTrue(cellDirect.isDirectCellularWarning)
        assertEquals("数据直连 · 无VPN", cellDirect.shortBadge)

        val wifiVpn = NetworkEnvInspector.classify(hasCellular = true, hasWifi = true, hasVpn = true)
        assertFalse(wifiVpn.isSafeCellularVpn)
        assertEquals("Wi-Fi · VPN代理", wifiVpn.shortBadge)

        val wifiDirect = NetworkEnvInspector.classify(hasCellular = false, hasWifi = true, hasVpn = false)
        assertEquals("Wi-Fi直连", wifiDirect.shortBadge)

        val offline = NetworkEnvInspector.classify(hasCellular = false, hasWifi = false, hasVpn = false)
        assertEquals("无网络连接", offline.shortBadge)

        assertTrue(NetworkEnvInspector.didDropVpnToDirectCellular(cellVpn, cellDirect))
        assertFalse(NetworkEnvInspector.didDropVpnToDirectCellular(cellVpn, wifiDirect))
        assertFalse(NetworkEnvInspector.didDropVpnToDirectCellular(cellDirect, cellDirect))
        assertFalse(NetworkEnvInspector.didDropVpnToDirectCellular(null, cellDirect))

        assertTrue(FlowCalculator.shouldTriggerLowQuotaAlert(250.0, 100.0, 300.0))
        assertFalse(FlowCalculator.shouldTriggerLowQuotaAlert(500.0, 100.0, 300.0))
        assertFalse(FlowCalculator.shouldTriggerLowQuotaAlert(250.0, 100.0, 0.0))
        assertFalse(FlowCalculator.shouldTriggerLowQuotaAlert(0.0, 0.0, 300.0))

        assertEquals(57.29, FlowCalculator.parseYuanAmount("57.29元")!!, 0.001)
        assertEquals(29.25, FlowCalculator.parseYuanAmount(" 29.25 元")!!, 0.001)
        assertNull(FlowCalculator.parseYuanAmount("-"))

        val payload = BackupCodec.encodeClipboardPayload(
            accounts = listOf(CarrierAccount("id1", "测试", Carrier.UNICOM, AuthMode.DIRECT_LOGIN)),
            settings = MonitorSettings(vpnDropAlertEnabled = true, lowQuotaAlertMb = 300.0)
        )
        val decoded = BackupCodec.decodeBackup(payload)!!
        assertTrue(decoded.second!!.vpnDropAlertEnabled)
        assertEquals(300.0, decoded.second!!.lowQuotaAlertMb, 0.001)
    }

    @Test
    fun wave4Fixes_dailyLedgerBackfillAndCycleForecastAccuracy() {
        var daily = emptyList<DailyFlowStat>()
        daily = FlowStorage.updateDailyStatsList(daily, "2026-12-17", 10.0, 200.0, 100.0, 1200.0)
        daily = FlowStorage.updateDailyStatsList(daily, "2026-12-17", 5.0, 300.0, 105.0, 1500.0)
        assertEquals(1, daily.size)
        assertEquals(15.0, daily[0].domesticDeltaMb, 0.001)
        assertEquals(500.0, daily[0].freeDeltaMb, 0.001)
        assertEquals(2, daily[0].sampleCount)

        daily = FlowStorage.updateDailyStatsList(daily, "2026-12-18", 2.0, 100.0, 107.0, 1600.0)
        assertEquals(2, daily.size)
        assertEquals("2026-12-17", daily[0].dateKey)
        assertEquals("2026-12-18", daily[1].dateKey)

        val d1 = java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss", java.util.Locale.US).parse("2026-12-17 10:00:00")!!.time
        val d2 = java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss", java.util.Locale.US).parse("2026-12-18 10:00:00")!!.time
        val backfilled = FlowStorage.backfillDailyStatsFromHistory(
            listOf(
                FlowHistoryEntry(d1, 200.0, 100.0, 100.0, 0.0, 10.0, 100.0, 10.0, 100.0, 1),
                FlowHistoryEntry(d1 + 60_000L, 255.0, 105.0, 150.0, 0.0, 5.0, 50.0, 15.0, 150.0, 2),
                FlowHistoryEntry(d2, 355.0, 105.0, 250.0, 0.0, 0.0, 100.0, 15.0, 250.0, 3)
            )
        )
        assertEquals(2, backfilled.size)
        assertEquals(15.0, backfilled[0].domesticDeltaMb, 0.001)
        assertEquals(150.0, backfilled[0].freeDeltaMb, 0.001)
        assertEquals(100.0, backfilled[1].freeDeltaMb, 0.001)

        val baseSnap = FlowSnapshot(
            accountId = "u1",
            carrier = Carrier.UNICOM,
            packageName = "8元套餐",
            queryTimeMillis = d2,
            totalUsedMb = 200.0,
            totalRemainMb = 1000.0,
            totalQuotaMb = 1200.0,
            domesticUsedMb = 200.0,
            domesticRemainMb = 1000.0,
            directUsedMb = 0.0,
            directRemainMb = 0.0,
            publicFreeUsedMb = 0.0,
            items = emptyList()
        )
        val zeroForecast = FlowCalculator.buildCycleForecastSummary(
            baseSnap, 1, listOf(DailyFlowStat("2026-12-18", 0.0, 200.0, 200.0, 200.0, 3)), daysLeftOverride = 10
        )
        assertTrue(zeroForecast.contains("零跳点稳态"))

        val surplusForecast = FlowCalculator.buildCycleForecastSummary(
            baseSnap, 1, listOf(DailyFlowStat("2026-12-18", 20.0, 200.0, 200.0, 200.0, 3)), daysLeftOverride = 10
        )
        assertTrue(surplusForecast.contains("800M"))

        val warnSnap = baseSnap.copy(domesticRemainMb = 300.0)
        val warnForecast = FlowCalculator.buildCycleForecastSummary(
            warnSnap, 1, listOf(DailyFlowStat("2026-12-18", 100.0, 200.0, 200.0, 200.0, 3)), daysLeftOverride = 15
        )
        assertTrue(warnForecast.contains("3.0 天耗尽"))
    }

    @Test
    fun wave5Fixes_dailySpikeSanitizationAndWebhookPayloadSpecs() {
        val d1 = java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss", java.util.Locale.US).parse("2026-12-17 20:00:00")!!.time
        val sanitized = FlowStorage.backfillDailyStatsFromHistory(
            listOf(
                FlowHistoryEntry(d1, 276_912.5, 276_912.5, 0.0, 0.0, 276_900.0, 0.0, 276_900.0, 0.0, 1),
                FlowHistoryEntry(d1 + 60_000L, 277_225.0, 276_925.0, 300.0, 0.0, 12.5, 300.0, 12.5, 300.0, 2)
            )
        )
        assertEquals(1, sanitized.size)
        assertEquals(12.5, sanitized[0].domesticDeltaMb, 0.001)
        assertEquals(300.0, sanitized[0].freeDeltaMb, 0.001)

        assertNull(WebhookNotifier.buildWebhookRequestSpec("", "t", "b"))
        assertNull(WebhookNotifier.buildWebhookRequestSpec("[MASKED]", "t", "b"))
        assertNull(WebhookNotifier.buildWebhookRequestSpec("ftp://example.com/hook", "t", "b"))

        val barkSpec = WebhookNotifier.buildWebhookRequestSpec("https://api.day.app/AbCdEf123", "跳点告警", "增加12M")!!
        assertEquals("Bark", barkSpec.providerLabel)
        assertEquals("POST", barkSpec.method)
        assertEquals("https://api.day.app/push", barkSpec.url)
        val barkJson = JSONObject(barkSpec.jsonBody!!)
        assertEquals("AbCdEf123", barkJson.getString("device_key"))
        assertEquals("跳点告警", barkJson.getString("title"))

        val feishuSpec = WebhookNotifier.buildWebhookRequestSpec("https://open.feishu.cn/open-apis/bot/v2/hook/abc", "告警", "内容")!!
        assertEquals("飞书机器人", feishuSpec.providerLabel)
        assertEquals("text", JSONObject(feishuSpec.jsonBody!!).getString("msg_type"))

        val dingSpec = WebhookNotifier.buildWebhookRequestSpec("https://oapi.dingtalk.com/robot/send?access_token=xyz", "告警", "内容")!!
        assertEquals("钉钉机器人", dingSpec.providerLabel)
        assertEquals("text", JSONObject(dingSpec.jsonBody!!).getString("msgtype"))

        val wecomSpec = WebhookNotifier.buildWebhookRequestSpec("https://qyapi.weixin.qq.com/cgi-bin/webhook/send?key=k1", "告警", "内容")!!
        assertEquals("企业微信机器人", wecomSpec.providerLabel)
        assertEquals("text", JSONObject(wecomSpec.jsonBody!!).getString("msgtype"))

        val ftqqSpec = WebhookNotifier.buildWebhookRequestSpec("https://sctapi.ftqq.com/SCT12345.send", "告警", "内容")!!
        assertEquals("Server酱", ftqqSpec.providerLabel)
        assertEquals("内容", JSONObject(ftqqSpec.jsonBody!!).getString("desp"))

        val pushPlusSpec = WebhookNotifier.buildWebhookRequestSpec("https://www.pushplus.plus/send?token=pp_tok", "告警", "内容")!!
        assertEquals("PushPlus", pushPlusSpec.providerLabel)
        assertEquals("https://www.pushplus.plus/send", pushPlusSpec.url)
        assertEquals("pp_tok", JSONObject(pushPlusSpec.jsonBody!!).getString("token"))

        val customGetSpec = WebhookNotifier.buildWebhookRequestSpec("https://notify.example.com/send?t={title}&m={body}", "VPN 掉线", "直连蜂窝")!!
        assertEquals("自定义GET模板", customGetSpec.providerLabel)
        assertEquals("GET", customGetSpec.method)
        assertNull(customGetSpec.jsonBody)
        assertTrue(customGetSpec.url.contains("t=VPN%20"))

        val genericSpec = WebhookNotifier.buildWebhookRequestSpec("https://example.com/webhook/2ts", "告警", "内容")!!
        assertEquals("通用JSON Webhook", genericSpec.providerLabel)
        assertEquals("2TS", JSONObject(genericSpec.jsonBody!!).getString("app"))

        val settingsWithHook = MonitorSettings(webhookUrl = "https://api.day.app/SecretKey")
        val maskedBackup = BackupCodec.encodeClipboardPayload(emptyList(), settingsWithHook, includeSecrets = false)
        val decodedMasked = BackupCodec.decodeBackup(maskedBackup)!!
        assertEquals(BackupCodec.MASKED_SECRET, decodedMasked.second!!.webhookUrl)

        val fullBackup = BackupCodec.encodeClipboardPayload(emptyList(), settingsWithHook, includeSecrets = true)
        val decodedFull = BackupCodec.decodeBackup(fullBackup)!!
        assertEquals("https://api.day.app/SecretKey", decodedFull.second!!.webhookUrl)
    }

    @Test
    fun wave6Fixes_freeFlowVerificationVerdictAndMidnightLabeling() {
        val wifiRes = FlowCalculator.evaluateFreeFlowVerification(
            consumedMb = 10.0,
            hasPostTestSnapshot = true,
            deltaDomesticMb = 0.0,
            deltaFreeMb = 0.0,
            isWifi = true
        )
        assertEquals(FlowCalculator.FreeFlowVerdictLevel.WIFI_INVALID, wifiRes.level)
        assertTrue(wifiRes.summary.contains("Wi-Fi"))

        val pendingRes = FlowCalculator.evaluateFreeFlowVerification(
            consumedMb = 10.0,
            hasPostTestSnapshot = false,
            deltaDomesticMb = 0.0,
            deltaFreeMb = 0.0,
            isWifi = false
        )
        assertEquals(FlowCalculator.FreeFlowVerdictLevel.PENDING_REFRESH, pendingRes.level)

        val passRes = FlowCalculator.evaluateFreeFlowVerification(
            consumedMb = 10.0,
            hasPostTestSnapshot = true,
            deltaDomesticMb = 0.02,
            deltaFreeMb = 9.85,
            isWifi = false
        )
        assertEquals(FlowCalculator.FreeFlowVerdictLevel.EXEMPT_PASS, passRes.level)
        assertTrue(passRes.summary.contains("免流实测有效"))

        val failRes = FlowCalculator.evaluateFreeFlowVerification(
            consumedMb = 10.0,
            hasPostTestSnapshot = true,
            deltaDomesticMb = 8.40,
            deltaFreeMb = 1.20,
            isWifi = false
        )
        assertEquals(FlowCalculator.FreeFlowVerdictLevel.JUMP_FAIL, failRes.level)
        assertTrue(failRes.summary.contains("通用跳点"))

        val delayRes = FlowCalculator.evaluateFreeFlowVerification(
            consumedMb = 10.0,
            hasPostTestSnapshot = true,
            deltaDomesticMb = 0.0,
            deltaFreeMb = 0.0,
            isWifi = false
        )
        assertEquals(FlowCalculator.FreeFlowVerdictLevel.BILLING_DELAY, delayRes.level)
        assertTrue(delayRes.summary.contains("延迟"))
    }

    @Test
    fun wave7Fixes_subPackageSortingAndTunnelInterfaceDetection() {
        assertTrue(NetworkEnvInspector.isTunnelInterfaceName("tun0"))
        assertTrue(NetworkEnvInspector.isTunnelInterfaceName("utun2"))
        assertTrue(NetworkEnvInspector.isTunnelInterfaceName("wg0"))
        assertTrue(NetworkEnvInspector.isTunnelInterfaceName("Meta"))
        assertTrue(NetworkEnvInspector.isTunnelInterfaceName("clash0"))
        assertFalse(NetworkEnvInspector.isTunnelInterfaceName("wlan0"))
        assertFalse(NetworkEnvInspector.isTunnelInterfaceName("rmnet_data3"))
        assertFalse(NetworkEnvInspector.isTunnelInterfaceName("lo"))
        assertFalse(NetworkEnvInspector.isTunnelInterfaceName("eth0"))

        val now = java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss", java.util.Locale.US).parse("2026-12-18 10:00:00")!!.time
        val p1 = SubPackageItem("通用包A", BucketCategory.DOMESTIC, usedMb = 100.0, remainMb = 900.0, totalMb = 1000.0, endDate = "2026-12-31")
        val p2 = SubPackageItem("结转包B", BucketCategory.DOMESTIC, usedMb = 450.0, remainMb = 50.0, totalMb = 500.0, endDate = "2026-12-20")
        val p3 = SubPackageItem("无限定向C", BucketCategory.DIRECT, usedMb = 1200.0, remainMb = 0.0, totalMb = 0.0, isUnlimited = true, endDate = "")

        val input = listOf(p1, p2, p3)
        assertEquals(listOf(p1, p2, p3), FlowCalculator.sortSubPackages(input, FlowCalculator.SubPackageSortMode.DEFAULT, now))
        assertEquals(listOf(p3, p2, p1), FlowCalculator.sortSubPackages(input, FlowCalculator.SubPackageSortMode.USED_DESC, now))
        assertEquals(listOf(p2, p1, p3), FlowCalculator.sortSubPackages(input, FlowCalculator.SubPackageSortMode.REMAIN_ASC, now))
        assertEquals(listOf(p2, p1, p3), FlowCalculator.sortSubPackages(input, FlowCalculator.SubPackageSortMode.EXPIRY_ASC, now))
        assertEquals(FlowCalculator.SubPackageSortMode.USED_DESC, FlowCalculator.SubPackageSortMode.DEFAULT.next())
    }

    @Test
    fun wave8Fixes_unicomClashAntiLeakRuleGeneration() {
        val records = listOf(
            UnicomClient.OnlineRecordEntry("定向免流", "m.client.10010.com", "HTTP", "10:00"),
            UnicomClient.OnlineRecordEntry("专属流量", "pull.free.video.10010.com", "HTTPS", "10:01"),
            UnicomClient.OnlineRecordEntry("国内通用", "https://api.weibo.cn:443/v2/feed", "HTTPS", "10:02"),
            UnicomClient.OnlineRecordEntry("国内通用", "api.weibo.cn", "HTTPS", "10:03"),
            UnicomClient.OnlineRecordEntry("国内通用", "1.2.3.4:8080", "TCP", "10:04"),
            UnicomClient.OnlineRecordEntry("国内通用", "invalidhost", "DNS", "10:05")
        )
        val rules = UnicomClient.buildClashAntiLeakRules(records)
        assertTrue(rules.contains("共 2 条"))
        assertTrue(rules.contains("DOMAIN-SUFFIX,api.weibo.cn,PROXY"))
        assertTrue(rules.contains("IP-CIDR,1.2.3.4/32,PROXY,no-resolve"))
        assertFalse(rules.contains("m.client.10010.com"))
        assertFalse(rules.contains("invalidhost"))
        assertTrue(rules.indexOf("api.weibo.cn") < rules.indexOf("1.2.3.4"))

        val exemptOnly = listOf(
            UnicomClient.OnlineRecordEntry("定向免流", "v.qq.com", "HTTPS", "10:10")
        )
        assertEquals("", UnicomClient.buildClashAntiLeakRules(exemptOnly))
    }

    @Test
    fun wave9Fixes_onlineRecordZeroPaddingAndShareableSnapshotSummary() {
        assertEquals(Triple("2027", "01", "05"), UnicomClient.formatOnlineRecordDateParts(2027, 1, 5))
        assertEquals(Triple("2026", "12", "18"), UnicomClient.formatOnlineRecordDateParts(2026, 12, 18))

        val snap = FlowSnapshot(
            accountId = "u1",
            carrier = Carrier.UNICOM,
            packageName = "8元王卡",
            queryTimeMillis = 1_700_000_000_000L,
            totalUsedMb = 2500.0,
            totalRemainMb = 1000.0,
            totalQuotaMb = 3500.0,
            domesticUsedMb = 500.0,
            domesticRemainMb = 1000.0,
            directUsedMb = 1800.0,
            directRemainMb = 0.0,
            publicFreeUsedMb = 200.0,
            items = listOf(
                SubPackageItem("零使用包", BucketCategory.DOMESTIC, usedMb = 0.0, remainMb = 500.0, totalMb = 500.0),
                SubPackageItem("通用结转", BucketCategory.DOMESTIC, usedMb = 500.0, remainMb = 1000.0, totalMb = 1500.0),
                SubPackageItem("专属免流", BucketCategory.DIRECT, usedMb = 1800.0, remainMb = 0.0, totalMb = 0.0, isUnlimited = true)
            ),
            balanceText = "29.25元",
            voiceText = "30分钟",
            pointsText = "100",
            networkMetaText = "签约 4000Mbps"
        )
        val summary = FlowCalculator.buildShareableSnapshotSummary("联通 5678", snap, null)
        assertTrue(summary.contains("【联通 5678 · 联通】8元王卡"))
        assertTrue(summary.contains("余额 29.25元"))
        assertTrue(summary.contains("公免 200M"))
        assertTrue(summary.contains("签约 4000Mbps"))
        assertTrue(summary.contains("专属免流: 已用 1.76 GB (不限量)"))
        assertTrue(summary.contains("通用结转: 已用 500.0 MB / 剩 1000.0 MB"))
        assertFalse(summary.contains("零使用包"))
        assertTrue(summary.indexOf("专属免流") < summary.indexOf("通用结转"))
    }

    @Test
    fun wave10Fixes_redactedFormatterSecretsAndKeepAliveErrorReport() {
        val sampleLog = """
            phone=13511111234
            xk: AbCdEf1234567890XYZ
            {"mobileH5Xk":"XyZ987654321ABC","cellNum":"RSA_CIPHER_TEXT_12345"}
            env=2TS_CMCC_APP_V1:eyJhbGciOiJIUzI1NiIsInR5cCI6IkpXVCJ9
            bak=2TS_BACKUP_V2:eyJzY2hlbWEiOjIsImFjY291bnRzIjpbXX0=
            bark=https://api.day.app/MySecretBarkKey123/push
            feishu=https://open.feishu.cn/open-apis/bot/v2/hook/abcdef1234567890
        """.trimIndent()
        val redacted = RedactedLogFormatter.redact(sampleLog)
        assertTrue(redacted.contains("135****1234"))
        assertFalse(redacted.contains("13511111234"))
        assertFalse(redacted.contains("AbCdEf1234567890XYZ"))
        assertFalse(redacted.contains("XyZ987654321ABC"))
        assertFalse(redacted.contains("RSA_CIPHER_TEXT_12345"))
        assertFalse(redacted.contains("eyJhbGciOiJIUzI1NiIsInR5cCI6IkpXVCJ9"))
        assertFalse(redacted.contains("eyJzY2hlbWEiOjIsImFjY291bnRzIjpbXX0="))
        assertFalse(redacted.contains("MySecretBarkKey123"))
        assertFalse(redacted.contains("abcdef1234567890"))

        val mobileAcc = CarrierAccount(
            id = "m1",
            name = "移动 1234",
            carrier = Carrier.MOBILE,
            authMode = AuthMode.DIRECT_LOGIN,
            phone = "13511111234",
            cookie = "JSESSIONID=abc123456",
            extraJson = """{"mobileH5Gateway":true}"""
        )
        val report = KeepAliveCookieInspector.buildRedactedInspectionReport(
            accounts = listOf(mobileAcc),
            statsMap = emptyMap(),
            isBatteryWhitelisted = false,
            isOverlayRunning = true,
            nowMillis = 1_700_000_000_000L,
            lastErrorMap = mapOf("m1" to "微厅App网关会话已过期（410000 · 13511111234）")
        )
        assertTrue(report.contains("当前告警: ⚠️ 微厅App网关会话已过期"))
        assertTrue(report.contains("135****1234"))
        assertFalse(report.contains("13511111234"))
    }
}
