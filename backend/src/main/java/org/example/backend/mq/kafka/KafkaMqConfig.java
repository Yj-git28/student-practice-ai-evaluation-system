package org.example.backend.mq.kafka;

import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.common.TopicPartition;
import org.example.backend.common.BizException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.annotation.EnableKafka;
import org.springframework.kafka.config.TopicBuilder;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.listener.DeadLetterPublishingRecoverer;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.util.backoff.FixedBackOff;

/**
 * Kafka 相关 Bean 装配，仅在 app.mq.broker=kafka 时生效。
 *
 * 三件事：
 *   1. 启动时自动建主 topic 与死信 topic（不用手动执行 kafka-topics.sh）；
 *   2. 打开 @KafkaListener（@EnableKafka）；
 *   3. 配置消费失败重试 + 死信转发，替代 Redis 版"未 ACK 靠认领重投"的机制。
 */
@Configuration
@EnableKafka
@ConditionalOnProperty(prefix = "app.mq", name = "broker", havingValue = "kafka")
public class KafkaMqConfig {

    private static final Logger log = LoggerFactory.getLogger(KafkaMqConfig.class);

    @Value("${app.mq.kafka.topic:ai-score-topic}")
    private String topic;

    @Value("${app.mq.kafka.dead-letter-topic:ai-score-topic.DLT}")
    private String deadLetterTopic;

    /** 评分完成结果流：Flink 实时统计的数据源 */
    @Value("${app.mq.kafka.scored-topic:ai-scored-event-topic}")
    private String scoredTopic;

    @Value("${app.mq.kafka.partitions:3}")
    private int partitions;

    /** 单机开发只能是 1；集群环境用 MQ_KAFKA_REPLICAS 调大，不能超过 broker 数量 */
    @Value("${app.mq.kafka.replicas:1}")
    private short replicas;

    /** 总尝试次数（含首次），与 Redis 版 app.mq.max-attempts 同义 */
    @Value("${app.mq.max-attempts:3}")
    private int maxAttempts;

    @Bean
    public org.apache.kafka.clients.admin.NewTopic aiScoreTopic() {
        return TopicBuilder.name(topic).partitions(partitions).replicas(replicas).build();
    }

    @Bean
    public org.apache.kafka.clients.admin.NewTopic aiScoreDeadLetterTopic() {
        return TopicBuilder.name(deadLetterTopic).partitions(partitions).replicas(replicas).build();
    }

    @Bean
    public org.apache.kafka.clients.admin.NewTopic scoredEventTopic() {
        return TopicBuilder.name(scoredTopic).partitions(partitions).replicas(replicas).build();
    }

    /**
     * 消费异常处理：
     *   可重试异常（数据库抖动、Redis 超时等）→ 退避 2s 后重投，累计 maxAttempts 次；
     *   不可重试异常（脏消息、缺字段的 BizException）→ 直接进死信，不做无谓重试；
     *   重试耗尽 → 转投 死信 topic，原消息位点提交，避免整个分区卡死。
     */
    @Bean
    public DefaultErrorHandler kafkaErrorHandler(KafkaTemplate<String, String> kafkaTemplate) {
        DeadLetterPublishingRecoverer recoverer = new DeadLetterPublishingRecoverer(kafkaTemplate,
                (ConsumerRecord<?, ?> record, Exception ex) ->
                        new TopicPartition(deadLetterTopic, record.partition() % Math.max(1, partitions)));
        recoverer.setFailIfSendResultIsError(true);

        long interval = 2000L;
        FixedBackOff backOff = new FixedBackOff(interval, Math.max(0, maxAttempts - 1L));
        DefaultErrorHandler handler = new DefaultErrorHandler(recoverer, backOff);
        handler.addNotRetryableExceptions(BizException.class, IllegalArgumentException.class);
        handler.setRetryListeners((record, ex, deliveryAttempt) ->
                log.warn("AI 初评消费失败 第 {} 次 topic={} partition={} offset={} : {}",
                        deliveryAttempt, record.topic(), record.partition(), record.offset(), ex.toString()));
        return handler;
    }
}