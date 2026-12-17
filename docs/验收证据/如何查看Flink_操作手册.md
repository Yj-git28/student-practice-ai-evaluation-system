# 如何查看 Flink（自己动手版）

> 环境：Windows + Docker Desktop + Git Bash。所有命令默认在 **Git Bash** 里敲。
> 关键认知：**本项目 Flink 不是 Docker 容器，也没有 Web UI**。它是独立 fat jar，以内嵌 MiniCluster 跑在本机 JVM 里。
> 所以"看 Flink" = 看三样东西：**① 启动终端的日志　② MySQL `training_stat` 表　③ Kafka `training-stat-topic`**。

> **懒人一键启动**：在本目录执行 `bash flink-start.sh`，自动设好环境变量并启动作业；本终端持续刷日志，`Ctrl+C` 停止，日志同时存到 `flink-job.log`。
> **懒人一键自检**：在本目录执行 `bash flink-check.sh`，一次输出 Flink 进程 / 消费组 LAG / 结果表 / 结果主题消息数四项，不用逐条敲命令。
> 典型用法：先 `bash flink-start.sh` 启动（窗口别关），另开一个 Git Bash 跑 `bash flink-check.sh` 看状态。

---

## 一句话记住

| 想看什么 | 去哪看 |
|---|---|
| 作业活着没、有没有报错 | 启动它的那个终端窗口（日志实时滚动） |
| 聚合算出来的统计结果 | MySQL `training_stat` 表（最直观，验收首选） |
| Flink 双写出去的结果流 | Kafka `training-stat-topic` |
| 消费进度、有没有消息堆积 | Kafka 消费组 `flink-stat` 的 LAG（见下方"补充观察法"） |

---

## 补充观察法：不开终端日志也能判断 Flink 状态

> 说明：本项目 fat jar **不含 `flink-runtime-web` 依赖、源码未配 rest.port，8081 是后端服务不是 Flink Dashboard**，所以没有网页版 Flink UI。但下面几招可以从侧面观察。

### 方法一：看 Kafka 消费组 LAG（判断 Flink 在不在消费、有没有堆积）

```bash
docker exec group10-kafka sh -c '/opt/kafka/bin/kafka-consumer-groups.sh --bootstrap-server localhost:9092 --describe --group flink-stat'
```
- `CURRENT-OFFSET` 追上 `LOG-END-OFFSET`、`LAG=0` → 消息都被消费完了
- 有 `CONSUMER-ID` 且 `HOST` 不为空 → Flink 正连着消费
- 显示 `has no active members` → Flink 没在跑
- `LAG` 持续 >0 → 消息在堆积，Flink 处理不过来或卡住了

> 实测记录：验证完成后 3 个分区 LAG 全为 0、`no active members`，说明当时消息已全部消费干净、之后 Flink 停止。

### 方法二：看 checkpoint（判断作业是否健康存活）

日志里出现 `Completed checkpoint N for job <id>` 就说明作业活着、状态在持续保存：
```bash
grep "Completed checkpoint" "D:/Group10SE/.git-backup-20261216-2135/flink_job_run.log" | tail -5
```
checkpoint 每 30 秒一次，编号一直增长 = 作业稳定运行。

### 方法三：从上游确认事件有没有发出来（判断是不是 Flink 的问题）

```bash
docker logs group10-backend-1 2>&1 | grep "已评分事件已投递"
```
有输出说明后端评分事件正常投递；没有则说明问题在上游（上传/AI 评分环节），不在 Flink。

### 方法四：一条命令汇总看（自己排查时用）

依次看：消费组 LAG → 结果表行数 → 上游投递日志，三步就能定位"是没发、没消费、还是没算出来"。

---

## 流程 A：Flink 已经在跑 → 直接看结果

### A0. 先确认 Kafka 和 MySQL 活着

```bash
docker ps --format "table {{.Names}}\t{{.Status}}" | grep -E "kafka|mysql"
```
两个都应显示 `Up ... (healthy)`。

### A1. 看 MySQL 统计结果（推荐先看这个）

```bash
docker exec group10-mysql sh -c 'MYSQL_PWD=123456 mysql -u yujie -D training_eval -e "SELECT id,training_id,FROM_UNIXTIME(window_start/1000) AS win,submit_count,avg_score,good_count,pass_count,fail_count FROM training_stat ORDER BY id"'
```
每产生一个"实训 × 60秒窗口"的聚合结果就多一行。字段含义：
- `submit_count` 提交数，`avg_score` 平均分
- `good_count` 分数≥85，`pass_count` 60~84，`fail_count` <60

### A2. 看 Kafka 结果主题（验证双写的另一路）

```bash
docker exec group10-kafka sh -c 'timeout 8 /opt/kafka/bin/kafka-console-consumer.sh --bootstrap-server localhost:9092 --topic training-stat-topic --from-beginning'
```
看到类似一行的 JSON 就对了：
```json
{"trainingId":888888,"windowStart":...,"submitCount":3,"avgScore":69.7,"goodCount":1,"passCount":1,"failCount":1}
```
> 注意：`timeout 8` 到点会报 `TimeoutException`，这是**正常的**，表示读完了没有更多消息，不是错误。

### A3. 看运行日志

日志在**启动 Flink 的那个终端窗口**里实时滚动。如果你是后台启动并重定向到了文件，用：

```bash
tail -f "D:/Group10SE/.git-backup-20261216-2135/flink_job_run.log"
```
健康标志（grep 一下）：
```bash
grep -E "RUNNING|checkpoint|switched" "D:/Group10SE/.git-backup-20261216-2135/flink_job_run.log" | tail -20
```
看到 `Source ... switched ... to RUNNING`、`Sink ... switched ... to RUNNING`、`Completed checkpoint N` 就说明作业正常。

---

## 流程 B：Flink 没跑 → 从零启动并验证

### B1. 启动作业

在 Git Bash 里整段复制执行（**末尾不要加 `&`**，否则进程会被回收）：

```bash
cd "D:/Group10SE/student-practice-ai-evaluation-system/flink-job"
export JDBC_URL="jdbc:mysql://127.0.0.1:3307/training_eval?useUnicode=true&characterEncoding=utf8&serverTimezone=Asia/Shanghai&useSSL=false&allowPublicKeyRetrieval=true"
export JDBC_USERNAME="yujie"
export JDBC_PASSWORD="123456"
export KAFKA_BOOTSTRAP_SERVERS="127.0.0.1:9092"
export FLINK_SOURCE_TOPIC="ai-scored-event-topic"
export FLINK_SINK_TOPIC="training-stat-topic"
export FLINK_WINDOW_SECONDS="60"
java -Dlog4j.configurationFile="D:/Group10SE/.workbuddy/log4j2-demo.properties" -jar target/flink-job-0.0.1-SNAPSHOT.jar
```

窗口会刷很多日志，**别关**。约 10 秒后出现 `Source ... RUNNING` 和 `Sink ... RUNNING` 即启动成功。

> 想后台跑、日志存文件，把最后一行换成：
> `exec java -Dlog4j.configurationFile="D:/Group10SE/.workbuddy/log4j2-demo.properties" -jar target/flink-job-0.0.1-SNAPSHOT.jar 2>&1 | tee "D:/Group10SE/.git-backup-20261216-2135/flink_job_run.log"`
> 然后用另一个终端 `tail -f` 那个文件看。

### B2. 造几条测试数据（让 Flink 有东西可算）

用写好的脚本直接发（3 条评分事件 + 1 条推进水位线的哨兵）：

```bash
"C:/Users/YuJie/.workbuddy/binaries/python/versions/3.13.12/python.exe" "D:/Group10SE/.git-backup-20261216-2135/send_flink_event.py"
"C:/Users/YuJie/.workbuddy/binaries/python/versions/3.13.12/python.exe" "D:/Group10SE/.git-backup-20261216-2135/send_watermark.py"
```

> **为什么需要哨兵**：Flink 用的是**事件时间**窗口，靠 watermark 触发。只发窗口内的事件，窗口不会自动关闭计算。必须再发一条 `scoreTime` 落在窗口结束之后的事件，把 watermark 推过去，窗口才会输出结果。这是正常机制，不是 bug。

### B3. 看结果

等 10~15 秒，重复 **流程 A 的 A1 / A2**。应该看到 `training_stat` 多出一行、Kafka 结果主题多出一条 JSON。

### B4. 停止作业

- 前台启动：在终端按 `Ctrl + C`。
- 后台启动：用 PowerShell 执行 `Get-CimInstance Win32_Process -Filter "name='java.exe'" | ? {$_.CommandLine -like '*flink-job*'} | % { Stop-Process -Id $_.ProcessId -Force }`

---

## 常见问题

**Q：Kafka 命令报 "No such file or directory /opt/kafka/..."？**
A：Git Bash 会把 `/opt/...` 转义成 Windows 路径。必须用 `sh -c` 包住整条命令，就像上面 A2 那样。

**Q：`training_stat` 一直不新增行？**
A：检查三件事——(1) Flink 终端是否 `RUNNING`；(2) 是否发了事件且发了哨兵推进 watermark；(3) 事件 JSON 里 `trainingId`/`aiScore`/`scoreTime` 字段是否齐全，缺字段会被当脏消息丢弃。

**Q：后端自己评分会触发 Flink 吗？**
A：只有当后端 `app.mq.broker=kafka` 时才会投递归因事件。Docker 里的后端已设为 kafka；本机裸跑后端若用默认 redis 模式则不会产生事件流，需要设 `APP_MQ_BROKER=kafka`。

**Q：教学演示时数据太多想清空 `training_stat`？**
A：`docker exec group10-mysql sh -c 'MYSQL_PWD=123456 mysql -u yujie -D training_eval -e "DELETE FROM training_stat"'`
