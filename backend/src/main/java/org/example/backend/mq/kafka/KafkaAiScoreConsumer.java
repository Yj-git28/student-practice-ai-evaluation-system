package org.example.backend.mq.kafka;

import org.example.backend.mq.AiScoreMessage;
import org.example.backend.training.service.TrainingResultService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

/**
 * Kafka 版 AI 初评消费者（app.mq.broker=kafka 时生效）。
 *
 * 与 Redis 版 AiScoreConsumer 的差别：
// *   - 不需要定时轮询、不需要消费组初始化、不需要认领超时消息，这些都由 Kafka 消费组机制负责；
 *   - 处理成功即自动提交位点（ack-mode=record）；抛异常交给 DefaultErrorHandler 重试，
 *     重试耗尽后由 DeadLetterPublishingRecoverer 转投 ai-score-topic.DLT。
 *
 * 注意：多实例部署时只要 groupId 相同，同一分区只会被一个实例消费，天然不重复打分。
 */
@Component
@ConditionalOnProperty(prefix = "app.mq", name = "broker", havingValue = "kafka")
public class KafkaAiScoreConsumer {

    private static final Logger log = LoggerFactory.getLogger(KafkaAiScoreConsumer.class);

    private final TrainingResultService results;
    private final ObjectMapper json;

    public KafkaAiScoreConsumer(TrainingResultService results, ObjectMapper json) {
        this.results = results;
        this.json = json;
    }

    @KafkaListener(
            topics = "${app.mq.kafka.topic:ai-score-topic}",
            groupId = "${app.mq.group:cg:ai}",
            concurrency = "${app.mq.kafka.concurrency:1}")
    public void onMessage(String json) {
        AiScoreMessage message = AiScoreMessage.parse(json, this.json);
        message.validate();
        results.applyAiScore(
                message.getResultId(),
                message.getTrainingId(),
                message.getUserId(),
                message.getUsername(),
                message.getFileName(),
                message.getFilePath());
        log.info("AI 初评完成(Kafka) resultId={} userId={}", message.getResultId(), message.getUserId());
    }
}