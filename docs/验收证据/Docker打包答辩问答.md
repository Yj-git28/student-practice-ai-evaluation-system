# Docker 打包答辩问答（含标准答案）

> 依据本项目真实实现整理。老师问到 Docker 打包 / 一键部署 / 镜像 / Compose 时，按此回答即可。
> 核心事实：本项目**打成一个离线 tar（6 个镜像）+ 一份源码目录**，不是"一个镜像 = 整个项目"。

---

## 一、镜像与打包基础

### Q1：你们项目打成了几个镜像？为什么不是一个？
**答**：6 个镜像。docker compose 里定义了 6 类服务：Nginx、后端、Kafka、Redis、MySQL、ES（后端起了两个容器但共用同一个镜像）。
没有打成一个镜像，是因为各服务职责不同、运行环境不同（后端要 JDK、ES 要带插件、Nginx 是静态服务器），分开镜像符合单一职责、便于独立升级和扩容；一个镜像塞所有服务既难维护也不符合容器最佳实践。

### Q2：后端镜像是怎么构建出来的？
**答**：写了一个 Dockerfile，`FROM eclipse-temurin:17-jre-jammy` 作为运行环境，把 `mvn package` 打出的 Spring Boot fat jar（`app.jar`）COPY 进去，暴露 8080，用 `bash /dev/tcp` 探活做健康检查，ENTRYPOINT 里执行 `java -jar`。fat jar 自带全部依赖，不需要单独装 Tomcat。

### Q3：为什么选 JDK 17？
**答**：项目用 Spring Boot 4.1.1，它要求 Java 17 以上；团队开发环境也统一用 JDK 17，保证编译和运行版本一致。

### Q4：ES 镜像为什么不用官方现成的，要自己 build？
**答**：官方 8.8.1 镜像没有中文分词插件，而系统的全局搜索要检索中文，所以在官方镜像基础上加了一行 `elasticsearch-plugin install analysis-smartcn` 预装 smartcn 分词器。

### Q5：这样做有什么代价？你们怎么解决的？
**答**：代价是首次 build 要联网去 `docker.elastic.co` 下插件，国内经常超时失败。解决办法就是把构建好的镜像 `docker save` 成离线 tar 发给别人，对方 `docker load -i` 直接还原，完全绕开网络。这也是我们做离线镜像包的首要原因。

---

## 二、离线包（save / load）

### Q6：什么是离线镜像包？为什么要导出 tar？
**答**：`docker save` 能把多个本地镜像（含分层、元数据、历史）序列化进一个 tar 文件，对方用 `docker load -i` 就能全部还原。意义有三：①解决 ES 镜像/插件国内拉不动；②不依赖网络，答辩现场稳定；③保证所有人镜像版本完全一致。

### Q7：`docker save` 和 `docker export`、`docker commit` 有什么区别？
**答**：save 针对**镜像**，完整保留分层和历史，配合 load 使用；export 针对**容器**，只导出文件系统快照，会丢失分层和历史；commit 是把容器的改动提交成一个新镜像。我们要完整分发多个镜像，所以选 save/load。

### Q8：包多大？能传到 GitHub 吗？
**答**：约 1.3GB。GitHub 单文件限制 100MB，传不上去，也不该传。走网盘、U 盘或内网共享发送，并附一份 SHA256 校验值，对方加载前核对，防止传输损坏或被篡改。

### Q9：重新打一次相同的包会不会报错？
**答**：不会。`docker save -o` 对已存在的文件直接覆盖，`docker pull` 对已有镜像提示 up to date，`>` 重定向也会覆盖校验值文件。唯一要注意的是旧 tar 别正被网盘/杀毒占用，另外确保磁盘有足够空间（覆盖是先清空再写入）。

### Q10：怎么保证包是可用的？
**答**：最关键是做一次干净环境验证：找一个新目录只放源码，`docker load -i` 加载 tar，再 `up -d`，确认 7 个容器全部 healthy、浏览器能访问 `http://localhost`、全局搜索能命中数据。这是打包完成的黄金标准。

---

## 三、Compose 与服务编排

### Q11：你们的 compose 里有几个服务？端口怎么映射？
**答**：7 个容器服务：Nginx（80，纯 HTTP）、后端 1（8080）、后端 2（8081）、Kafka（9092）、Redis（6379）、MySQL（宿主机 3307）、ES（9200）。其中两个后端容器共用一个镜像。

### Q12：MySQL 为什么映射到 3307 而不是 3306？
**答**：很多开发机本机装了 MySQL 占用 3306，为了避免冲突，宿主机端口映射成 3307；容器内仍是标准 3306，后端通过容器网络服务名 `mysql:3306` 访问，所以映射改不改都不影响应用连接。

### Q13：启动命令为什么用 `up -d` 而强调不要加 `--build`？
**答**：离线包场景里镜像已经预装到本地，`up -d` 会直接复用；一旦加 `--build`，Compose 会强制重建 ES 镜像、重新联网装 smartcn 插件，国内很可能失败。`--build` 只在"改了代码要重建镜像"时才用。

### Q14：两个后端实例是干什么用的？
**答**：Nginx 配了 upstream 负载均衡池，把请求分发到 backend1 和 backend2，用来演示负载均衡和横向扩展能力。每个实例用 `APP_INSTANCE_ID` 标识，响应里能看到请求落到哪台。

### Q15：容器之间怎么互相找到对方？地址写死了吗？
**答**：没有写死 IP。用 `SPRING_PROFILES_ACTIVE=docker` 关掉 local 配置里写死的 127.0.0.1，改用 Compose 注入的环境变量：`DB_URL=jdbc:mysql://mysql:3306/...`、`REDIS_HOST=redis`、`KAFKA_BOOTSTRAP_SERVERS=kafka:9092`、`APP_ES_URL=http://elasticsearch:9200`。Docker 内置 DNS 会把服务名解析成容器 IP。

### Q16：Kafka 为什么要配两个监听端口？
**答**：双监听解决"容器内"和"宿主机"两种访问场景：后端容器走内部监听 `kafka:9092`；宿主机上的 Flink 手动任务、IDEA 调试走外部监听 `127.0.0.1:9092`（映射到容器 19092）。两套地址互不干扰。

### Q17：健康检查怎么做的？有什么用？
**答**：后端 Dockerfile 用 `/dev/tcp` 探活 8080，不依赖额外工具；MySQL、Redis、ES、后端都在 Compose 里配了 healthcheck。Nginx 通过 `depends_on: condition: service_healthy` 等后端真正就绪才启动，避免反向代理刚开始就返回 502。

---

## 四、数据与持久化

### Q18：容器里的数据库数据是哪来的？删容器会丢吗？
**答**：MySQL 首次启动会自动执行 `mysql/initdb/00-training_eval.sql` 导入项目快照（含全部表、视图和演示数据）。数据存在命名卷 `mysql-data`，`docker compose down` 不会丢，只有 `down -v` 才会清空；初始化脚本只在数据卷为空时执行一次。

### Q19：还有哪些数据需要持久化？
**答**：ES 索引用项目内 `es-data/` 目录（随包分发，含 158 条文档）；上传文件在 `backend-uploads` 卷（容器内 `/app/uploads`）；Kafka、Redis 各有自己的数据卷。这些都是相对路径或命名卷，`down` 都不丢。

### Q20：密钥（数据库密码、API Key、COS 密钥）怎么处理的？会不会硬编码在镜像里？
**答**：没有硬编码。敏感配置通过环境变量注入：数据库密码、AI API Key 等从同目录的 `.env` 读取（已 gitignore，不进版本库），Compose 用 `${VAR:-默认值}` 占位符注入容器。另外安全加固后，数据库密码和 JWT 密钥在配置里是 `ENC(...)` 密文，由启动时的解密模块还原，明文不落盘。

---

## 五、安全与环境交付

### Q21：为什么采用纯 HTTP 部署，不做 HTTPS？安全怎么保证？
**答**：课程设计交付目标是"干净环境一键启动、任何机器直接打开"，本地自签证书需要每台机器导入根 CA、还会遇到证书不受信任和过期问题，反而影响答辩演示。因此 Nginx 只监听 80 端口，不依赖任何证书，`docker compose up -d` 后直接访问 `http://localhost`。安全方面并未裸奔：后端仍有登录鉴权、JWT、密码加密、Nginx 安全响应头（X-Content-Type-Options、X-Frame-Options、CSP 等）；若真实部署到公网，在最外层网关或反向代理统一加 TLS 证书即可，应用容器无需改动。

### Q22：老师机器上没有 Docker 怎么办？
**答**：我们提供了 `docker-installer` 文件夹，含 Docker Desktop 安装包、启用 WSL2 和配置国内镜像加速的脚本，按 README 顺序执行即可。

### Q23：一个 `docker-compose.yml`，一个 `docker-compose.services.yml`，用哪个？
**答**：用 `docker-compose.services.yml`，它是全栈完整版（7 个服务）。另一个是早期参考版（只有 Redis、Kafka、ES），保留作说明，日常不用。

### Q24：这套离线包方案有什么缺点？
**答**：①包体大（1.3GB），传输和分发麻烦；②镜像版本固化，代码更新后要重新 build 并重新打 tar；③宿主机需要空闲 80/3307/9092 等端口。但它换来的是环境一致、不依赖网络、答辩现场稳定，对课程设计交付场景是合适的取舍。

### Q25：改了后端代码后，完整重新打包流程是什么？
**答**：①`mvn -DskipTests package` 重新编译；②把 `target/backend-0.0.1-SNAPSHOT.jar` 复制到 `deploy/docker/backend/app.jar`；③`docker compose build backend1` 重建后端镜像；④`docker save` 重新导出 tar；⑤重新生成 SHA256 并分发。如果合入了安全加固代码，还要确认 `ENC(...)` 解密模块正常，否则容器起来连不上库。
