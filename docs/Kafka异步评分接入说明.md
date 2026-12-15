# Kafka 异步评分接入说明

> 适用代码：`backend/src/main/java/org/example/backend/mq/`
> 目标：把"学生提交实训成果 → AI 初评"从同步算分改为 Kafka 异步评分，同时保留 Redis Stream 与同步算分两条降级链路。

## 1. 链路结构

```
学生提交成果（TrainingResultController /api/result/submit）
        │  事务提交后投递
        ▼
AiScorePublisher（接口）
        ├── KafkaAiScorePublisher   → topic: ai-score-topic
        └── RedisStreamQueue        → stream: mq:ai:score
        │
        ▼
消费者（两者互斥注册，同一条消息只会被其中一个消费）
        ├── KafkaAiScoreConsumer    → 算分、回写 training_result、清看板缓存
        └── AiScoreConsumer         → 同上的 Redis 版实现
        │
        ▼  处理失败
   Kafka：DefaultErrorHandler 重试 2 秒 × 3 次 → 转投 ai-score-topic.DLT
   Redis：不 ACK 留 PENDING → 30 秒后认领重投 → 3 次失败转 mq:ai:score:dead
```

为什么要抽一层 `AiScorePublisher`：业务代码不感知具体中间件，答辩时可以现场改一行配置切换 Kafka / Redis / 同步算分，演示"消息队列解决削峰与解耦"的对比效果。

## 2. 三套模式切换

改 `backend/src/main/resources/application-local.properties`（或环境变量）：

| 模式 | 配置 | 提交接口返回 | 适用场景 |
|---|---|---|---|
| Kafka 异步 | `app.mq.enabled=true`、`app.mq.broker=kafka` | `aiStatus=QUEUED`，分数稍后轮询 | 默认演示链路 |
| Redis 异步 | `app.mq.enabled=true`、`app.mq.broker=redis` | 同上 | 没装 Kafka 的组员 |
| 同步算分 | `app.mq.enabled=false` | `aiStatus=DONE`，直接带分数 | 答辩现场降级兜底 |

对应环境变量：`MQ_ENABLED`、`MQ_BROKER`、`KAFKA_BOOTSTRAP_SERVERS`。

## 3. 关键参数

| 配置项 | 默认值 | 说明 |
|---|---|---|
| `app.mq.kafka.topic` | `ai-score-topic` | 主 topic，应用启动自动创建 |
| `app.mq.kafka.dead-letter-topic` | `ai-score-topic.DLT` | 死信 topic |
| `app.mq.kafka.partitions` | `3` | 分区数＝消费并行上限 |
| `app.mq.kafka.replicas` | `1` | 单机只能 1；集群调大但不得超过 broker 数 |
| `app.mq.kafka.concurrency` | `1` | 消费线程数，建议 ≤ 分区数 |
| `app.mq.kafka.send-timeout-ms` | `3000` | 等 broker 确认的超时，超时降级同步算分 |
| `spring.kafka.producer.acks` | `all` | 所有 ISR 副本写入才算成功 |
| `spring.kafka.consumer.auto-offset-reset` | `earliest` | 新消费组从头消费，避免漏算 |
| `spring.kafka.listener.ack-mode` | `record` | 每条处理完即提交位点 |

设计取舍：
- **key 用 resultId**：同一条提交固定落同一分区，保证"先提交后复核"这类操作不乱序。
- **同步等待 broker 确认**：教学场景 QPS 很低，牺牲一点延迟换取"投递失败立刻降级同步算分"，不会出现记录一直没分数。
- **事务提交后投递**：`publishAfterCommit` 保证消费者读到的 `training_result` 行已经 commit，避免查不到记录。
- **脏消息不重试**：`BizException`、`IllegalArgumentException` 直接进死信，防止坏消息卡住整个分区。

## 4. 本地启动 Kafka（Windows，无 Docker）

已提供脚本，首次运行会自动格式化 KRaft 存储，之后直接启动：

```powershell
powershell -ExecutionPolicy Bypass -File deploy\kafka\start-kafka.ps1
```

脚本默认读取 `D:\Group10SE\kafka_2.13-4.4.0`，Kafka 装在别处时先设置 `$env:KAFKA_HOME`。手动步骤等价于：

```powershell
cd D:\Group10SE\kafka_2.13-4.4.0

# 1) 生成集群 ID
.\bin\windows\kafka-storage.bat random-uuid

# 2) 用上面的 ID 格式化存储（只做一次）
.\bin\windows\kafka-storage.bat format -t <CLUSTER_ID> -c .\config\server.properties --standalone

# 3) 启动 broker（前台运行，关掉窗口即停止）
.\bin\windows\kafka-server-start.bat .\config\server.properties
```

Windows 注意：**不要用 `kafka-topics.bat --delete` 删主题**。Windows 上文件句柄未释放会导致 `AccessDeniedException`，broker 会把整个日志目录判为 failed 并退出；确需清空数据时，停掉 broker，删除 `log.dirs` 目录后重新格式化。

验证：

```powershell
.\bin\windows\kafka-topics.bat --bootstrap-server 127.0.0.1:9092 --list
.\bin\windows\kafka-console-consumer.bat --bootstrap-server 127.0.0.1:9092 --topic ai-score-topic --from-beginning
```

## 5. 端到端验证步骤

1. 启动 Kafka broker（见上）与后端应用；
2. 用学生账号登录，调用 `POST /api/result/submit`（form-data：`trainingId` + `file`）；
3. 响应里 `aiStatus=QUEUED`；
4. 后端日志出现 `AI 初评消息已投递 Kafka key=... id=ai-score-topic-x@y`；
5. 1 秒内出现 `AI 初评完成(Kafka) resultId=...`；
6. 轮询 `GET /api/result/{resultId}/ai`，`aiStatus` 变为 `DONE`；
7. 想演示死信：往 topic 发一条缺字段的 JSON，观察它被转投到 `ai-score-topic.DLT`。

```powershell
# 演示死信（缺 resultId）
'{"trainingId":"1","userId":"1"}' | .\bin\windows\kafka-console-producer.bat --bootstrap-server 127.0.0.1:9092 --topic ai-score-topic
.\bin\windows\kafka-console-consumer.bat --bootstrap-server 127.0.0.1:9092 --topic ai-score-topic.DLT --from-beginning
```

## 6. 生产环境注意事项

- **副本与 broker 数**：`replicas` ≤ broker 数量，否则建 topic 会失败；三节点起建议 `replicas=2~3`。
- **分区数只能增不能减**，按峰值吞吐预留（单分区约几 MB/s 量级）。
- **监控**：消费延迟（`kafka-consumer-groups.sh --describe` 的 LAG）是首要指标，LAG 持续上涨说明消费者跟不上。
- **不要依赖自动建 topic**：应用端 `NewTopic` 已显式声明分区与副本，与 Docker 里的 `KAFKA_AUTO_CREATE_TOPICS_ENABLE=false` 保持一致。
- **消息保留**：默认 7 天，演示环境可调小；死信 topic 建议保留更久便于排查。

## 7. 消息可靠性四项保证（验收对照）

课程设计要求的四项可靠性保证，均已落到代码/配置，并配可视化验收页 `https://localhost/mq-reliability.html`。

| 要求 | 机制 | 代码 / 配置位置 | 现场验证 |
|---|---|---|---|
| ① 消息不丢失（三端确认） | 生产端 `acks=all` + `send().get(3s)` 同步等回执；Broker 端 ISR 副本全部落盘；消费端 `ack-mode=record` 处理成功才提交；投递失败降级同步算分 | `application.properties` 98-109 行、`KafkaAiScorePublisher` | 正常提交看 `AI 初评消息已投递 ... id=ai-score-topic-0@N`；停 Kafka 提交看"降级为同步算分" |
| ② 消息不重复（幂等去重） | 生产端幂等 producer + 消费入口 Redis `SETNX mq:ai:done:{resultId}` 占位；处理失败 `release` 回滚，避免重试被误判为重复 | `AiScoreDeduplicator`、`TrainingResultService.applyAiScore` | 同一 resultId 连发两次，日志出现一次"AI 初评完成"+一次"重复消息已跳过(幂等去重)" |
| ③ 消息不乱序（分区键） | 以 `resultId` 作 key，同一提交固定落同一分区，分区内位点有序、单线程顺序消费 | `KafkaAiScorePublisher:54-62` | 发多条相同 key，日志 `id=ai-score-topic-0@N` 分区号一致、offset 递增 |
| ④ 堆积处理 | 异步削峰；并发度可调到分区数上限；重试 3 次进死信不卡分区；AdminClient 定时打印 LAG | `application.properties` 95/108 行、`KafkaLagMonitor` | 批量提交看 `totalLag` 上涨，调大 `concurrency` 后回落；脏消息进 `ai-score-topic.DLT` |

新增配置项：

| 配置 | 默认 | 说明 |
|---|---|---|
| `app.mq.dedup.enabled` | true | 幂等去重开关，可现场关闭对比 |
| `app.mq.dedup.ttl-seconds` | 86400 | 去重窗口（24 小时） |
| `app.mq.kafka.lag-interval-ms` | 15000 | LAG 监控打印间隔 |

**去重的关键**：处理失败必须 `release` 占位 key，否则 Kafka 重试 / Redis 重投会被误判为重复消息而丢单；Redis 不可用时降级为不去重，由"按 resultId 更新"的业务幂等兜底。

**可视化验收**：`https://localhost/mq-reliability.html` 提供四项交互演示（三端确认、SETNX 去重、分区键顺序、LAG 堆积治理），可直接截图验收。
