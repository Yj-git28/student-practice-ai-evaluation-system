package org.example.backend.search;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.connection.stream.MapRecord;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 补偿消费者：把 SearchRetryQueue 里的失败写操作重新执行一遍。
 *
 * 两个定时任务：
 *   pollOnce  —— 每 5 秒拉新消息，成功才 ACK
 *   reclaim   —— 每 30 秒认领"超过 60 秒没 ACK"的消息（进程崩过的情况）
 *
 * 次数控制：每条消息最多重试 app.es.retry.max-attempts 次，超了转死信并 ACK，
 * 防止 ES 长时间不可用时队列无限堆积、日志被刷爆。
 */
@Component
public class SearchRetryConsumer {

    private static final Logger log = LoggerFactory.getLogger(SearchRetryConsumer.class);

    private final SearchRetryQueue queue;
    private final SearchSyncService syncService;

    @Value("${app.es.retry.enabled:true}")
    private boolean enabled;

    @Value("${app.es.retry.consumer:es-worker-1}")
    private String consumer;

    @Value("${app.es.retry.max-attempts:5}")
    private int maxAttempts;

    @Value("${app.es.retry.claim-idle-ms:60000}")
    private long claimIdleMs;

    private volatile boolean groupReady = false;

    public SearchRetryConsumer(SearchRetryQueue queue, SearchSyncService syncService) {
        this.queue = queue;
        this.syncService = syncService;
    }

    @Scheduled(fixedDelayString = "${app.es.retry.poll-interval-ms:5000}")
    public void pollOnce() {
        if (!enabled || !ensureGroupOnce()) return;
        try {
            List<MapRecord<String, Object, Object>> records =
                    queue.poll(consumer, 10, Duration.ofMillis(1500));
            for (MapRecord<String, Object, Object> record : records) {
                handle(record, false);
            }
        } catch (Exception e) {
            // Redis 不可用属可降级路径，等下一轮
            log.debug("ES 补偿队列轮询失败：{}", e.getMessage());
        }
    }

    @Scheduled(fixedDelayString = "${app.es.retry.reclaim-interval-ms:30000}")
    public void reclaimStale() {
        if (!enabled || !groupReady) return;
        List<MapRecord<String, Object, Object>> stale =
                queue.claimStale(Duration.ofMillis(claimIdleMs), 10);
        for (MapRecord<String, Object, Object> record : stale) {
            handle(record, true);
        }
    }

    private void handle(MapRecord<String, Object, Object> record, boolean reclaimed) {
        String msgId = record.getId().getValue();
        Map<String, String> payload = new LinkedHashMap<>();
        record.getValue().forEach((k, v) -> payload.put(String.valueOf(k), String.valueOf(v)));

        String entity = payload.getOrDefault("entity", "");
        String action = payload.getOrDefault("action", "upsert");
        Long bizId = parseLong(payload.get("bizId"));
        if (bizId == null) {
            queue.acknowledge(msgId);
            return;
        }

        long attempt = queue.incrAttempt(msgId);
        if (attempt > maxAttempts) {
            log.warn("ES 补偿超过 {} 次仍失败，转入死信：{} {} {}", maxAttempts, entity, action, bizId);
            queue.deadLetter(payload, "重试 " + maxAttempts + " 次仍失败");
            queue.acknowledge(msgId);
            queue.clearAttempt(msgId);
            return;
        }

        try {
            syncService.applyNow(entity, bizId, action);
            queue.acknowledge(msgId);
            queue.clearAttempt(msgId);
            log.info("ES 补偿成功（第 {} 次{}）：{} {} {}", attempt,
                    reclaimed ? "，认领" : "", entity, action, bizId);
        } catch (Exception e) {
            // 不 ACK：消息留在 PENDING，靠 reclaimStale 或下一轮再试
            log.warn("ES 补偿失败（第 {}/{} 次）：{} {} {} → {}", attempt, maxAttempts,
                    entity, action, bizId, e.getMessage());
        }
    }

    private boolean ensureGroupOnce() {
        if (groupReady) return true;
        boolean ok = queue.ensureGroup();
        groupReady = ok;
        return ok;
    }

    private Long parseLong(String s) {
        try {
            return s == null ? null : Long.parseLong(s);
        } catch (NumberFormatException e) {
            return null;
        }
    }
}