package org.example.backend.schedule.core;

import org.example.backend.common.BizException;
import org.example.backend.schedule.lock.RedisLockService;
import org.example.backend.schedule.mapper.ScheduleLogMapper;
import org.example.backend.schedule.mapper.ScheduleTaskMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.net.InetAddress;
import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 定时任务统一调度入口。
 *
 * 工作流程：
 *   1. 周期性扫描 sys_schedule_task 中到点且启用的任务；
 *   2. 每个任务先抢 Redis 分布式锁，抢不到说明其它实例在跑，本轮跳过（多实例防重）；
 *   3. 抢到锁 → 写 RUNNING 日志 → 按 task_code 分发到对应 TaskHandler；
 *   4. 成功记 SUCCESS；失败记 FAIL 并累计重试次数，达到上限置 DEAD；
 *   5. finally 释放锁。
 *
 * 失败后下一个扫描周期自动重试；手动触发绕过到点判断，但仍走抢锁与日志。
 */
@Component
public class ScheduleDispatcher {

    private static final Logger log = LoggerFactory.getLogger(ScheduleDispatcher.class);

    /** 锁有效期：略大于任务最长执行时间，防止实例崩溃后死锁 */
    private static final long LOCK_TTL_MS = 300_000;

    private final ScheduleTaskMapper taskMapper;
    private final ScheduleLogMapper logMapper;
    private final RedisLockService lockService;
    private final Map<String, TaskHandler> handlers;
    private final String instanceIp;

    public ScheduleDispatcher(ScheduleTaskMapper taskMapper,
                              ScheduleLogMapper logMapper,
                              RedisLockService lockService,
                              List<TaskHandler> handlerList) {
        this.taskMapper = taskMapper;
        this.logMapper = logMapper;
        this.lockService = lockService;
        Map<String, TaskHandler> map = new HashMap<>();
        handlerList.forEach(handler -> map.put(handler.code(), handler));
        this.handlers = map;
        this.instanceIp = resolveIp();
    }

    /** 扫描周期：默认 60 秒扫一次，任务自身间隔由配置表决定 */
    @Scheduled(fixedDelayString = "${app.schedule.scan-interval-ms:60000}")
    public void scanDueTasks() {
        List<Map<String, Object>> tasks;
        try {
            tasks = taskMapper.listDue();
        } catch (Exception e) {
            log.warn("扫描定时任务失败，下一轮重试: {}", e.toString());
            return;
        }
        for (Map<String, Object> task : tasks) {
            String code = asString(task.get("taskCode"));
            try {
                doRun(task, code, false);
            } catch (Exception e) {
                log.warn("任务 {} 调度异常: {}", code, e.toString());
            }
        }
    }

    /** 后台手动触发：绕过到点判断，仍走抢锁、日志与重试计数 */
    public void manualRun(String code) {
        Map<String, Object> task = taskMapper.selectByCode(code)
                .orElseThrow(() -> new BizException(4001, "定时任务不存在"));
        doRun(task, code, true);
    }

    private void doRun(Map<String, Object> task, String code, boolean manual) {
        TaskHandler handler = handlers.get(code);
        if (handler == null) {
            log.warn("任务 {} 未找到对应处理器，跳过", code);
            return;
        }

        String lockKey = "schedule:lock:" + code;
        String token = lockService.tryLock(lockKey, LOCK_TTL_MS);
        if (token == null) {
            log.info("任务 {} 已被其它实例占用，本轮跳过", code);
            return;
        }

        Long logId = logMapper.insertRunning(code, instanceIp);
        ScheduleContext ctx = new ScheduleContext(code);
        int maxRetry = asInt(task.get("maxRetry"), 3);
        int prevRetry = manual ? 0 : logMapper.lastRetryCount(code);
        LocalDateTime now = LocalDateTime.now();

        try {
            handler.execute(ctx);
            logMapper.finish(logId, "SUCCESS", prevRetry, ctx.getAffectedCount(),
                    ctx.getMessage() != null ? ctx.getMessage() : "执行成功");
            taskMapper.updateRunState(code, now, nextRunAt(now, task));
            log.info("定时任务 {} 执行成功，影响 {} 条", code, ctx.getAffectedCount());
        } catch (Exception e) {
            int retry = prevRetry + 1;
            boolean dead = retry >= maxRetry;
            String status = dead ? "DEAD" : "FAIL";
            String msg = e.toString();
            logMapper.finish(logId, status, retry, ctx.getAffectedCount(), msg);
            taskMapper.updateRunState(code, now, nextRunAt(now, task));
            log.warn("定时任务 {} 第 {} 次失败（{}）: {}", code, retry, status, msg);
        } finally {
            lockService.unlock(lockKey, token);
        }
    }

    private LocalDateTime nextRunAt(LocalDateTime now, Map<String, Object> task) {
        int minutes = asInt(task.get("intervalMinutes"), 5);
        return now.plusMinutes(minutes);
    }

    private static String resolveIp() {
        try {
            return InetAddress.getLocalHost().getHostAddress();
        } catch (Exception e) {
            return "unknown";
        }
    }

    private static String asString(Object value) {
        return value == null ? null : String.valueOf(value);
    }

    private static int asInt(Object value, int defaultValue) {
        if (value instanceof Number n) {
            return n.intValue();
        }
        try {
            return value == null ? defaultValue : Integer.parseInt(String.valueOf(value));
        } catch (NumberFormatException e) {
            return defaultValue;
        }
    }
}
