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
https://localhost
```

> 另一个 `docker-compose.yml` 是早期版本（仅 Redis + Kafka + ES），保留作参考，日常用上面那个即可。

## 包含的服务（docker-compose.services.yml）

| 服务 | 容器名 | 镜像 | 宿主机端口 | 说明 |
|---|---|---|---|---|
| Nginx | group10-nginx | nginx:1.25-alpine | 80 / 443 | 托管前端 `frontend-dist` + 反代 /api、/ws 到**容器内**后端；80 跳 443 HTTPS |
| 后端 | group10-backend | 自建（JDK17 + fat jar） | 8080 | Spring Boot 应用，连接全部走容器网络服务名 |
| Kafka | group10-kafka | apache/kafka:3.7.0 | 9092 | KRaft 单节点，双监听（容器 `kafka:9092` / 宿主机 `127.0.0.1:9092`） |
| Redis | group10-redis | redis:7-alpine | 6379 | 无密码 |
| Elasticsearch | group10-elasticsearch | 自建（8.8.1 + smartcn） | 9200 | 关闭安全认证，单节点，挂载项目内自带数据（158 文档） |
| MySQL | group10-mysql | mysql:8.0 | 3307 | 容器内 3306；首次启动自动导入共享库快照 |

数据流：

```text
浏览器 → Nginx(443) → backend:8080 → mysql / redis / kafka / elasticsearch（容器服务名）
```

## 只发这个 docker 文件夹可以吗？

**可以，全栈都能跑。** 本目录已自包含，所有挂载都是相对路径：

```text
deploy/docker/
├─ docker-compose.services.yml
├─ nginx/nginx.conf
├─ cert/                  # cert.pem、key.pem、mkcert-rootCA.pem
├─ frontend-dist/         # 前端构建产物
├─ backend/               # 后端 Dockerfile + app.jar（已构建好的 fat jar）
├─ es/                    # ES 镜像构建上下文（Dockerfile + 插件）
├─ es-data/               # ES 数据（158 条文档）
└─ mysql/initdb/          # MySQL 初始化快照
```

对方解压到任意目录后，按上面"情况 A"先 `docker load -i group10-all-images.tar` 再 `docker compose -f docker-compose.services.yml up -d` 即可，无需后端源码、无需 JDK/Maven。

HTTPS 安全锁：证书由 mkcert 本地 CA 签发。若希望对方浏览器也显示安全锁，把 `cert/mkcert-rootCA.pem` 导入"受信任的根证书颁发机构"。不导入也能用，只是浏览器提示不安全。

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

# 经 Nginx HTTPS
curl -k -I https://localhost                        # 应 200

# Redis → PONG
docker exec group10-redis redis-cli ping

# ES（含 smartcn，158 文档）
curl http://127.0.0.1:9200/_cat/indices?v

# MySQL（应看到 training_eval）
docker exec -e MYSQL_PWD=<root密码> group10-mysql mysql -uroot -e "SHOW DATABASES;"

# 浏览器打开 https://localhost，登录后用顶部全局搜索框搜"实训"应命中 26 条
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

## 注意事项

- ES 首次构建要从 elastic.co 拉基础镜像并下载 smartcn 插件，需要外网。
- **启动容器 ES 前先停掉本机独立安装的 ES**，否则 9200 端口冲突。
- 需要空闲端口：80 / 443 / 8080 / 3307 / 6379 / 9092 / 9200。
- Docker 安装在 C 盘还是 D 盘不影响使用（本项目已用目录联接迁到 D 盘，对包无影响）。
