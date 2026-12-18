# 2TS（流量监控）

基于 **Kotlin + Jetpack Compose** 构建的 Android 三网（**中国移动 / 中国联通 / 中国电信**）实时套餐余量、通用 / 定向 / 公免跳点监控与 iOS 液态毛玻璃悬浮窗工具。

当前版本：`v2.66.1`（`minSdk 26` / `targetSdk 35`，182 项单元测试通过）

---

## 核心功能亮点

- **三网多账号并发监控**
  - **中国联通**：支持免抓包验证码 / 登录密码直连，支持 `token_online` + `ecs_token` 双通道保活及 30 天自动续期、自动每日签到与当日上网记录（免流/非免流明细）查看及 CSV 导出。
  - **中国电信**：支持短信验证码、服务密码直连与电信 App v2 加密协议保活，凭证过期可后台静默重登续期。
  - **中国移动**：
    - **免 Root · 免抓包 App 12.5.6 长效直连（推荐）**：直接通过官方 App 登录网关（`startInit` 动态签发 `xk` → `uamsmscode/login` 签发长期 `refreshToken`，内置本机 `127.0.0.1` 同源 `214100` 官方滑块转发代理），每 30 分钟会话到期时自动调用 `newuamauthlogin/login` 静默换取全新 `JSESSIONID` 并原子持久化轮换票据，彻底突破 H5/微厅 30 分钟服务端硬断线（注：与官方移动 App 单设备 `420000` 互斥）。
    - **抓包信封导入 & 不挤号短期通道**：完整保留 App 12.5 `autoLogin` 信封 / `.har` / BoxJS 导入（支持 `cellNum` RSA 动态重签续命），以及不顶掉官方移动 App 的微厅网关（`h.app.coc.10086.cn`）与网厅 SSO 通道。
    - **Doze 精准唤醒与免 Root 蜂窝绑定**：适配 Android 14/15 `SCHEDULE_EXACT_ALARM` 精准定时唤醒与 `ConnectivityManager` 蜂窝网络直连绑定。
- **精准跳点与免流分析**
  - 自动剥离语音、短信、积分、权益天数等非流量条目，避免将通话分钟误算为 MB。
  - 独立统计 **跳点、本免、通用、月免、结转流量** 与日均可用余量；支持在概览页长按任意子套餐手动覆写归类（通用 / 定向 / 公免）。
  - 内置轮询时间轴与每日账单趋势统计图表。
- **高度自定义悬浮窗与常驻通知**
  - 支持展开态、紧凑单行态、双击切换迷你胶囊态，支持独立调整悬浮窗字体大小、透明度与主题背景。
  - 内置实时网速监控与出口 IP 检测，提供 1TS 风格自定义模板变量引擎（可定制闭合/展开/迷你文案、通知栏标题/正文、超阈值告警文案）。
  - 支持多平台 Webhook 远程推送（**Bark / Telegram / 钉钉 / 飞书 / Discord / Gotify / Server酱**）及定时自动推送。
- **液态毛玻璃 UI 与主题图库**
  - 内置 **经典玻璃、奶龙萌黄、奶娃甜粉、二次元·樱花、二次元·星穹** 5 套精选主题皮肤。
  - 支持自选图片库背景、启动随机换壁纸、萌宠贴纸挂件、壁纸高斯模糊强度（清晰 / 轻柔 / 磨砂 / 深度）、深浅模式透明度和 **`35% / 55% / 75% / 88% / 不透明`** 全局卡片毛玻璃透光度调节。
- **内置实用工具箱**
  - 免流 Host 批量导入探测（HTTP/HTTPS 双栈连通性对比）。
  - 流量配额可控测速工具与快速福利领包入口。
  - 请求缓存查看器、脱敏巡检报告、配置加密备份导出及桌面小组件 / 下拉快捷磁贴。

---

## 编译与构建说明

### 环境要求
- **JDK**：Java 17
- **Android SDK**：`compileSdk 35` / `minSdk 26` / `targetSdk 35`

### 构建与单元测试

在项目根目录执行：

```bash
# 运行全部单元测试并构建 Release APK
./gradlew testDebugUnitTest assembleRelease --no-daemon --warning-mode all
```

产物输出位于 `app/build/outputs/apk/release/app-release.apk`。

### 自定义 Release 签名（可选）

仓库默认已安全剥离私有签名密钥与密码。若本地未配置正式签名，Release 构建会自动回退使用 Debug 签名以便快速编译安装；如需使用自己的正式 `.jks` 证书签名，请在项目根目录新建 `keystore.properties`（已被 `.gitignore` 忽略，不会被提交）：

```properties
storeFile=../keystore/your_release.jks
storePassword=your_store_password
keyAlias=your_key_alias
keyPassword=your_key_password
```

---

## 隐私与安全声明

- **纯本地运行**：所有运营商账号 Cookie、Token、服务密码及流量历史记录均仅保存在本地设备中，不连接任何开发者或第三方统计服务器。
- **内置脱敏机制**：缓存日志复制、一键巡检报告、错误诊断日志及分享摘要文案均会自动对 11 位手机号、Cookie、Bearer Token 及密码字段进行脱敏处理。
- **合规提醒**：本项目仅用于个人合法持有的手机号码套餐余量查询与网络诊断学习交流，请勿用于任何违规用途。

---

## License

[MIT License](LICENSE)
