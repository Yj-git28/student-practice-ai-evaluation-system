package org.example.backend.mq.kafka;

import org.example.backend.mq.AiScoreMessage;
import org.example.backend.mq.AiScorePublisher;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.support.SendResult;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

import java.util.Map;
import java.util.concurrent.TimeUnit;

/**
 * Kafka 版投递入口（app.mq.broker=kafka 时生效）。
 *
 * 关键点：
 *   - key 用 resultId，同一份提交永远落在同一分区，保证该记录的处理顺序；
 *   - send 后用 get(timeout) 同步等 broker 确认（acks=all）。教学场景吞吐不大，
 *     换来的是"投递失败能立刻感知并降级同步算分"，不会出现记录永远停在没分数的状态；
 *   - value 是 JSON 字符串，kafka-console-consumer 能直接看懂，方便答辩演示。
 */
@Component
@ConditionalOnProperty(prefix = "app.mq", name = "broker", havingValue = "kafka")
public class KafkaAiScorePublisher implements AiScorePublisher {

    private static final Logger log = LoggerFactory.getLogger(KafkaAiScorePublisher.class);

    private final KafkaTemplate<String, String> kafkaTemplate;
    private final ObjectMapper json;

    @Value("${app.mq.kafka.topic:ai-score-topic}")
    private String topic;

    @Value("${app.mq.kafka.send-timeout-ms:3000}")
    private long sendTimeoutMs;

    public KafkaAiScorePublisher(KafkaTemplate<String, String> kafkaTemplate, ObjectMapper json) {
        this.kafkaTemplate = kafkaTemplate;
        this.json = json;
    }

    @Override
    public String publish(Map<String, String> payload) {
        String jsonMessage;
        try {
            jsonMessage = json.writeValueAsString(payload);
        } catch (Exception e) {
            throw new IllegalStateException("消息序列化失败：" + e.getMessage(), e);
        }
        String key = payload.get("resultId");
        try {
            SendResult<String, String> result = kafkaTemplate
                    .send(topic, key, jsonMessage)
                    .get(sendTimeoutMs, TimeUnit.MILLISECONDS);
            String messageId = result.getRecordMetadata().topic() + "-"
                    + result.getRecordMetadata().partition() + "@"
                    + result.getRecordMetadata().offset();
            log.info("AI 初评消息已投递 Kafka key={} id={}", key, messageId);
            return messageId;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("投递被中断", e);
        } catch (Exception e) {
            throw new IllegalStateException("Kafka 投递失败：" + e.getMessage(), e);
        }
    }
}