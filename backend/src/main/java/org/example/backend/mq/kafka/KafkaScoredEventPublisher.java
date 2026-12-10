package org.example.backend.mq.kafka;

import org.example.backend.mq.ScoredEventPublisher;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

import java.util.Map;
import java.util.concurrent.TimeUnit;

/**
 * Kafka 版已评分事件发布（app.mq.broker=kafka 时生效）。
 * 投递失败只告警，不回滚、不影响 train_result 已保存的评分。
 */
@Component
@ConditionalOnProperty(prefix = "app.mq", name = "broker", havingValue = "kafka")
public class KafkaScoredEventPublisher implements ScoredEventPublisher {

    private static final Logger log = LoggerFactory.getLogger(KafkaScoredEventPublisher.class);

    private final KafkaTemplate<String, String> kafkaTemplate;
    private final ObjectMapper json;

    @Value("${app.mq.kafka.scored-topic:ai-scored-event-topic}")
    private String topic;

    public KafkaScoredEventPublisher(KafkaTemplate<String, String> kafkaTemplate, ObjectMapper json) {
        this.kafkaTemplate = kafkaTemplate;
        this.json = json;
    }

    @Override
    public void publishScored(Map<String, Object> event) {
        String key = String.valueOf(event.get("resultId"));
        try {
            String payload = json.writeValueAsString(event);
            kafkaTemplate.send(topic, key, payload).get(2000, TimeUnit.MILLISECONDS);
            log.info("已评分事件已投递 Kafka resultId={}", key);
        } catch (Exception e) {
            log.warn("已评分事件投递失败（不影响评分结果）: {}", e.toString());
        }
    }
}
