#!/bin/bash
# Flink 一键自检：在 Git Bash 里执行 `bash flink-check.sh`
# 输出：Flink 进程 / 消费组 LAG / training_stat 结果 / Kafka 结果主题消息数

echo "============================================"
echo " Flink 一键自检  $(date '+%Y-%m-%d %H:%M:%S')"
echo "============================================"

# 0. 依赖服务
echo ""
echo "[0] 依赖容器状态"
docker ps --format "{{.Names}}: {{.Status}}" | grep -E "group10-kafka|group10-mysql" || echo "    Kafka/MySQL 未运行！"

# 1. Flink 进程（用日志最后更新时间判断：作业每30秒写一次 checkpoint 日志）
echo ""
echo "[1] Flink 作业进程"
SCRIPT_DIR="$(cd "$(dirname "$0")" && pwd)"
NOW=$(date +%s)
LATEST=0
for f in "$SCRIPT_DIR/flink-job.log" "D:/Group10SE/.git-backup-20261216-2135/flink_job_run.log"; do
  [ -f "$f" ] || continue
  MT=$(stat -c %Y "$f" 2>/dev/null || echo 0)
  [ "$MT" -gt "$LATEST" ] && LATEST=$MT
done
if [ "$LATEST" -gt 0 ]; then
  AGE=$((NOW - LATEST))
  if [ "$AGE" -lt 40 ]; then
    echo "    RUNNING  （日志 ${AGE} 秒前更新，作业存活）"
  else
    echo "    STOPPED  （日志最后更新于 ${AGE} 秒前，作业已停止；启动见 flink-start.sh）"
  fi
  echo "    [判断依据：checkpoint 每30秒写一次日志，判定最多有40秒延迟]"
else
  echo "    STOPPED  （无运行日志，作业未启动；启动见 flink-start.sh）"
fi

# 2. Kafka 消费组 LAG
echo ""
echo "[2] Kafka 消费组 flink-stat（LAG=0 表示消费干净；no active members 表示 Flink 没连着）"
docker exec group10-kafka sh -c '/opt/kafka/bin/kafka-consumer-groups.sh --bootstrap-server localhost:9092 --describe --group flink-stat 2>/dev/null' | head -6 || echo "    查询失败"

# 3. MySQL 结果表
echo ""
echo "[3] MySQL training_stat 结果表"
echo "    总行数: $(docker exec group10-mysql sh -c 'MYSQL_PWD=123456 mysql -N -u yujie -D training_eval -e "SELECT COUNT(*) FROM training_stat" 2>/dev/null')"
docker exec group10-mysql sh -c 'MYSQL_PWD=123456 mysql -u yujie -D training_eval -e "SELECT id,training_id,FROM_UNIXTIME(window_start/1000) AS win,submit_count,avg_score,good_count,pass_count,fail_count FROM training_stat ORDER BY id DESC LIMIT 5" 2>/dev/null' | sed 's/^/    /'

# 4. Kafka 结果主题消息数
echo ""
echo "[4] Kafka training-stat-topic 消息数（Flink 双写结果流）"
CNT=$(docker exec group10-kafka sh -c 'timeout 6 /opt/kafka/bin/kafka-console-consumer.sh --bootstrap-server localhost:9092 --topic training-stat-topic --from-beginning 2>/dev/null | wc -l')
echo "    $CNT 条"

echo ""
echo "============================================"
echo "说明：表里没新数据 = Flink 没跑(见[1]) 或 窗口未被 watermark 触发(需再传几次/发哨兵)"
echo "============================================"
