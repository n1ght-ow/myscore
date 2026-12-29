# MyScore 云端赛果推送（Cloudflare Workers + D1）

零外部依赖的 Cloudflare Worker + D1 定时查分服务：每 1 分钟 Cron 按开赛窗口智能检查到期订阅，确认节点与完场后通过 **Server酱 Max**（支持备用 Webhook 通道降级）推送到手机锁屏，并通过数据库原子锁避免重复通知。

## 目录结构

- `src/index.js`：HTTP API 与 Cron (`* * * * *`) 入口
- `src/db.js`：D1 自动幂等建表/迁移、`meta` 心跳与偏好存储
- `src/scheduler.js`：到期查询、僵尸 `sending` 回收、30 天终态清理、球队自动追踪、按开赛时间智能唤醒、防剧透与夜间静默策略
- `src/sources.js`：ESPN（美东日期归组、并发抓取、`scoreboard` 批量优先、缺失回退 `summary`）、球队未来 48h 赛程与 5EPlay CS2 查分解析
- `src/notify.js`：Server酱 Max `/v1/send` 业务码校验、防剧透格式化与备用渠道（Bark / PushPlus / Telegram / Webhook）降级
- `src/proxy.js`：严格白名单的 `/v1/source` 边缘缓存代理与 `/v1/feed` 聚合接口
- `src/competitions.js`：赛事清单、F1 分场次唤醒窗口、北京时间静默时段计算
- `schema.sql`：D1 表结构与索引（`subscriptions`、`meta`、`followed_teams`）
- `test/worker.test.mjs`：基于 Node 24 内置 `node:test` 的单元测试

## 新增 API 端点（均需 `Authorization: Bearer <SYNC_TOKEN>`）

- `GET /v1/subscriptions`：返回全部 `tracking` 活跃订阅 + 最近 30 条终态记录及 `maxVersion`（避免历史超过 100 条导致活跃订阅被截断）
- `POST /v1/subscriptions/cancel`：兼容单条 `{ matchId, version }` 与批量 `{ cancels: [...] }`
- `GET /v1/diagnostics`：返回最近 Cron 心跳、各状态计数、最近 20 条成功推送与异常列表
- `POST /v1/test-push`：立即发送一条测试通知验证推送链路
- `GET / POST /v1/preferences`：读写推送节点开关、防剧透模式（`spoilerFree`）和北京时间夜间静默时段（`quietStartHour` / `quietEndHour`）
- `GET /v1/followed-teams`、`POST /v1/followed-teams/follow`、`POST /v1/followed-teams/unfollow`：关注球队后每 3 小时自动导入未来 48 小时赛程（不覆盖手动取消的墓碑）
- `GET /v1/source?kind=...` & `GET /v1/feed?date=YYYY-MM-DD`：供客户端回退使用的严格白名单边缘缓存代理与多联赛聚合接口

## 本地测试

```powershell
cd cloud-worker
node --test test/*.test.mjs
```

## 部署步骤

> 以下命令会使用 Cloudflare Wrangler（无需安装生产依赖，通过 `npx wrangler` 运行即可）。

### 1. 登录 Cloudflare

```powershell
cd cloud-worker
npx wrangler login
```

### 2. 创建 D1 数据库并更新 `wrangler.toml`

```powershell
Copy-Item .\wrangler.toml.example .\wrangler.toml
npx wrangler d1 create myscore-notify
```

将命令输出中的 `database_id` 填入本地 `cloud-worker/wrangler.toml` 的 `database_id = "..."`（该文件已被 `.gitignore` 忽略，**不要把真实 `database_id` 或任何密钥提交到仓库**）。

### 3. 初始化远程表结构

```powershell
npx wrangler d1 execute myscore-notify --remote --file=./schema.sql
```

### 4. 配置密钥（Secrets）

```powershell
npx wrangler secret put SYNC_TOKEN
npx wrangler secret put SCMAX_SENDKEY
```

- `SYNC_TOKEN`：自定义一串随机字符串，供 MyScore App / 测试脚本调用接口时放在 `Authorization: Bearer <SYNC_TOKEN>`。
- `SCMAX_SENDKEY`：在 Server酱 Max 新建的 `SendKey`（格式 `scx-<uid>-...`），Worker 会自动解析出 `https://<uid>.max.ft07.com/v1/send`。

### 5. 部署 Worker

```powershell
npx wrangler deploy
```

部署完成后会得到 `https://myscore-notify.<your-subdomain>.workers.dev`。

## 实测验证（用一场已完结真实比赛）

```powershell
$BASE = "https://myscore-notify.<your-subdomain>.workers.dev"
$TOKEN = "<你的 SYNC_TOKEN>"
$HEADERS = @{ Authorization = "Bearer $TOKEN"; "Content-Type" = "application/json" }

# 1. 健康检查（无需鉴权）
Invoke-RestMethod "$BASE/health"

# 2. 插入一场已完结的真实比赛，并设置 checkNow = true
$BODY = @{
  matchId = "espn:epl:<eventId>:<compId>"
  startMs = [DateTimeOffset]::Parse("2026-12-27T15:00:00Z").ToUnixTimeMilliseconds()
  home    = "Home Team"
  away    = "Away Team"
  checkNow = $true
} | ConvertTo-Json
Invoke-RestMethod -Method Post -Uri "$BASE/v1/subscriptions/upsert" -Headers $HEADERS -Body $BODY

# 3. 立即触发一次检查（也可以不执行这一步，直接划掉手机 App 锁屏等下一个 5 分钟 Cron）
Invoke-RestMethod -Method Post -Uri "$BASE/v1/check-now" -Headers $HEADERS

# 4. 查看状态（应变为 status = "sent"，并保存 scmax_message_id）
Invoke-RestMethod -Uri "$BASE/v1/subscriptions" -Headers $HEADERS
```

再次执行 `/v1/check-now` 或等待下一个 5 分钟 Cron，确认**不会重复推送**。
