# MyScore 云端赛果推送（Cloudflare Workers + D1）

零外部依赖的 Cloudflare Worker + D1 定时查分服务：每 5 分钟检查到期订阅，确认比赛完场后通过 **Server酱 Max** 推送比分到手机锁屏，并通过数据库原子锁避免重复通知。

## 目录结构

- `src/index.js`：HTTP API 与 Cron (`* * * * *`) 入口
- `src/scheduler.js`：到期查询、按开赛时间智能唤醒、赛前 5 分钟提醒（CS2 改为真正开打时提醒）、节末/半场/小局阶段推送、原子认领锁与重试/过期策略
- `src/sources.js`：ESPN（`scoreboard` 批量优先，缺失回退 `summary`）与 5EPlay CS2 查分解析
- `src/notify.js`：Server酱 Max `/v1/send` 标题/正文格式化与发送
- `src/competitions.js`：赛事清单、状态归一与检查时间估算
- `schema.sql`：D1 表结构与索引
- `test/worker.test.mjs`：基于 Node 24 内置 `node:test` 的单元测试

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
