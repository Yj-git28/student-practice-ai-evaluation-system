package org.example.backend.chat.ws;

import tools.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.connection.Message;
import org.springframework.data.redis.connection.MessageListener;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.util.Map;

/**
 * 订阅 Redis 群聊广播频道：收到其它实例（或本实例）发布的消息后，
 * 推送到本实例本地保存的在线会话集合。
 */
@Component
public class ChatBroadcastSubscriber implements MessageListener {

    private static final Logger log = LoggerFactory.getLogger(ChatBroadcastSubscriber.class);

    private final ChatWebSocketHandler handler;
    private final ObjectMapper objectMapper;

    public ChatBroadcastSubscriber(ChatWebSocketHandler handler, ObjectMapper objectMapper) {
        this.handler = handler;
        this.objectMapper = objectMapper;
    }

    @Override
    @SuppressWarnings("unchecked")
    public void onMessage(Message message, byte[] pattern) {
        try {
            String body = new String(message.getBody(), StandardCharsets.UTF_8);
            Map<String, Object> payload = objectMapper.readValue(body, Map.class);
            Object trainingId = payload.get("trainingId");
            if (trainingId == null) {
                return;
            }
            Long tid = Long.valueOf(String.valueOf(trainingId));
            handler.broadcastLocal(tid, payload);
        } catch (Exception e) {
            log.error("[WS] 处理 Redis 广播消息失败", e);
        }
    }
}
