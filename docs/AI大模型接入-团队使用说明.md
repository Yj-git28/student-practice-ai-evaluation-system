# AI 大模型接入 —— 团队使用说明

> 2026-12-16：共享库里已经配好可用的模型密钥，**连共享库的机器开箱即真调模型**，不需要每人再申请 key。
> 本文只讲“怎么用”和“怎么确认自己真的在用”，接入实现细节见 `docs/数据大屏与实时推荐-实现说明.md` 与 `backend/src/main/java/org/example/backend/ai/AiScoreClient.java`。

---

## 一、结论先看

| 场景 | 结果 |
|---|---|
| 后端连共享库 `10.166.93.195`，且本机没配任何 AI key | ✅ 真调 DeepSeek（密钥从共享库 `sys_config.api_key` 读取，密文） |
| 本机设了环境变量 `AI_API_KEY` 或填了 `application-local.properties` | ⚠️ 用你本机这把，**不读共享库** |
| 后端连本机 3307 离线库 | ❌ 那是另一套 `sys_config`，里面没 key，会降级 |

密钥在库里是 `enc:v1:` 前缀的 AES-GCM 密文，接口只回打码值（形如 `sk-****806d`），日志也只打密文片段。

---

## 二、队友怎么用（5 步）

### 1. 拉最新代码

```powershell
cd D:\Group10SE\student-practice-ai-evaluation-system
git pull origin main
```

### 2. 确认本机没有“抢优先级”的 key

优先级从高到低：**环境变量 `AI_API_KEY` > `application-local.properties` 的 `app.ai.api-key` > 共享库 `sys_config.api_key`**。

```powershell
# 应该是空的（没输出才对）
echo $env:AI_API_KEY
Test-Path backend\src\main\resources\application-local.properties
```

如果这个文件存在且里面填了 `app.ai.api-key=sk-...`，那就是用你自己的 key，和共享库无关——留着不影响演示，但排查问题时要知道看的是哪一把。

### 3. 后端连共享库启动

```powershell
$env:DB_URL='jdbc:mysql://10.166.93.195:3306/training_eval?useUnicode=true&characterEncoding=utf8&serverTimezone=Asia/Shanghai&useSSL=false&allowPublicKeyRetrieval=true'
$env:DB_USERNAME='zhoulin'; $env:DB_PASSWORD='123456'
$env:JWT_SECRET='group10-screen-demo-secret-key-please-change-0123456789'
cd backend
mvn -DskipTests package
java -jar target\backend-0.0.1-SNAPSHOT.jar --server.port=8083
```

启动日志里应该看到这一行（`key=已配置` 是关键）：

```
AI 状态：enabled=true, key=已配置, mode=cloud, model=deepseek-chat, baseUrl=https://api.deepseek.com/v1
```

### 4. 用两个接口自检（不花钱 + 花钱各一个）

登录后拿 token（`teacher01/123456` 或 `admin/123456`）：

```powershell
$login = Invoke-RestMethod 'http://localhost:8083/api/auth/login' -Method Post -ContentType 'application/json' -Body '{"username":"admin","password":"123456"}'
$h = @{ Authorization = "Bearer $($login.data.token)" }

# 只看配置，不发模型请求、不花钱
Invoke-RestMethod 'http://localhost:8083/api/ai/status' -Headers $h
# 期望：{"code":200,"data":{"enabled":true,"keyConfigured":true,"mode":"cloud","model":"deepseek-chat"}}

# 真打一次模型（约 1~2 秒、几分钱）
Invoke-RestMethod 'http://localhost:8083/api/ai/health' -Headers $h
# 期望：{"code":200,"data":{"ok":true,"reply":"ok"}}
```

`keyConfigured=false` 就是没读到 key：先查是不是没连共享库，再查是不是环境变量里塞了个错的 `AI_API_KEY`。

### 5. 真正跑一次评分

学生账号上传 **`.docx` / `.pdf` / `.pptx`** 材料提交 → 教师端「作业批改」看 AI 初评。

> 图片（jpg/png）和老 `.doc` 不抽正文，会直接降级成模拟分，这是设计如此，不是 AI 坏了。

---

## 三、怎么判断“是真模型还是降级假分”

| 观察点 | 真模型 | 降级模拟 |
|---|---|---|
| 分数 | 60~95 之间，同一份文件稳定（有缓存），不同文件差异大 | 固定落在 `70~85`，由 `文件名+用户名` 的 hash 决定，改个文件名分数就变 |
| 评语 | 会点名材料里的具体内容（“数据库设计 12 张表”“缺少压测数据”） | 模板句，只有几句轮换 |
| 后端日志 | `AI 探活成功`、无 `AI 调用失败` 告警 | 出现 `AI 调用失败，降级为本地模拟打分：...` |
| 耗时 | 首次 1~3 秒 | 毫秒级返回 |

看到“AI 初评 70 分”先别高兴——很可能是 hash 碰巧。用上面的表核一下，或者直接打 `/api/ai/health`。

---

## 四、常见故障

| 现象 | 原因 | 处理 |
|---|---|---|
| `keyConfigured=false` | 没连共享库 / 连的是本机 3307 离线库 | 核对 `DB_URL` 是否 `10.166.93.195` |
| `/api/ai/health` 返回 500 `AI 不可用：...` | 本机到 `api.deepseek.com` 不通，或 key 额度用尽 | 先 `Test-NetConnection api.deepseek.com -Port 443`；再查额度 |
| 登录直接 500「登录服务暂不可用」 | **Redis 没起**（验证码/会话都在 Redis） | 起 Redis：`D:\Group10SE\redis\redis-server.exe redis.windows.conf`（端口 6380） |
| 改完系统配置没生效 | 本机 `application-local.properties` 优先级更高 | 删掉或清空里面的 `app.ai.api-key` |
| 想换模型/换厂商 | 只改配置，不改代码 | 环境变量 `AI_BASE_URL` + `AI_MODEL`（OpenAI 兼容即可），或改共享库 `sys_config` |
| 有人把运行模式改成 `local` | 全组立刻降级（没跑 Ollama 就连不上 11434） | 改回 `cloud`，或在管理员「系统配置」页改 |

---

## 五、换 / 撤销密钥

**推荐**：管理员登录 → 「系统配置」→ 云端 API 密钥填新值 → 保存。后端会 AES-GCM 加密后写 `sys_config.api_key`，全组下次调用即生效（`resolveApiKey()` 每次现查库，无缓存，不需要重启）。

**撤销**：管理员页把密钥清空保存 → 全组立刻回到降级模式（不会再花钱）。

**注意**：库里那把是“团队共用 key”，谁演示谁消耗额度。建议单独申请一把低额度专用 key 放共享库，个人那把留本机自测（`application-local.properties`），泄了只撤自己那把。

---

## 六、安全边界（别对外吹过头）

`app.crypto.key` / `app.crypto.passphrase` 都没配时，加密用的是代码里写死的演示口令（`CryptoKeys.DEMO_PASSPHRASE`），全组一致——所以**这层加密只防“随手看到”，不防“看过代码的人”**。要真正安全，得给每台机器配 `APP_CRYPTO_KEY`（32 字节 Base64，`java -jar backend.jar --tool:genkey` 生成），但那样密文就不跨机器通用了，共享库里的 key 需要重新用新密钥加密。课程设计场景保持现状即可，心里有数就行。
