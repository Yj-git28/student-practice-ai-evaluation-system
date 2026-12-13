# Flink 实时统计接入说明

> 适用代码：`flink-job/`（独立 Maven 模块，不打进 Spring Boot fat jar）
> 目标：消费 Kafka 中“已评分事件”，按实训做分钟级事件时间窗口聚合，结果双写到 Kafka 结果主题与 MySQL 统计表，供看板做实时分布统计。

## 1. 链路结构

```
后端 TrainingResultService（AI 初评回写 train_result 后）
        │  发布“已评分事件”
        ▼
Kafka topic: ai-scored-event-topic（由后端应用启动自动创建）
        │
        ▼  Flink 作业 TrainingStatJob
  EventParseFunction  清洗解析：JSON → ScoredEvent，脏消息/缺字段丢弃
        │
        ▼  keyBy(trainingId)
  TumblingEventTimeWindows（默认 60s 滚动窗口，事件时间，水位线容忍 5s 乱序）
        │
        ▼  StatAggregate + StatWindowFunction
  窗口内逐条累加：提交数、分数总和、优/及格/不及格计数 → TrainingStat
        │
        ├──► Kafka topic: training-stat-topic（供看板/其他下游订阅）
        └──► MySQL 表: training_stat（按 实训×窗口 唯一键 upsert）
```

为什么 Flink 独立成模块：Flink 是长驻流处理作业，运行在自己的 JVM（或 Flink 集群）里，和 Web 后端的请求生命周期解耦；后端只负责“评分完成后发一条事件”，统计计算全部交给流处理层。

## 2. 事件契约

`ai-scored-event-topic` 的每条消息是 JSON，字段与后端 `TrainingResultService` 发布的 Map、Flink `ScoredEvent` 一一对应：

| 字段 | 类型 | 说明 |
|---|---|---|
| `resultId` | Long | 提交记录 ID，消息 key |
| `trainingId` | Long | 实训 ID，Flink 分组键 |
| `userId` | Long | 学生 ID |
| `username` | String | 学生姓名 |
| `aiScore` | Integer | AI 初评分数 |
| `aiComment` | String | AI 评语 |
| `scoreTime` | Long | 评分完成时间，epoch 毫秒，作为事件时间字段 |

解析失败、缺 `trainingId` / `aiScore` 的脏消息返回 `null`，由下游 `filter` 丢弃，不阻断整条流。

## 3. 窗口与聚合口径

- **分组**：`keyBy(trainingId)`，不同实训互不影响。
- **窗口**：事件时间滚动窗口，默认 60 秒（`FLINK_WINDOW_SECONDS` 可调）；水位线（watermark）容忍 5 秒乱序，迟到数据在水位线未越过窗口结束前仍可计入。
- **分数段口径**：
  - 优（`goodCount`）：`aiScore >= 85`
  - 及格（`passCount`）：`60 <= aiScore < 85`
  - 不及格（`failCount`）：`aiScore < 60`
- **平均分**：窗口内分数总和 ÷ 提交数，保留一位小数；窗口无数据时为 0。

输出的 `TrainingStat` 同时作为 Kafka 结果消息体和 `training_stat` 表的一行。

## 4. 双写与幂等

- **Kafka 结果流**：写入 `training-stat-topic`，下游可订阅做实时看板。
- **MySQL 统计表**：`training_stat`（建表脚本 `docs/backend/sql/V14__flink_stat.sql`），唯一键 `uk_training_window(training_id, window_start)`。
  - 写入用 `INSERT ... ON DUPLICATE KEY UPDATE`，同一实训同一窗口重复输出时覆盖更新，保证幂等；
  - 窗口起止时间存 epoch 毫秒（`window_start` / `window_end` 为 BIGINT）。

## 5. 配置项

作业全部走环境变量覆盖，未设置时用本地开发默认值（见 `config/JobConfig.java`）：

| 环境变量 | 默认值 | 说明 |
|---|---|---|
| `KAFKA_BOOTSTRAP_SERVERS` | `127.0.0.1:9092` | Kafka broker 地址 |
| `FLINK_SOURCE_TOPIC` | `ai-scored-event-topic` | 输入主题（已评分事件） |
| `FLINK_SINK_TOPIC` | `training-stat-topic` | 输出主题（聚合结果） |
| `FLINK_GROUP_ID` | `flink-stat` | Kafka 消费组 ID |
| `JDBC_URL` | 必填，无默认值 | MySQL 连接串，例如 `jdbc:mysql://<主机>:3306/training_eval?...` |
| `JDBC_USERNAME` | 必填，无默认值 | 数据库账号 |
| `JDBC_PASSWORD` | 必填，无默认值 | 数据库密码 |
| `FLINK_WINDOW_SECONDS` | `60` | 窗口长度（秒） |

后端侧相关配置（`application.properties`）：

| 配置项 | 默认值 | 说明 |
|---|---|---|
| `app.mq.kafka.scored-topic` | `ai-scored-event-topic` | 后端发布评分事件的主题 |

> 注意：只有 `app.mq.broker=kafka` 时后端才会通过 `KafkaScoredEventPublisher` 投递评分事件；`redis` / 同步模式下 `ScoredEventPublisher` 为空实现（`NoopScoredEventPublisher`），不会产生事件流。

## 6. 前置依赖

1. **MySQL**：先执行 `docs/backend/sql/V14__flink_stat.sql` 建好 `training_stat` 表；作业连接的库需可访问。
2. **Kafka broker**：已启动；输入主题由后端应用启动时自动创建，也可手动确认。
3. **JDK 17**：Flink 1.20 要求 Java 11+，本项目统一用 17 编译运行。

## 7. 本地调试与集群提交

### 本地直接运行（JVM 内 mini-cluster）

```powershell
cd flink-job
mvn package -DskipTests
java -jar target/flink-job-0.0.1-SNAPSHOT.jar
```

需要连本机 MySQL / Kafka 时，先用环境变量覆盖对应配置，例如：

```powershell
$env:JDBC_URL="jdbc:mysql://127.0.0.1:3306/training_eval?useUnicode=true&characterEncoding=utf8&serverTimezone=Asia/Shanghai&useSSL=false&allowPublicKeyRetrieval=true"
$env:JDBC_USERNAME="root"
$env:JDBC_PASSWORD="你的密码"
java -jar target/flink-job-0.0.1-SNAPSHOT.jar
```

### 提交到 Flink 集群

```bash
mvn -f flink-job/pom.xml package -DskipTests
bin/flink run -d flink-job/target/flink-job-0.0.1-SNAPSHOT.jar
```

- 打包由 `maven-shade-plugin` 生成 fat jar，主类 `org.example.flink.TrainingStatJob`；
- 作业已开启 30 秒 checkpoint，Kafka 位点与窗口状态可从最近一次快照恢复。

## 8. 端到端验证步骤

1. 启动 MySQL（执行 V14 建表）与 Kafka broker；
2. 启动后端（`app.mq.broker=kafka`），完成一次 AI 初评回写；
3. 后端日志出现 `已评分事件已投递 Kafka resultId=...`；
4. Flink 日志可在对应窗口结束后看到聚合输出；
5. 订阅结果主题查看统计消息：

```powershell
.\bin\windows\kafka-console-consumer.bat --bootstrap-server 127.0.0.1:9092 --topic training-stat-topic --from-beginning
```

6. 查询 `training_stat` 表，确认对应 `training_id + window_start` 一行已 upsert。

## 9. 注意事项

- **事件时间 vs 处理时间**：窗口按 `scoreTime` 事件时间触发，不依赖机器本地时钟；若事件时间缺失，回退为 Kafka 记录时间戳。
- **迟到数据**：默认 5 秒乱序容忍；超过水位线的迟到记录会被丢弃，教学场景可按需调大 `forBoundedOutOfOrderness`。
- **脏消息隔离**：解析失败只丢本条，不会让作业重启或卡住分区。
- **聚合口径变更**：分数段阈值（85 / 60）集中在 `StatAggregate`，调整口径只需改这一处。
- **本地无法连通共享 MySQL / Redis 时**：Flink 作业可先只验证 Kafka → Kafka 链路；MySQL sink 会在连接失败时记录异常，不影响 source 与聚合逻辑本身。
