package org.example.backend.mq;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.util.Map;

/**
 * 默认空实现：不使用 Kafka 结果流时注册，保证业务层永远能注入 {@link ScoredEventPublisher}。
 */
@Component
@ConditionalOnProperty(prefix = "app.mq", name = "broker", havingValue = "redis", matchIfMissing = true)
public class NoopScoredEventPublisher implements ScoredEventPublisher {

    @Override
    public void publishScored(Map<String, Object> event) {
        // 什么都不做
    }
}
