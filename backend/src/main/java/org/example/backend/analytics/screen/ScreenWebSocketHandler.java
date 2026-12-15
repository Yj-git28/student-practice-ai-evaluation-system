package org.example.backend.analytics.screen;

import org.example.backend.analytics.ScreenService;
import org.example.backend.security.LoginUser;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.handler.TextWebSocketHandler;
import tools.jackson.databind.ObjectMapper;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 大屏推送处理器。
 *
 * 协议（全部是 JSON 文本帧）：
 *   客户端 -> 服务端：{"type":"ping"}     心跳，8 秒一次
 *   服务端 -> 客户端：{"type":"pong","ts":毫秒}
 *   服务端 -> 客户端：{"type":"snapshot","data":{...}}  每 5 秒一帧
 *   客户端 -> 服务端：{"type":"refresh"}  手动刷新
 *
 * 为什么要有 pong：浏览器只知道 TCP 断没断，不知道"服务端还活着但数据卡住"。
 * 前端 8 秒发一次 ping，5 秒内收不到 pong 就标红降级——这是"断流静默定格"的解药。
 */
@Component
public class ScreenWebSocketHandler extends TextWebSocketHandler {

    private static final Logger log = LoggerFactory.getLogger(ScreenWebSocketHandler.class);
    private static final String ATTR_USER = "loginUser";

    private final ScreenService screenService;
    private final ObjectMapper json;

    /** sessionId -> session（大屏通常只有 1~3 个连接，用 Map 足够） */
    private final Map<String, WebSocketSession> sessions = new ConcurrentHashMap<>();

    public ScreenWebSocketHandler(ScreenService screenService, ObjectMapper json) {
        this.screenService = screenService;
        this.json = json;
    }

    @Override
    public void afterConnectionEstablished(WebSocketSession session) {
        LoginUser user = userOf(session);
        if (user == null) {
            closeQuietly(session);
            return;
        }
        sessions.put(session.getId(), session);
        log.info("[screen-ws] 连接建立 user={} role={} session={}",
                user.getUserId(), user.getRoleCode(), session.getId());
        // 一连上立刻推一帧，避免首屏等 5 秒
        pushTo(session);
    }

    @Override
    protected void handleTextMessage(WebSocketSession session, TextMessage message) {
        Map<String, Object> body;
        try {
            body = json.readValue(message.getPayload(), Map.class);
        } catch (Exception e) {
            return;
        }
        String type = body.get("type") == null ? "" : String.valueOf(body.get("type"));

        if ("ping".equals(type)) {
            Map<String, Object> pong = new LinkedHashMap<>();
            pong.put("type", "pong");
            pong.put("ts", System.currentTimeMillis());
            send(session, pong);
        } else if ("refresh".equals(type)) {
            pushTo(session);
        }
    }

    @Override
    public void afterConnectionClosed(WebSocketSession session, CloseStatus status) {
        sessions.remove(session.getId());
        log.info("[screen-ws] 连接关闭 session={} status={}", session.getId(), status);
    }

    @Override
    public void handleTransportError(WebSocketSession session, Throwable exception) {
        sessions.remove(session.getId());
        closeQuietly(session);
    }

    /** 定时任务调用：给所有在线大屏各推一份（每个用户的数据范围不同，所以要逐会话算） */
    public void broadcast() {
        if (sessions.isEmpty()) return;
        for (WebSocketSession session : sessions.values()) {
            pushTo(session);
        }
    }

    public int onlineCount() {
        return sessions.size();
    }

    private void pushTo(WebSocketSession session) {
        LoginUser user = userOf(session);
        if (user == null) return;
        Object roleAttr = session.getAttributes().get("screenRole");
        String role = roleAttr == null ? null : String.valueOf(roleAttr);
        try {
            Map<String, Object> frame = new LinkedHashMap<>();
            frame.put("type", "snapshot");
            frame.put("ts", System.currentTimeMillis());
            frame.put("data", screenService.overview(user, role));
            send(session, frame);
        } catch (Exception e) {
            log.debug("[screen-ws] 推送失败 session={}：{}", session.getId(), e.getMessage());
            closeQuietly(session);
            sessions.remove(session.getId());
        }
    }

    private void send(WebSocketSession session, Map<String, Object> frame) {
        if (!session.isOpen()) return;
        try {
            String payload = json.writeValueAsString(frame);
            // WebSocketSession 不是线程安全的：推送线程和心跳线程可能同时写
            synchronized (session) {
                if (session.isOpen()) session.sendMessage(new TextMessage(payload));
            }
        } catch (Exception e) {
            log.debug("[screen-ws] 发送失败 session={}：{}", session.getId(), e.getMessage());
        }
    }

    private LoginUser userOf(WebSocketSession session) {
        Object u = session.getAttributes().get(ATTR_USER);
        return u instanceof LoginUser lu ? lu : null;
    }

    private void closeQuietly(WebSocketSession session) {
        try {
            if (session.isOpen()) session.close(CloseStatus.NORMAL);
        } catch (Exception ignored) {
            // 关不上就算了，容器会回收
        }
    }
}
