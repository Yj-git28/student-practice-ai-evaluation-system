#!/bin/bash
# Flink 一键启动：在 Git Bash 里执行 `bash flink-start.sh`
# 启动后本终端会持续刷日志（这是正常的，窗口别关）；按 Ctrl+C 停止作业。
# 日志同时保存到本目录 flink-job.log，可用 `tail -f flink-job.log` 在另一个终端看。

# 由脚本自身位置推导项目根目录，换机器/换路径也能用
SCRIPT_DIR="$(cd "$(dirname "$0")" && pwd)"
PROJECT_ROOT="$(cd "$SCRIPT_DIR/../.." && pwd)"
FLINK_JOB_DIR="$PROJECT_ROOT/flink-job"
LOG_FILE="$SCRIPT_DIR/flink-job.log"

if [ ! -f "$FLINK_JOB_DIR/target/flink-job-0.0.1-SNAPSHOT.jar" ]; then
  echo "找不到 jar：$FLINK_JOB_DIR/target/flink-job-0.0.1-SNAPSHOT.jar"
  echo "请先打包：cd '$FLINK_JOB_DIR' && mvn -DskipTests package"
  exit 1
fi

cd "$FLINK_JOB_DIR" || exit 1

export JDBC_URL="jdbc:mysql://127.0.0.1:3307/training_eval?useUnicode=true&characterEncoding=utf8&serverTimezone=Asia/Shanghai&useSSL=false&allowPublicKeyRetrieval=true"
export JDBC_USERNAME="yujie"
export JDBC_PASSWORD="123456"
export KAFKA_BOOTSTRAP_SERVERS="127.0.0.1:9092"
export FLINK_SOURCE_TOPIC="ai-scored-event-topic"
export FLINK_SINK_TOPIC="training-stat-topic"
export FLINK_WINDOW_SECONDS="60"
export LOG4J_CONFIG="$PROJECT_ROOT/../.workbuddy/log4j2-demo.properties"

echo "启动 Flink 统计作业...  jar=$FLINK_JOB_DIR/target/flink-job-0.0.1-SNAPSHOT.jar"
echo "日志同步写入: $LOG_FILE"
echo "看到 Source/Sink ... RUNNING 即启动成功；按 Ctrl+C 停止。"
echo "============================================================"

# 前台运行（不用 & 后台），日志 tee 到文件；exec 保证 Ctrl+C 能直接杀掉作业
java -Dlog4j.configurationFile="$LOG4J_CONFIG" -jar target/flink-job-0.0.1-SNAPSHOT.jar 2>&1 | tee "$LOG_FILE"
