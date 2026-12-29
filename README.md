# N1ghtScore 安卓个人版

一个面向 **Redmi K80 Pro** 的原生 Android 手机比分与赛程应用。英文界面，北京时间，无广告，无账号登录，无日历权限，不使用厂商推送 SDK。

版本变更、下载与校验文件统一发布在 [GitHub Releases](https://github.com/n1ght-ow/myscore/releases)。本 README 只描述当前功能、使用方式与数据边界，不记录更新日志。

## 赛事覆盖

- 足球：英超、欧冠、Carabao Cup、FA Cup。
- NBA、NFL：当前比分、节次与来源计时。
- F1：按练习、排位、冲刺、正赛拆分场次；详情分「总览、车手、成绩」三栏，车手按车队分组，含车号，成绩含圈数、用时、积分与 Q1–Q3。
- CS2：5EPlay 一线赛事（Major / S+ / S 级）加 Team Spirit 全部比赛；一线赛事卡片抬头显示赛事名，Spirit 的次级比赛显示 `CS2 · Team Spirit`；其他队伍的 A/B/C、资格赛和表演赛不显示。
- 电竞展示系列赛比分及来源提供的小局信息；没有提供的地图赢家或回合比分不会推断。

`Standings` 独立于比赛日期：英超显示积分榜，欧冠显示联赛阶段及晋级区；足总杯与卡拉宝杯按轮次查看对阵和赛果。NBA 按东西部，NFL 按 AFC / NFC 及各自分区，F1 分为车手和车队积分榜。足球、NBA 和 NFL 来自 ESPN；F1 来自 Jolpica F1。打开时先显示上次成功保存的榜单和获取时间，超过 10 分钟会后台刷新；手动刷新仍会请求来源。

CS2 排名使用 [Valve 官方 VRS](https://github.com/ValveSoftware/counter-strike_regional_standings)，包含全球、欧洲、美洲和亚洲榜单，显示该期名次、积分和阵容，每页 30 支战队。榜单日期是 Valve 发布的数据日期，与应用获取时间分开标注；它不是实时比分排名，也不代表已确认 Major 邀请。

英超、欧冠、NBA、NFL 的 ESPN 榜单可点球队名称进入赛程；单场总览提供当前榜单或轮次入口，CS2 有明确赛事 ID 时优先打开该赛事签表。

在 `Scores → CS2 → Tournaments` 或 `Standings → CS2 → Tournaments` 查看 5EPlay 发布的阶段与签表，也可从单场的 `Tournament overview` 直达。瑞士轮显示完整战绩路径，双败可切换胜者组和败者组，单败按轮次横排；缺少赛制图时显示已发布的对阵，不猜测签位或晋级结果。

## 赛程信息流

- 底部悬浮导航栏在 `Scores`、`Standings`、`Settings` 之间切换。
- 顶部是 7 天日期条，选中日期高亮，`Today` 可直接回到今天，右侧按钮打开月份日期选择。
- 日期条下方汇总当日场次数与同步时间，并提供 `Live` 和 `Saved` 筛选，以及「按联赛分组 / 按状态分组」切换。
- 赛事筛选栏顺序可在 `Settings → Competition bar order` 自定义并保存到本地，同步应用于 `Scores` 与 `Standings`。
- 比赛卡显示开赛时间或状态胶囊、双方队徽、队名、赛季战绩或 CS2 世界排名与比分，F1 卡片直接显示前三名；进行中的比赛使用强调底色。未开赛（已确认时间）与进行中的比赛显示 `Remind / Saved` 云端订阅按钮。

## 直播与回放入口

- **英超、NBA**：播放键统一查找并打开咪咕视频的本场单场页面（仅在双方中文队名和开赛时间 ±20 分钟同时匹配时打开）。失败或未发布时明确提示，不自动跳到总页。
- **曼城杯赛**：已结束的欧冠、Carabao Cup / FA Cup 比赛通过指定 [曼城 B 站账号](https://space.bilibili.com/1832904916) 匹配本场集锦或显示「集锦待发布」。
- **CS2**：未开始 / 进行中跳转斗鱼 6657 直播间；已结束的一线赛事和 Spirit 比赛匹配 [CSGO官方赛事](https://space.bilibili.com/474595627) 全场录像或显示「录像待发布」。
- **F1、NFL、欧冠、Carabao Cup 与 FA Cup（非曼城）**：暂不显示直播入口。
- 点击优先唤起已安装的斗鱼、咪咕视频或哔哩哔哩客户端，不可用时回退原网页；不在应用内嵌播放器，也不绕过会员、登录或地区限制。

## 云端订阅与赛果推送

应用不再请求日历权限，也不再依赖小米日历或本地 `JobScheduler` 后台保活。所有订阅与提醒统一由个人自建、零生产依赖的 **`cloud-worker/`（Cloudflare Workers + D1）** 驱动，完场与阶段节点通过 **Server酱 Max**（`/v1/send` → 小米系统推送）送达锁屏；手机和电脑均可关闭，无需应用常驻后台。

- **定时与额度**：Cloudflare Cron 为每 1 分钟（`* * * * *`，约 1,440 次/天，占免费额度 1.44%）。采用按比赛开赛时间计算的智能唤醒窗口，平时无比赛到达窗口时零上游接口请求；每个通知节点通过 D1 `sent_milestones` 原子锁严格去重。
- **各赛事推送规则**：
  - **足球**（英超 / 欧冠 / FA Cup / Carabao Cup / 历史国家队）：开赛前 5 分钟提醒 → 半场结束 → 全场结束（支持点球大战 `2(4)–2(3)`）
  - **NBA**（自动去掉城市地名，如 `Rockets 102–119 Thunder`）：开赛前 5 分钟提醒 → 半场结束 → 全场结束
  - **NFL**：开赛前 5 分钟提醒 → 第 1 节结束 → 半场结束 → 第 3 节结束 → 全场结束
  - **F1**：开赛前 5 分钟提醒 → 场次结束（前 3 名）
  - **CS2（5EPlay）**：不推送容易跳票的赛前 5 分钟预计时间；预计开赛前 15 分钟起每分钟检查，推迟自动顺延休眠，直到 5EPlay 状态跳到进行中（`status = 1`）才推送 `CS2 · 比赛开始`，随后每张图结束推局分、系列赛完场推 `CS2 · 全场结束`
- **应用内接入**：
  - 在 `Settings → Cloud alerts` 中可配置 Worker 凭证（本地 `SYNC_TOKEN` 经 `AndroidKeyStore` AES-GCM 加密存储）、一键发送测试推送、查看最近投递日志与 Cron 心跳、配置推送节点/防剧透模式/夜间静默时段，以及管理在球队页关注的自动追踪球队（`Follow team`）。
  - 支持订阅**未开赛与进行中**的比赛；离线操作写入单调版本号队列（并与云端 `maxVersion` 同步推进），支持批量取消，回前台或网络恢复时自动补发。
  - 启动与回前台时自动与 `GET /v1/subscriptions` 对账，多台连接同一 Worker 的设备共享同一份订阅列表。
- **分应用代理提示**：如果手机开启支持分应用代理的 VPN，请将 **MyScore** 加入代理名单以稳定同步 `*.workers.dev`（国内接口 5EPlay / 咪咕 / B 站仍会优先通过物理网卡直连）；**SCMax** 保持直连即可。

云端部署与迁移说明见 [cloud-worker/README.md](cloud-worker/README.md)。

## 刷新与缓存

- **网络自适应**：自动识别底层物理网卡与代理 / VPN 状态；国内源（5EPlay、哔哩哔哩、咪咕）优先物理网卡直连，海外源（ESPN、GitHub Releases）在代理、直连与用户配置的 Worker `/v1/source` HTTPS 边缘缓存代理间择优回退，全链路支持 GZIP；网络或代理切换后自动重置失败退避。
- **按需轮询**：进行中约 10 秒、临近开赛约 30 秒、远期赛程 2 小时内复用缓存；已结束或取消的比赛只读一次并停止自动轮询。
- **预取与交互**：切日期先显示内存或本地缓存再后台刷新（支持在赛程列表左右轻扫切换前/后一天）；停留时后台预取后一天赛程与队徽；桌面 4×2 小组件与图标长按快捷方式（`Live` / `Saved` / `Standings` / `Settings`）可直达核心视图；详情页支持一键分享文字战报。
- **时区与诚实数据**：所有日期按北京时间（`Asia/Shanghai`）划分；请求失败保留真实缓存与更新时间，缺失字段显示 `—` 而非补零。

## 队标与比赛详情

浅色模式以白色为主，深色模式以石墨深灰为主，支持跟随系统或在设置切换。

- **足球**：阵型与首发/替补阵容、换人、红黄牌与进球事件、双方技术统计；来源提供时在比分牌下方并列进球者与发生分钟。
- **NBA**：四节比分、球队对比与逐回合进程；球员页按主客队显示头像、号码、位置、出场状态及伤停名单，支持数值列排序与横向同步滚动。
- **NFL**：分节比分、球队对比与得分进程；球员按传球 / 冲球 / 接球 / 防守分类比较。
- **F1**：总览、车手（按车队分组、含车号）、成绩（圈数 / 用时 / 积分 / Q1–Q3）及周末赛程。
- **CS2**：总览 / 选手 / 小局三栏；小局页按地图切换显示 `T 方 / CT 方 / 加时 / 总分` 比分条及本图选手数据，不推断缺失字段。

点击比赛列表或详情页上的队标可进入球队 / 队伍赛程页（默认显示「接下来」，支持切换 `Upcoming / Results / All`），在球队页同样可以直接订阅或取消单场云端提醒。

## 安装与使用

1. 从 [GitHub Releases](https://github.com/n1ght-ow/myscore/releases) 下载最新 APK；已安装用户也可在 `Settings → Check for updates` 应用内更新（校验 SHA-256、包名、版本与签名，通过系统安装器覆盖安装）。
2. 首次使用云端提醒时，在 `Settings → Cloud alerts → Cloud result push` 填入自己的 Worker URL 与 `SYNC_TOKEN`，之后在任意未开赛或进行中的比赛点击 `Remind` 即可。
3. 在 `Settings` 顶部卡片点击 `Manage` 查看和取消已追踪比赛，点击 `Sync Now` 立即与云端对账。

最低 Android 9。APK 为保持既有签名的个人安装 debug 包；覆盖安装即可保留设置、缓存与云端凭证，请勿先卸载。

## 数据源及网络边界

- 比分与详情：ESPN 公开接口（足球、NBA、NFL、F1）与 5EPlay 公开接口（CS2 一线赛事及 Team Spirit）。
- 榜单与排名：ESPN（足球、NBA、NFL）、Jolpica F1（F1）、[Valve 官方 VRS](https://github.com/ValveSoftware/counter-strike_regional_standings)（CS2）。
- 直播/录像外链：咪咕视频公开搜索与哔哩哔哩公开空间元数据；不作为比分或阵容来源，播放与会员限制由平台决定。
- 以上均为公开接口而非签约服务，可能随时变动或限流。

## 开发与验证

Android 端使用 JDK 17 与 Android SDK 35，无第三方生产依赖（JUnit 与 `org.json` 仅用于单元测试）：

```powershell
.\gradlew.bat :app:testDebugUnitTest :app:lintDebug :app:assembleDebug
```

APK 输出位于 `app/build/outputs/apk/debug/app-debug.apk`。

云端 Worker（`cloud-worker/`）为零生产依赖 ESM 项目，使用 Node 24 内置测试运行器：

```powershell
cd cloud-worker
node --test test/*.test.mjs
```

设计系统见 [DESIGN.md](DESIGN.md)，历史验证记录见 [VERIFICATION.md](VERIFICATION.md)。仓库不包含 `artifacts/`、构建产物、`.dev.vars` 和个人 `cloud-worker/wrangler.toml`。
