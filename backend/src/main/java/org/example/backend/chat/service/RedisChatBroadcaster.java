package org.example.backend.chat.service;

import tools.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import java.util.Map;

/**
 * 群聊广播发布端：把消息发布到 Redis 频道。
 *
 * 多实例部署时，每个后端实例都订阅同一频道，收到消息后只推送自己本地在线的会话，
 * 这样 A 实例产生的消息也能扩散到连在 B 实例上的用户；单实例下也能正常回环推送。
 */
@Component
public class RedisChatBroadcaster implements ChatBroadcaster {

    private static final Logger log = LoggerFactory.getLogger(RedisChatBroadcaster.class);

    /** 群聊广播频道：所有实例订阅同一频道 */
    public static final String CHANNEL = "chat:broadcast:channel";

    private final StringRedisTemplate redis;
    private final ObjectMapper objectMapper;

    public RedisChatBroadcaster(StringRedisTemplate redis, ObjectMapper objectMapper) {
        this.redis = redis;
        this.objectMapper = objectMapper;
    }

    @Override
    public void broadcast(Long trainingId, Map<String, Object> payload) {
        try {
            String json = objectMapper.writeValueAsString(payload);
            redis.convertAndSend(CHANNEL, json);
        } catch (Exception e) {
            log.error("[WS] 广播消息发布到 Redis 失败 trainingId={}", trainingId, e);
        }
    }
}
