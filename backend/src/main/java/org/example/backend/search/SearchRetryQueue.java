package org.example.backend.search;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.Range;
import org.springframework.data.redis.connection.stream.Consumer;
import org.springframework.data.redis.connection.stream.MapRecord;
import org.springframework.data.redis.connection.stream.PendingMessage;
import org.springframework.data.redis.connection.stream.PendingMessages;
import org.springframework.data.redis.connection.stream.PendingMessagesSummary;
import org.springframework.data.redis.connection.stream.ReadOffset;
import org.springframework.data.redis.connection.stream.RecordId;
import org.springframework.data.redis.connection.stream.StreamOffset;
import org.springframework.data.redis.connection.stream.StreamReadOptions;
import org.springframework.data.redis.connection.stream.StreamRecords;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * ES 双写失败补偿队列（独立于 AI 评分队列，互不影响）。
 *
 * 为什么需要它：双写是"先写库、再写 ES"，第二步失败（ES 重启、网络抖动）时，
 * 库里是新数据、ES 里是旧数据，搜索就会出现"明明提交了却搜不到"。
 * 这里把失败的那条写进 Redis Stream，后台消费者隔几秒重试，直到成功或进死信。
 *
 * key 结构：
 *   mq:es:sync               —— 待补偿队列（entity=training/result，action=upsert/delete，bizId）
 *   mq:es:sync:dead          —— 死信队列，重试超过上限后转入，人工排查
 *   es:retry:attempt:{msgId} —— 单条消息的重试次数，TTL 1 小时
 *   cg:es                    —— 消费组；未 ACK 的消息留在 PENDING，可被认领重投
 */
@Component
public class SearchRetryQueue {

    private static final Logger log = LoggerFactory.getLogger(SearchRetryQueue.class);
    private static final String ATTEMPT_PREFIX = "es:retry:attempt:";
    private static final String DEAD_SUFFIX = ":dead";

    private final StringRedisTemplate redis;

    @Value("${app.es.retry.stream-key:mq:es:sync}")
    private String streamKey;

    @Value("${app.es.retry.group:cg:es}")
    private String group;

    public SearchRetryQueue(StringRedisTemplate redis) {
        this.redis = redis;
    }

    public String getStreamKey() {
        return streamKey;
    }

    public String getGroup() {
        return group;
    }

    public String getDeadKey() {
        return streamKey + DEAD_SUFFIX;
    }

    /** 投递一条补偿消息；投递本身失败只记日志，绝不影响业务事务 */
    public void publish(String entity, String action, Long bizId, String reason) {
        if (bizId == null) return;
        Map<String, String> payload = new LinkedHashMap<>();
        payload.put("entity", entity);
        payload.put("action", action);
        payload.put("bizId", String.valueOf(bizId));
        if (reason != null) {
            payload.put("reason", reason.length() > 300 ? reason.substring(0, 300) : reason);
        }
        try {
            RecordId id = redis.opsForStream().add(StreamRecords.newRecord().in(streamKey).ofMap(payload));
            log.info("ES 补偿消息已投递 {} {} id={} msg={}", entity, action, bizId, id == null ? "-" : id.getValue());
        } catch (Exception e) {
            log.warn("ES 补偿消息投递失败（Redis 不可用），这条数据只能等全量重建修复：{}", e.getMessage());
        }
    }

    /** 重试到上限仍失败：转死信，附带失败原因 */
    public void deadLetter(Map<String, String> payload, String reason) {
        Map<String, String> copy = new LinkedHashMap<>(payload);
        copy.put("failedReason", reason == null ? "unknown"
                : reason.length() > 500 ? reason.substring(0, 500) : reason);
        try {
            redis.opsForStream().add(StreamRecords.newRecord().in(getDeadKey()).ofMap(copy));
        } catch (Exception e) {
            log.warn("死信写入失败：{}", e.getMessage());
        }
    }

    /** 建消费组；队列还不存在就返回 false，避免刷报错 */
    public boolean ensureGroup() {
        try {
            if (!Boolean.TRUE.equals(redis.hasKey(streamKey))) return false;
            redis.opsForStream().createGroup(streamKey, ReadOffset.from("0-0"), group);
            log.info("ES 补偿队列消费组已创建 stream={} group={}", streamKey, group);
            return true;
        } catch (RuntimeException e) {
            if (causeChainContains(e, "BUSYGROUP")) return true;   // 组已存在属正常
            throw e;
        }
    }

    private static boolean causeChainContains(Throwable e, String keyword) {
        Throwable cur = e;
        while (cur != null) {
            String msg = cur.getMessage();
            if (msg != null && msg.contains(keyword)) return true;
            Throwable next = cur.getCause();
            if (next == cur) break;
            cur = next;
        }
        return false;
    }

    public List<MapRecord<String, Object, Object>> poll(String consumer, int count, Duration block) {
        List<MapRecord<String, Object, Object>> records = redis.opsForStream().read(
                Consumer.from(group, consumer),
                StreamReadOptions.empty().count(count).block(block),
                StreamOffset.create(streamKey, ReadOffset.lastConsumed()));
        return records == null ? List.of() : records;
    }

    public void acknowledge(String recordId) {
        redis.opsForStream().acknowledge(streamKey, group, recordId);
    }

    public long pendingCount() {
        try {
            PendingMessagesSummary s = redis.opsForStream().pending(streamKey, group);
            return s == null ? 0 : s.getTotalPendingMessages();
        } catch (Exception e) {
            return 0;
        }
    }

    /** 认领"超时未确认"的消息：补偿进程重启/崩溃后靠它把消息捞回来 */
    public List<MapRecord<String, Object, Object>> claimStale(Duration minIdle, int limit) {
        List<MapRecord<String, Object, Object>> out = new ArrayList<>();
        try {
            PendingMessages pendings = redis.opsForStream()
                    .pending(streamKey, group, Range.unbounded(), (long) limit);
            if (pendings == null) return out;
            for (PendingMessage pm : pendings) {
                Duration idle = pm.getElapsedTimeSinceLastDelivery();
                if (idle == null || idle.compareTo(minIdle) < 0) continue;
                List<MapRecord<String, Object, Object>> body =
                        redis.opsForStream().range(streamKey, Range.just(pm.getIdAsString()));
                if (body != null && !body.isEmpty()) out.add(body.get(0));
            }
        } catch (Exception e) {
            log.debug("认领超时消息失败：{}", e.getMessage());
        }
        return out;
    }

    /** 重试计数 +1 并返回当前次数 */
    public long incrAttempt(String recordId) {
        String key = ATTEMPT_PREFIX + recordId;
        Long n = redis.opsForValue().increment(key);
        redis.expire(key, Duration.ofHours(1));
        return n == null ? 1 : n;
    }

    public long attemptOf(String recordId) {
        String v = redis.opsForValue().get(ATTEMPT_PREFIX + recordId);
        try {
            return v == null ? 0 : Long.parseLong(v);
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    public void clearAttempt(String recordId) {
        redis.delete(ATTEMPT_PREFIX + recordId);
    }

    public long deadCount() {
        try {
            return Boolean.TRUE.equals(redis.hasKey(getDeadKey()))
                    ? redis.opsForStream().size(getDeadKey()) : 0;
        } catch (Exception e) {
            return 0;
        }
    }
}