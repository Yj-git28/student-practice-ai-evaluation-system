package org.example.backend.mq;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import java.time.Duration;

/**
 * AI 评分幂等去重器（消息重复治理）。
 *
 * 场景：同一条 resultId 的消息可能因为下面两种原因被处理两次——
 *   1. Kafka 投递超时触发降级同步算分，但消息其实已经进了 broker；
 *   2. 消费端重试 / 重放 / 消费者重启后重复位点。
 * 业务侧 applyAiScore 是"按 resultId 更新分数"，本身天然幂等，
 * 但为了让"去重"这件事可观测、可举证，这里显式加一道 Redis SETNX 门槛：
 *   - tryAcquire 成功 = 首次处理，正常算分；
 *   - tryAcquire 失败 = 重复消息，直接跳过并打日志"重复消息已跳过"。
 *
 * 关键：处理失败时必须调用 release 回滚占位 key，否则 retries 会被误判为重复而丢单。
 * Redis 不可用时降级为"不去重"（返回 true），由业务幂等兜底，保证可用性优先。
 */
@Component
public class AiScoreDeduplicator {

    private static final Logger log = LoggerFactory.getLogger(AiScoreDeduplicator.class);
    private static final String PREFIX = "mq:ai:done:";

    private final StringRedisTemplate redis;

    @Value("${app.mq.dedup.enabled:true}")
    private boolean enabled;

    /** 去重窗口：默认 24 小时，覆盖重试与重放周期 */
    @Value("${app.mq.dedup.ttl-seconds:86400}")
    private long ttlSeconds;

    public AiScoreDeduplicator(StringRedisTemplate redis) {
        this.redis = redis;
    }

    /** true=首次处理；false=重复消息，应跳过 */
    public boolean tryAcquire(Long resultId) {
        if (!enabled || resultId == null) {
            return true;
        }
        String key = PREFIX + resultId;
        try {
            Boolean first = redis.opsForValue()
                    .setIfAbsent(key, "1", Duration.ofSeconds(ttlSeconds));
            boolean acquired = Boolean.TRUE.equals(first);
            if (!acquired) {
                log.info("重复消息已跳过(幂等去重) resultId={} key={}", resultId, key);
            }
            return acquired;
        } catch (Exception e) {
            log.warn("去重检查失败，降级为不去重 resultId={} : {}", resultId, e.toString());
            return true;
        }
    }

    /** 处理失败时回滚占位，允许消息重试重新处理 */
    public void release(Long resultId) {
        if (!enabled || resultId == null) {
            return;
        }
        try {
            redis.delete(PREFIX + resultId);
        } catch (Exception e) {
            log.warn("去重占位释放失败 resultId={} : {}", resultId, e.toString());
        }
    }
}
