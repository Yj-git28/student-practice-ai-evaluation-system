#!/usr/bin/env bash
# 时间点恢复（PITR）：先恢复全量备份，再用 binlog 重放到"误操作前一秒"
# 用法：bash restore-mysql.sh <备份sql> "<恢复到哪个时间点, 如 2026-12-16 10:29:59>"
# 示例：bash restore-mysql.sh backups/full_20261216_100000.sql "2026-12-16 10:29:59"
#
# 原理：binlog(ROW) 记录了每一条数据变更，把备份位点之后、误操作时刻之前的变更
#       重新执行一遍，即可把库恢复到误操作的瞬间之前——这是 sys_log 审计表做不到的。
set -euo pipefail

BACKUP_FILE="${1:?用法: restore-mysql.sh <备份sql> [停止时间点]}"
STOP_TIME="${2:-}"
CONTAINER=${MYSQL_CONTAINER:-group10-mysql}
ROOT_PWD=${MYSQL_ROOT_PASSWORD:-root123456}
DB=${MYSQL_DATABASE:-training_eval}
BINLOG_PREFIX=mysql-bin

echo "=== 时间点恢复（PITR）演示 ==="
echo "备份文件: $BACKUP_FILE"
echo "目标库:   $DB"
echo ""

# 1) 从备份头部注释里取出全量备份对应的 binlog 文件名与位置（--master-data=2 写入）
echo "--- 1. 读取备份的 binlog 位点 ---"
grep -m1 'CHANGE MASTER TO' "$BACKUP_FILE" || echo "(备份中没有位点信息，请确认用 --master-data=2 生成)"
echo ""

# 2) 恢复全量备份（会覆盖目标库，生产环境务必先备份当前库）
echo "--- 2. 恢复全量备份 ---"
echo "docker exec -i ${CONTAINER} mysql -uroot -p<pwd> < ${BACKUP_FILE}"
echo "# 实际执行（取消下一行注释）："
echo "# docker exec -i \"\$CONTAINER\" mysql -uroot -p\"\$ROOT_PWD\" < \"\$BACKUP_FILE\""
echo ""

# 3) 用 mysqlbinlog 重放增量，截止到误操作前一秒
echo "--- 3. 重放 binlog 到指定时间点 ---"
if [ -n "$STOP_TIME" ]; then
  STOP_ARG="--stop-datetime=${STOP_TIME}"
  echo "截止时刻: ${STOP_TIME}（误操作前一秒）"
else
  STOP_ARG=""
  echo "未指定时间点，将重放到 binlog 末尾（全量恢复）"
fi
echo "docker exec ${CONTAINER} mysqlbinlog ${STOP_ARG} /var/lib/mysql/${BINLOG_PREFIX}.* \\"
echo "  | docker exec -i ${CONTAINER} mysql -uroot -p<pwd> ${DB}"
echo ""
echo "=== 演示结束。生产环境请先备份当前库再演练。 ==="
