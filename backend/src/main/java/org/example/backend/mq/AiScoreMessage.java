package org.example.backend.mq;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import tools.jackson.databind.ObjectMapper;
import org.example.backend.common.BizException;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * AI 初评消息体，是 producer / consumer 之间的契约。
 *
 * Redis Stream 里按字段平铺存，Kafka 里存成一行 JSON，两边共用同一份字段定义，
 * 避免以后加字段时只改了一边。
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public class AiScoreMessage {

    private Long resultId;
    private Long trainingId;
    private Long userId;
    private String username;
    private String fileName;
    private String filePath;

    /** 业务提交时组装：字段值统一按字符串写，和原来 Redis Stream 的格式保持一致 */
    public static Map<String, String> toPayload(Long resultId, Long trainingId, Long userId,
                                                String username, String fileName, String filePath) {
        Map<String, String> payload = new LinkedHashMap<>();
        payload.put("resultId", String.valueOf(resultId));
        payload.put("trainingId", String.valueOf(trainingId));
        payload.put("userId", String.valueOf(userId));
        payload.put("username", username);
        payload.put("fileName", fileName);
        payload.put("filePath", filePath);
        return payload;
    }

    /** Kafka 消费端：JSON -> 对象；格式不对直接抛 BizException（非重试异常，进死信） */
    public static AiScoreMessage parse(String json, ObjectMapper mapper) {
        AiScoreMessage message;
        try {
            message = mapper.readValue(json, AiScoreMessage.class);
        } catch (Exception e) {
            throw new BizException(4002, "消息不是合法的 JSON：" + e.getMessage());
        }
        if (message == null) {
            throw new BizException(4002, "消息体为空");
        }
        return message;
    }

    /** Redis Stream 消费端：Map<Object,Object> -> 对象 */
    public static AiScoreMessage fromMap(Object raw) {
        if (!(raw instanceof Map<?, ?> map)) {
            throw new BizException(4002, "消息体不是字段映射");
        }
        AiScoreMessage message = new AiScoreMessage();
        message.setResultId(toLong(map.get("resultId")));
        message.setTrainingId(toLong(map.get("trainingId")));
        message.setUserId(toLong(map.get("userId")));
        message.setUsername(toText(map.get("username")));
        message.setFileName(toText(map.get("fileName")));
        message.setFilePath(toText(map.get("filePath")));
        return message;
    }

    public String toJson(ObjectMapper mapper) {
        try {
            return mapper.writeValueAsString(this);
        } catch (Exception e) {
            throw new BizException(500, "消息序列化失败：" + e.getMessage());
        }
    }

    /** 关键字段缺失视为脏消息：重试也没用，应直接进死信 */
    public void validate() {
        if (resultId == null || trainingId == null || userId == null) {
            throw new BizException(4002, "消息缺少必要字段");
        }
    }

    private static Long toLong(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof Number number) {
            return number.longValue();
        }
        String text = String.valueOf(value).trim();
        if (text.isEmpty()) {
            return null;
        }
        try {
            return Long.valueOf(text);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static String toText(Object value) {
        return value == null ? null : String.valueOf(value);
    }

    public Long getResultId() {
        return resultId;
    }

    public void setResultId(Long resultId) {
        this.resultId = resultId;
    }

    public Long getTrainingId() {
        return trainingId;
    }

    public void setTrainingId(Long trainingId) {
        this.trainingId = trainingId;
    }

    public Long getUserId() {
        return userId;
    }

    public void setUserId(Long userId) {
        this.userId = userId;
    }

    public String getUsername() {
        return username;
    }

    public void setUsername(String username) {
        this.username = username;
    }

    public String getFileName() {
        return fileName;
    }

    public void setFileName(String fileName) {
        this.fileName = fileName;
    }

    public String getFilePath() {
        return filePath;
    }

    public void setFilePath(String filePath) {
        this.filePath = filePath;
    }
}