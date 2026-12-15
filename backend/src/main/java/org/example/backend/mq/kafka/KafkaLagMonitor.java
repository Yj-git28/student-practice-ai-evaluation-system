package org.example.backend.mq.kafka;

import org.apache.kafka.clients.admin.AdminClient;
import org.apache.kafka.clients.admin.AdminClientConfig;
import org.apache.kafka.clients.admin.ListConsumerGroupOffsetsResult;
import org.apache.kafka.clients.admin.ListOffsetsResult;
import org.apache.kafka.clients.admin.OffsetSpec;
import org.apache.kafka.common.TopicPartition;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import jakarta.annotation.PreDestroy;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.TreeMap;
import java.util.concurrent.TimeUnit;

/**
 * Kafka 消费积压（LAG）监控 —— 堆积处理的举证组件。
 *
 * 原理：每个分区的积压量 = 最新位点(endOffset) - 消费组已提交位点(committedOffset)。
 * 定时打印总 LAG 与分区明细，演示时可配合"批量发消息 → LAG 上涨 → 调大并发 → LAG 回落"。
 *
 * 仅在 app.mq.broker=kafka 时启用；broker 不可用只记 debug 日志，不影响主链路。
 */
@Component
@ConditionalOnProperty(prefix = "app.mq", name = "broker", havingValue = "kafka")
public class KafkaLagMonitor {

    private static final Logger log = LoggerFactory.getLogger(KafkaLagMonitor.class);

    @Value("${spring.kafka.bootstrap-servers:127.0.0.1:9092}")
    private String bootstrapServers;

    @Value("${app.mq.group:cg:ai}")
    private String groupId;

    @Value("${app.mq.kafka.topic:ai-score-topic}")
    private String topic;

    /** 分区数：与 KafkaMqConfig 建 topic 时一致，用于构造分区集合 */
    @Value("${app.mq.kafka.partitions:3}")
    private int partitions;

    private volatile AdminClient admin;

    private AdminClient admin() {
        if (admin == null) {
            synchronized (this) {
                if (admin == null) {
                    Properties props = new Properties();
                    props.put(AdminClientConfig.BOOTSTRAP_SERVERS_CONFIG, bootstrapServers);
                    props.put(AdminClientConfig.REQUEST_TIMEOUT_MS_CONFIG, 4000);
                    admin = AdminClient.create(props);
                }
            }
        }
        return admin;
    }

    @Scheduled(fixedDelayString = "${app.mq.kafka.lag-interval-ms:15000}", initialDelay = 8000)
    public void reportLag() {
        try {
            AdminClient client = admin();
            // 1. 构造 topic 的分区集合（与建 topic 时的分区数保持一致）
            Map<Integer, TopicPartition> parts = new TreeMap<>();
            java.util.Map<TopicPartition, OffsetSpec> latestSpecs = new java.util.HashMap<>();
            for (int p = 0; p < partitions; p++) {
                TopicPartition tp = new TopicPartition(topic, p);
                parts.put(p, tp);
                latestSpecs.put(tp, OffsetSpec.latest());
            }

            // 2. 每个分区的最新位点（ListOffsetsResultInfo.offset() 才是 long）
            Map<TopicPartition, ListOffsetsResult.ListOffsetsResultInfo> endResult =
                    client.listOffsets(latestSpecs).all().get(5, TimeUnit.SECONDS);
            Map<TopicPartition, Long> endOffsets = new java.util.HashMap<>();
            endResult.forEach((tp, info) -> endOffsets.put(tp, info.offset()));

            // 3. 消费组已提交位点
            ListConsumerGroupOffsetsResult offsetsResult = client.listConsumerGroupOffsets(groupId);
            Map<TopicPartition, org.apache.kafka.clients.consumer.OffsetAndMetadata> committed =
                    offsetsResult.partitionsToOffsetAndMetadata().get(5, TimeUnit.SECONDS);

            long totalLag = 0;
            StringBuilder detail = new StringBuilder();
            for (Map.Entry<Integer, TopicPartition> entry : parts.entrySet()) {
                TopicPartition tp = entry.getValue();
                long end = endOffsets.getOrDefault(tp, 0L);
                var meta = committed.get(tp);
                long current = meta == null ? 0L : meta.offset();
                long lag = Math.max(0L, end - current);
                totalLag += lag;
                detail.append("p").append(entry.getKey())
                        .append("(end=").append(end)
                        .append(",cur=").append(current)
                        .append(",lag=").append(lag).append(") ");
            }
            log.info("Kafka 消费积压 LAG topic={} group={} totalLag={} detail={}",
                    topic, groupId, totalLag, detail.toString().trim());
        } catch (Exception e) {
            log.debug("Kafka LAG 监控查询失败：{}", e.toString());
        }
    }

    @PreDestroy
    public void close() {
        if (admin != null) {
            admin.close();
        }
    }
}
