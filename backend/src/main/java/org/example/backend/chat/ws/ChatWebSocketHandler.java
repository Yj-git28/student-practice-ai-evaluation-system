package org.example.backend.chat.ws;

import tools.jackson.databind.ObjectMapper;
import org.example.backend.chat.service.ChatOnlineService;
import org.example.backend.chat.service.ChatService;
import org.example.backend.common.BizException;
import org.example.backend.security.LoginUser;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.handler.TextWebSocketHandler;

import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

@Component
public class ChatWebSocketHandler extends TextWebSocketHandler {

    private static final Logger log = LoggerFactory.getLogger(ChatWebSocketHandler.class);
    private static final String ATTR_USER = "loginUser";
    private static final String ATTR_ROOM = "trainingId";

    private final ChatService chatService;
    private final ChatOnlineService onlineService;
    private final ObjectMapper objectMapper;

    /** trainingId -> 该群在线会话集合（本实例本地连接，负责实际推送；在线状态口径见 ChatOnlineService） */
    private final Map<Long, Set<WebSocketSession>> rooms = new ConcurrentHashMap<>();

    public ChatWebSocketHandler(ChatService chatService, ChatOnlineService onlineService,
                                ObjectMapper objectMapper) {
        this.chatService = chatService;
        this.onlineService = onlineService;
        this.objectMapper = objectMapper;
    }

    @Override
    public void afterConnectionEstablished(WebSocketSession session) {
        LoginUser user = (LoginUser) session.getAttributes().get(ATTR_USER);
        log.info("[WS] 连接建立 userId={} session={}", user == null ? null : user.getUserId(), session.getId());
    }

    @Override
    protected void handleTextMessage(WebSocketSession session, TextMessage message) {
        LoginUser user = (LoginUser) session.getAttributes().get(ATTR_USER);
        if (user == null) {
            sendError(session, "未登录");
            return;
        }
        Map<String, Object> body;
        try {
            body = objectMapper.readValue(message.getPayload(), Map.class);
        } catch (Exception e) {
            sendError(session, "消息格式错误");
            return;
        }

        String type = body.get("type") == null ? "" : String.valueOf(body.get("type"));
        Long trainingId = body.get("trainingId") == null ? null : Long.valueOf(String.valueOf(body.get("trainingId")));
        String clientId = body.get("clientId") == null ? null : String.valueOf(body.get("clientId"));
        String device = body.get("device") == null ? null : String.valueOf(body.get("device"));

        try {
            if ("ping".equals(type)) {
                // 心跳：收到 ping 立即回 pong，并续期在线状态 TTL，前端据此判断连接是否存活
                sendJson(session, Map.of("type", "pong"));
                if (session.getAttributes().get(ATTR_ROOM) instanceof Long roomId) {
                    onlineService.renew(roomId);
                }
                return;
            } else if ("join".equals(type)) {
                chatService.canAccess(user, trainingId);
                bindRoom(session, trainingId);
                // 登记到 Redis 在线状态表（集中存储，多实例口径一致）
                onlineService.register(user.getUserId(), session.getId(), trainingId, device);
                sendJson(session, Map.of("type", "join-ack", "trainingId", trainingId));
            } else if ("message".equals(type)) {
                // 兜底：join 丢失时，发消息即补绑定到该群，确保发言者能收到广播回推
                bindRoom(session, trainingId);
                String content = body.get("content") == null ? null : String.valueOf(body.get("content"));
                Map<String, Object> payload = chatService.send(user, trainingId, content, clientId);

                // 给发送方回 ACK：携带 clientId/messageId/seq，前端据此把“发送中”置为“已发送”；
                // 重复提交命中已落库消息时 duplicated=true，前端同样视为成功、不再重发
                Map<String, Object> ack = new LinkedHashMap<>();
                ack.put("type", "ack");
                ack.put("clientId", clientId);
                ack.put("messageId", payload.get("messageId"));
                ack.put("seq", payload.get("seq"));
                ack.put("trainingId", trainingId);
                ack.put("duplicated", Boolean.TRUE.equals(payload.get("duplicated")));
                sendJson(session, ack);
                log.debug("[WS] 消息已发送 trainingId={} sender={}", trainingId, user.getUserId());
            } else {
                sendError(session, "未知消息类型");
            }
        } catch (BizException e) {
            sendError(session, e.getMessage());
        } catch (Exception e) {
            log.error("[WS] 处理消息异常", e);
            sendError(session, "服务端处理失败");
        }
    }

    @Override
    public void afterConnectionClosed(WebSocketSession session, CloseStatus status) {
        Object room = session.getAttributes().get(ATTR_ROOM);
        LoginUser user = (LoginUser) session.getAttributes().get(ATTR_USER);
        if (room instanceof Long trainingId) {
            Set<WebSocketSession> set = rooms.get(trainingId);
            if (set != null) {
                set.remove(session);
                if (set.isEmpty()) rooms.remove(trainingId);
            }
            // 从 Redis 在线状态表注销：只删自己的记录，避免误删同账号其它设备
            onlineService.unregister(user == null ? null : user.getUserId(), session.getId(), trainingId);
        }
        log.info("[WS] 连接关闭 userId={} session={}", user == null ? null : user.getUserId(), session.getId());
    }

    /** 向本实例上指定群的所有在线会话推送；跨实例消息由 Redis 订阅回调触发本方法 */
    public void broadcastLocal(Long trainingId, Map<String, Object> payload) {
        Set<WebSocketSession> set = rooms.get(trainingId);
        if (set == null || set.isEmpty()) return;
        Map<String, Object> frame = new ConcurrentHashMap<>(payload);
        frame.put("type", "message");
        for (WebSocketSession session : set) {
            if (session.isOpen()) {
                sendJson(session, frame);
            }
        }
    }

    private void bindRoom(WebSocketSession session, Long trainingId) {
        Object old = session.getAttributes().get(ATTR_ROOM);
        if (old instanceof Long oldRoom && !oldRoom.equals(trainingId)) {
            Set<WebSocketSession> oldSet = rooms.get(oldRoom);
            if (oldSet != null) oldSet.remove(session);
        }
        session.getAttributes().put(ATTR_ROOM, trainingId);
        rooms.computeIfAbsent(trainingId, k -> ConcurrentHashMap.newKeySet()).add(session);
    }

    private void sendJson(WebSocketSession session, Map<String, Object> payload) {
        if (!session.isOpen()) return;
        try {
            String json = objectMapper.writeValueAsString(payload);
            synchronized (session) {
                session.sendMessage(new TextMessage(json));
            }
        } catch (IOException e) {
            log.error("[WS] 推送消息失败 session={}", session.getId(), e);
        }
    }

    private void sendError(WebSocketSession session, String msg) {
        sendJson(session, Map.of("type", "error", "msg", msg));
    }
}
