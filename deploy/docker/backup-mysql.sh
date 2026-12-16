#!/usr/bin/env bash
# MySQL 全量备份 + binlog 位点记录
# 用法：bash backup-mysql.sh
# 产物：backups/full_YYYYMMDD_HHMMSS.sql （全量）+ 文件头部注释里记录 binlog 位点
#
# --single-transaction：InnoDB 一致性快照，不锁表，线上可跑
# --flush-logs：切一个新的 binlog 文件，使备份之后的变更都落到新文件，便于定点恢复
# --master-data=2：把 CHANGE MASTER TO ... MASTER_LOG_FILE / MASTER_LOG_POS 写成注释（可被 mysqlbinlog 读取）
set -euo pipefail

CONTAINER="${MYSQL_CONTAINER:-group10-mysql}"
ROOT_PWD="${MYSQL_ROOT_PASSWORD:-root123456}"
DB="${MYSQL_DATABASE:-training_eval}"
BACKUP_DIR="${BACKUP_DIR:-./backups}"
STAMP="$(date +%Y%m%d_%H%M%S)"
OUT="${BACKUP_DIR}/full_${STAMP}.sql"

mkdir -p "$BACKUP_DIR"

echo "[1/2] mysqldump 全量备份 -> ${OUT}"
docker exec "$CONTAINER" \
  mysqldump -uroot -p"${ROOT_PWD}" \
    --single-transaction \
    --flush-logs \
    --master-data=2 \
    --routines --triggers --events \
    --databases "$DB" > "$OUT"

echo "[2/2] 备份完成，binlog 位点（恢复时从这里开始重放）："
grep -m1 'CHANGE MASTER TO' "$OUT" || true
echo "备份文件: $(du -h "$OUT" | cut -f1)  $OUT"
