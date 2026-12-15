# 本机依赖服务一键启动（Docker Compose）

用 Docker 代替手动安装 Nginx / Redis / Kafka / Elasticsearch / MySQL，一条命令拉起整套本机依赖。

## 用哪个文件

推荐用 **`docker-compose.services.yml`**（Nginx + Kafka + Redis + ES + MySQL 五个服务）：

```powershell
cd D:\Group10SE\student-practice-ai-evaluation-system\deploy\docker
docker compose -f docker-compose.services.yml up -d
```

> 另一个 `docker-compose.yml` 是早期版本（Redis + Kafka + ES，ES 用空的 Docker 卷），保留作参考，日常用上面那个即可。

## 只发这个 docker 文件夹可以吗？

**可以。** 本目录已经自包含，所有挂载都使用相对路径，不依赖外面的 `frontend/dist` 或 `deploy/nginx/cert`：

```text
deploy/docker/
├─ docker-compose.services.yml
├─ nginx/nginx.conf
├─ cert/                  # cert.pem、key.pem、mkcert-rootCA.pem
├─ frontend-dist/         # 前端构建产物，已复制进来
├─ es/                    # ES 镜像构建上下文（Dockerfile + 插件）
├─ es-data/               # ES 数据（158 条文档）
└─ mysql/initdb/          # MySQL 初始化快照
```

对方解压到任意目录后，在本目录执行 `docker compose -f docker-compose.services.yml up -d` 即可。

注意两点：

1. **后端 8080 不在这个文件夹里**，仍需对方单独启动后端；否则页面能开，但点功能会 502。
2. **HTTPS 安全锁**：证书由 mkcert 本地 CA 签发。若希望对方浏览器也显示安全锁，让对方把本目录 `cert/mkcert-rootCA.pem` 导入“受信任的根证书颁发机构”。不导入也能用，只是浏览器会提示不安全。

## 包含的服务（docker-compose.services.yml）

| 服务 | 容器名 | 镜像 | 端口 | 说明 |
|---|---|---|---|---|
| Nginx | group10-nginx | nginx:1.25-alpine | 80 / 443 | 托管本目录自带 `frontend-dist` + 反代 /api、/ws 到后端 8080；80 跳 443 HTTPS |
| Redis | group10-redis | redis:7-alpine | 6379 | 无密码 |
| Kafka | group10-kafka | apache/kafka:3.7.0 | 9092 | KRaft 单节点，无需 ZooKeeper，自动建 topic |
| Elasticsearch | group10-elasticsearch | 自建（8.8.1 + smartcn） | 9200 | 关闭安全认证，单节点，**挂载项目内自带数据** |
| MySQL | group10-mysql | mysql:8.0 | 3307 | 容器内部 3306；宿主机映射 3307，首次启动自动导入共享库快照 |

## MySQL 说明（重要）

- 镜像首次启动时会自动执行 `mysql/initdb/00-training_eval.sql`，把共享库快照导入本机容器。
- 数据存在 Docker 卷 `mysql-data` 中，`docker compose down` 不会丢；只有 `docker compose down -v` 才会清空。
- **初始化脚本只在数据卷为空时执行一次**。如果你想换成最新的共享库快照：
  1. 重新导出 `mysql/initdb/00-training_eval.sql`；
  2. 执行 `docker compose -f docker-compose.services.yml down -v`（会清空 Kafka / Redis / MySQL 数据卷）；
  3. 再执行 `up -d`。
- 快照来自组内共享库 `10.23.39.195:3306`。后续共享库里的数据变更**不会自动同步**到容器，需要重新导出。
- 容器账号与 `backend/src/main/resources/application-local.properties.example` 中的示例保持一致；正式部署前请修改演示密码。
- 当前 compose 把容器 3306 映射到宿主机 **3307**，因为本机已有一个 MySQL 占用 3306。后端连接串也已同步使用 3307。若别人机器 3307 被占用，可同时修改 compose 端口映射和后端 `spring.datasource.url`。

## 使用方法

在本目录（`deploy/docker`）打开 PowerShell：

```powershell
# 启动全部五个服务（首次 ES 需构建镜像装插件，MySQL 需导入快照，会慢几分钟）
docker compose -f docker-compose.services.yml up -d

# 查看运行状态
docker compose -f docker-compose.services.yml ps

# 查看日志
docker compose -f docker-compose.services.yml logs -f

# 停止（不删数据）
docker compose -f docker-compose.services.yml down

# 只重启某个服务，例如 MySQL
docker compose -f docker-compose.services.yml restart mysql
```

## 验证

```powershell
# Redis → PONG
docker exec group10-redis redis-cli ping

# Kafka（列出 topic，空列表也正常）
docker exec group10-kafka /opt/kafka/bin/kafka-topics.sh --bootstrap-server localhost:9092 --list

# ES（集群名 group10-search，含 smartcn 插件，158 条文档）
curl http://127.0.0.1:9200
curl http://127.0.0.1:9200/_cat/indices?v
curl http://127.0.0.1:9200/_cat/plugins

# MySQL（应能看到 training_eval 库）
docker exec group10-mysql mysql -uroot -p"$MYSQL_ROOT_PASSWORD" -e "SHOW DATABASES;"

# 前端 + HTTPS
浏览器打开 https://localhost
```

## 数据说明（重要）

- **ES 数据**已复制到项目内 `deploy/docker/es-data`，里面有已经灌好的 `global_search_v2` 索引（158 条文档）和 `global_search` 别名。使用相对路径挂载，发给别人解压到任意目录都能用。`docker compose down` 不会删这些数据。
- **启动 ES 容器前，先确保本机独立安装的 ES 没在运行**（占用 9200 端口会冲突）。本机 ES 和 Docker ES 二选一。
- ES 容器配置里 `cluster.name: group10-search`，与之前的本机 ES 保持一致。
- Kafka / Redis / MySQL 数据存在 Docker 卷（`kafka-data` / `redis-data` / `mysql-data`）里，`docker compose down` 不丢，只有 `down -v` 才清空。
- MySQL 初始化脚本在 `deploy/docker/mysql/initdb/`，打包发给别人时**必须一起带上**。

## 与项目配置的对应

`backend/src/main/resources/application-local.properties` 中：

```properties
spring.datasource.url=jdbc:mysql://127.0.0.1:3307/training_eval?useUnicode=true&characterEncoding=utf8&serverTimezone=Asia/Shanghai&useSSL=false&allowPublicKeyRetrieval=true
spring.data.redis.host=127.0.0.1        # 对应 redis 容器 6379
spring.kafka.bootstrap-servers=127.0.0.1:9092   # 对应 kafka 容器 9092
app.es.url=http://127.0.0.1:9200        # 对应 es 容器 9200（默认值）
```

容器端口都映射到 `127.0.0.1`，后端配置不用再改。

## 注意

- 后端（8080）需单独启动：nginx 的 `/api`、`/ws` 反代到它，不启动后端的话前端页面能看但点功能会 502。
- ES 首次构建要从 elastic.co 拉基础镜像并下载 smartcn 插件，需要能访问外网。
- 顶部栏的全局搜索框依赖后端 `/api/search/*` + ES，三者都在跑才能出结果。
- 打包给其他同学时，直接发整个 `deploy/docker` 文件夹即可（已自包含 `mysql/initdb`、`es-data`、`frontend-dist`、`cert`）。对方还需自行准备后端 8080，并确保本机没有占用 80/443/3307/6379/9092/9200 端口的服务。Docker 安装在 C 盘还是 D 盘不影响使用。

## 从 GitHub 拉取后怎么跑

先确认仓库里真的包含以下文件（它们不是二进制大文件，但一定要提交上去）：

```text
deploy/docker/                      整个目录
deploy/docker/cert/key.pem          HTTPS 私钥（已在 .gitignore 里加例外）
deploy/docker/frontend-dist/        前端构建产物
deploy/docker/es-data/              ES 数据
deploy/docker/mysql/initdb/         数据库快照
```

然后：

```powershell
# 1. 启动 Docker 依赖服务
cd <仓库目录>\deploy\docker
docker compose -f docker-compose.services.yml up -d

# 2. 另开一个终端，构建并启动后端（需要 JDK 17 + Maven，首次需联网拉依赖）
cd <仓库目录>\backend
mvn -DskipTests package
java -jar target\backend-0.0.1-SNAPSHOT.jar

# 3. 浏览器打开
# https://localhost
```

`application.properties` 已给数据库账号、密码和 JWT 密钥设置本地演示默认值，所以别人即使没有 `application-local.properties` 也能启动后端。正式部署请用环境变量覆盖，不要沿用演示值。

如果对方希望浏览器显示 HTTPS 安全锁，把 `deploy/docker/cert/mkcert-rootCA.pem` 导入“受信任的根证书颁发机构”。
