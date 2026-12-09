package org.example.backend.mq;

import java.util.Map;

/**
 * “已评分事件”发布入口。
 *
 * 后端完成 AI 初评并回写 train_result 后，把结果发到 Kafka，供 Flink 实时统计消费。
 * 与 {@link AiScorePublisher} 区分：后者是“待评分任务”队列，前者是“评分完成”的结果流。
 */
public interface ScoredEventPublisher {

    /**
     * 发布一条已评分事件。实现失败只打告警，不能反过来影响主评分链路。
     */
    void publishScored(Map<String, Object> event);
}
