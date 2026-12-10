package org.example.backend.mq;

import java.util.Map;

/**
 * AI 初评任务的投递入口。
 *
 * 业务侧（TrainingResultService）只依赖这个接口，具体走 Redis Stream 还是 Kafka
 * 由 app.mq.broker 决定，两种实现的消费者互斥注册，不会重复打分：
 *   redis —— RedisStreamQueue   + AiScoreConsumer
 *   kafka —— KafkaAiScorePublisher + KafkaAiScoreConsumer
 */
public interface AiScorePublisher {

    /**
     * 投递一条待评分任务。
     *
     * @param payload 消息体，必须包含 resultId / trainingId / userId，其余字段见 {@link AiScoreMessage}
     * @return 消息标识（Redis 为 stream 消息 ID，Kafka 为 topic-partition@offset），仅用于日志排查
     * @throws RuntimeException 投递失败时抛出，调用方会降级为同步算分
     */
    String publish(Map<String, String> payload);
}