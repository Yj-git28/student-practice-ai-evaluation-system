# 全栈一键启动（Docker Compose 干净环境部署）

用 Docker 在**干净环境**下一条命令拉起整套系统：Nginx + 后端 + Kafka + Redis + MySQL + ES。
宿主机只需安装 Docker Desktop（含 WSL2），**不需要本机 JDK / Maven / Node / MySQL / Redis / ES / Kafka**。

## 一键启动

先进到本目录：

```powershell
cd <项目目录>\deploy\docker
```

### 情况 A：拿到了离线镜像包（推荐，避免联网拉镜像）

先加载镜像，再启动。**一定用 `up -d`，不要加 `--build`**——本地已有镜像时 compose 直接复用；一旦加 `--build`，ES 会重新联网装 smartcn 插件，国内很可能失败。

```powershell
docker load -i <路径>\group10-all-images.tar
docker compose -f docker-compose.services.yml up -d
```

### 情况 B：没有离线包，网络能访问国外源

```powershell
docker compose -f docker-compose.services.yml up -d --build
```

首次会联网构建后端镜像、ES 镜像（装 smartcn 插件）并导入 MySQL 快照，需几分钟；ES 镜像来自 `docker.elastic.co`，国内经常拉不动，所以优先用情况 A。

启动后浏览器打开：

```text
http://localhost
```

> 纯 HTTP 部署，无需任何证书配置，干净环境一键启动即可直接访问。

> 另一个 `docker-compose.yml` 是早期版本（仅 Redis + Kafka + ES），保留作参考，日常用上面那个即可。

## 包含的服务（docker-compose.services.yml）

| 服务 | 容器名 | 镜像 | 宿主机端口 | 说明 |
|---|---|---|---|---|
| Nginx | group10-nginx | nginx:1.25-alpine | 80 | 托管前端 `frontend-dist` + 反代 /api、/ws 到**容器内**后端；纯 HTTP 无需证书 |
| 后端 | group10-backend | 自建（JDK17 + fat jar） | 8080 | Spring Boot 应用，连接全部走容器网络服务名 |
| Kafka | group10-kafka | apache/kafka:3.7.0 | 9092 | KRaft 单节点，双监听（容器 `kafka:9092` / 宿主机 `127.0.0.1:9092`） |
| Redis | group10-redis | redis:7-alpine | 6379 | 无密码 |
| Elasticsearch | group10-elasticsearch | 自建（8.8.1 + smartcn） | 9200 | 关闭安全认证，单节点，挂载项目内自带数据（158 文档） |
| MySQL | group10-mysql | mysql:8.0 | 3307 | 容器内 3306；首次启动自动导入共享库快照 |

数据流：

```text
浏览器 → Nginx(80) → backend:8080 → mysql / redis / kafka / elasticsearch（容器服务名）
```

## 只发这个 docker 文件夹可以吗？

**可以，全栈都能跑。** 本目录已自包含，所有挂载都是相对路径：

```text
deploy/docker/
├─ docker-compose.services.yml
├─ nginx/nginx.conf
├─ frontend-dist/         # 前端构建产物
├─ backend/               # 后端 Dockerfile + app.jar（已构建好的 fat jar）
├─ es/                    # ES 镜像构建上下文（Dockerfile + 插件）
├─ es-data/               # ES 数据（158 条文档）
└─ mysql/initdb/          # MySQL 初始化快照
```

对方解压到任意目录后，按上面"情况 A"先 `docker load -i group10-all-images.tar` 再 `docker compose -f docker-compose.services.yml up -d` 即可，无需后端源码、无需 JDK/Maven。

无需安装任何证书：Nginx 只监听 80 端口提供纯 HTTP 服务，任何人拿到镜像包后都能一键启动并用 `http://localhost` 直接访问。

## 后端是怎么容器化的

- `backend/Dockerfile`：基于 `eclipse-temurin:17-jre-jammy`，把 `app.jar` 打成镜像，健康检查用 `/dev/tcp` 探活 8080。
- `app.jar` 来自 `backend/target/backend-0.0.1-SNAPSHOT.jar`。**升级后端代码后需重新构建并复制**：

```powershell
cd <项目>\backend
mvn -DskipTests package
copy target\backend-0.0.1-SNAPSHOT.jar <项目>\deploy\docker\backend\app.jar
```

- 容器里用 `SPRING_PROFILES_ACTIVE=docker` 禁用 `application-local.properties` 里写死的 `127.0.0.1` 地址，改用 compose 注入的环境变量：
  - `DB_URL` → `jdbc:mysql://mysql:3306/...`（容器服务名 + 容器端口 3306）
  - `REDIS_HOST=redis`、`KAFKA_BOOTSTRAP_SERVERS=kafka:9092`、`APP_ES_URL=http://elasticsearch:9200`
  - `APP_MQ_BROKER=kafka`（演示消息队列）、`APP_UPLOAD_DIR=/app/uploads`（挂卷持久化）

## Kafka 双监听说明

容器网络内与宿主机访问 Kafka 用不同端口，互不干扰：

- **容器内**（后端）连 `kafka:9092`（INTERNAL 监听器）
- **宿主机**（Flink 手动任务 / IDEA 调试）连 `127.0.0.1:9092`（映射到容器 19092 的 EXTERNAL 监听器）

所以你之前手动启动 Flink 用的 `KAFKA_BOOTSTRAP_SERVERS=127.0.0.1:9092` **不用改**。

## MySQL 说明

- 首次启动自动执行 `mysql/initdb/00-training_eval.sql` 导入共享库快照（25 表、3 视图、132 用户）。
- 数据存在卷 `mysql-data`，`docker compose down` 不丢；只有 `down -v` 才清空。
- 初始化脚本只在数据卷为空时执行一次。换快照：重新导出 SQL → `down -v` → `up -d --build`。
- 快照来自 `10.23.39.195`，后续共享库变更不会自动同步。
- 容器账号 yujie / 123456 是演示值，正式部署请用环境变量覆盖。
- 宿主机映射 3307 是因为本机 3306 常被占用；别人机器若 3307 也占用，改 compose 端口映射即可（容器内仍是 3306，后端 DB_URL 用服务名不受影响）。

## 老师 / 评委机器上怎么用“真实 AI”

**先说结论：默认这包里是“模拟 AI”，要真调模型必须在 `.env` 里填一次 key。**

原因很直接：容器里的后端连的是**包内 MySQL 快照**（`mysql/initdb/00-training_eval.sql`），不是团队共享库 `10.166.93.195`。而我们配好的那把密钥是写在共享库的 `sys_config.api_key` 里的，快照里没有这一行 → 老师机器上 `keyConfigured=false` → 所有“AI 初评”都是 `70 + 文件名hash % 16` 的模拟分（界面看着正常，但一次模型都没调）。

三种做法，按推荐顺序：

### 做法 1（推荐）：`.env` 里填 key，一行搞定

```powershell
cd deploy\docker
copy .env.example .env
notepad .env          # 把 AI_API_KEY= 改成 AI_API_KEY=sk-xxxx
docker compose -f docker-compose.services.yml up -d --force-recreate backend1 backend2
```

`AI_API_KEY` 会被注入到两个后端容器里，**环境变量优先级最高**（高于数据库里的 `sys_config.api_key`），不依赖任何库、不依赖共享网段。

注意：老师机器必须能访问 `https://api.deepseek.com`（公司/校园网可能要放行）。换厂商只改 `AI_BASE_URL` + `AI_MODEL` 两行，通义/智谱/Kimi 都是 OpenAI 兼容接口，代码不用动。

### 做法 2：让老师自己在页面上填

部署起来后，用 `admin` 登录 → 「系统配置」→ 云端 API 密钥 → 填自己的 key → 保存。
写进的是容器内 MySQL 的 `sys_config.api_key`（AES-GCM 密文），全容器生效，不需要重启。
适合“老师自己有 key、不想改文件”的场景。缺点：`down -v` 清库后要重填。

### 做法 3（不推荐）：把我们的密钥打进初始化 SQL

往 `mysql/initdb/00-training_eval.sql` 的 `sys_config` 里插一条 `api_key` 的密文，老师开箱即用。
**但等于把团队共用 key 打包分发**——加密用的是代码里写死的演示口令，任何拿到包的人都能解出来，额度也由你承担。只有“完全不想让老师动手、且能接受 key 外泄”时才这么做，而且要换成低额度专用 key。

### 填完怎么验证是真的

```powershell
# 1) 登录拿 token（容器内有 admin 账号，密码见 README 账号说明）
$login = Invoke-RestMethod 'http://localhost:8080/api/auth/login' -Method Post -ContentType 'application/json' -Body '{"username":"admin","password":"123456"}'
$h = @{ Authorization = "Bearer $($login.data.token)" }

# 2) 配置自检：keyConfigured 必须为 true
Invoke-RestMethod 'http://localhost:8080/api/ai/status' -Headers $h

# 3) 真打一次模型：返回 {"ok":true,"reply":"ok"} 才算通
Invoke-RestMethod 'http://localhost:8080/api/ai/health' -Headers $h
```

或直接看容器日志，出现这一行就是真的：

```
AI 状态：enabled=true, key=已配置, mode=cloud, model=deepseek-chat, baseUrl=https://api.deepseek.com/v1
```

`key=未配置` 说明 `.env` 没生效（常见原因：改完 `.env` 只 `restart` 没 `--force-recreate`，`restart` 不会重新读取 `.env`）。

## 常用命令

```powershell
# 启动/重建全部
docker compose -f docker-compose.services.yml up -d --build

# 查看状态（6 个都应 healthy）
docker compose -f docker-compose.services.yml ps

# 查看日志
docker compose -f docker-compose.services.yml logs -f
docker compose -f docker-compose.services.yml logs -f backend

# 停止（保留数据）
docker compose -f docker-compose.services.yml down

# 只重启某服务
docker compose -f docker-compose.services.yml restart backend
```

## 验证清单

```powershell
# 后端直连
curl http://127.0.0.1:8080/api/auth/captcha        # 应 200

# 经 Nginx HTTP
curl -I http://localhost                            # 应 200

# Redis → PONG
docker exec group10-redis redis-cli ping

# ES（含 smartcn，158 文档）
curl http://127.0.0.1:9200/_cat/indices?v

# MySQL（应看到 training_eval）
docker exec -e MYSQL_PWD=<root密码> group10-mysql mysql -uroot -e "SHOW DATABASES;"

# 浏览器打开 http://localhost，登录后用顶部全局搜索框搜"实训"应命中 26 条
```

容器内服务连通性可在 backend 容器里验证：

```powershell
docker exec group10-backend getent hosts mysql redis kafka elasticsearch
```

## 数据持久化

- ES 数据：`es-data/`（相对路径，随包分发）
- MySQL：`mysql-data` 卷
- Kafka / Redis：`kafka-data` / `redis-data` 卷
- 上传文件：`backend-uploads` 卷（容器内 `/app/uploads`）

`docker compose down` 都不删；只有 `down -v` 清空 Docker 卷。

## 后端 jar 构建（从源码部署时）

`deploy/docker/backend/app.jar` 是 102MB 的构建产物，超过 GitHub 单文件 100MB 限制，因此**不随仓库分发**（已在 `.gitignore` 中忽略）。本地已打包好的 jar 不受影响，可直接用于 Docker 构建；从 GitHub 克隆后按下面两步生成 jar 再启动：

```bash
# 1. 在项目根目录打包后端（需要 JDK 17 + Maven）
mvn -f backend/pom.xml -q package -DskipTests
cp backend/target/backend-0.0.1-SNAPSHOT.jar deploy/docker/backend/app.jar

# 2. 回到 deploy/docker 目录启动
cd deploy/docker
docker compose -f docker-compose.services.yml up -d --build
```

## 注意事项

- ES 首次构建要从 elastic.co 拉基础镜像并下载 smartcn 插件，需要外网。
- **启动容器 ES 前先停掉本机独立安装的 ES**，否则 9200 端口冲突。
- 需要空闲端口：80 / 8080 / 3307 / 6379 / 9092 / 9200。
- Docker 安装在 C 盘还是 D 盘不影响使用（本项目已用目录联接迁到 D 盘，对包无影响）。
