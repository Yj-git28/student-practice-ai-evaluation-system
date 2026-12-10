package org.example.flink.function;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.apache.flink.api.common.functions.MapFunction;
import org.example.flink.model.ScoredEvent;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 清洗 + 解析：Kafka 里的 JSON 字符串转成 ScoredEvent。
 * 解析失败的脏消息返回 null，再由下游 filter 丢弃，不阻断整条流。
 */
public class EventParseFunction implements MapFunction<String, ScoredEvent> {

    private static final Logger log = LoggerFactory.getLogger(EventParseFunction.class);
    private static final ObjectMapper JSON = new ObjectMapper();

    @Override
    public ScoredEvent map(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            ScoredEvent event = JSON.readValue(value, ScoredEvent.class);
            if (event.getTrainingId() == null || event.getAiScore() == null) {
                log.warn("事件缺少 trainingId/aiScore，丢弃: {}", value);
                return null;
            }
            return event;
        } catch (Exception e) {
            log.warn("事件 JSON 解析失败，丢弃: {} : {}", value, e.toString());
            return null;
        }
    }
}
