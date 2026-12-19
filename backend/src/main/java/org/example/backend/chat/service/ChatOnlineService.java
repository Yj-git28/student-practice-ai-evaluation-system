package org.example.backend.chat.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import java.net.InetAddress;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 群聊在线状态表（P13）。
 *
 * 现状对照：早期把在线连接存在后端进程内存 Map 里，单机能跑，一旦多实例部署就查不到对方网关上的连接。
 * 这里把“用户在哪个实例/哪台设备”集中存到 Redis：
 * - 连接建立并加入群时注册，心跳时续期 TTL；
 * - 进程被杀没来得及注销，TTL 到期自动清除，不会残留僵尸在线；
 * - 断开时先比对会话标识，只删自己的记录，避免误删同一账号其它设备的在线状态；
 * - 在线人数/在线列表直接从 Redis 查，多实例口径一致。
 *
 * 存储结构：
 *   chat:online:users:<trainingId>  Hash  field=userId  value=sessionId|device
 *   整个 Hash 键带 TTL 90s，每次心跳续期。
 */
@Service
public class ChatOnlineService {

    private static final Logger log = LoggerFactory.getLogger(ChatOnlineService.class);

    /** 在线状态过期时间（秒）：略大于心跳间隔，超时未续期即判定离线 */
    private static final long ONLINE_TTL_SECONDS = 90;
    private static final String KEY_PREFIX = "chat:online:users:";

    private final StringRedisTemplate redis;

    /** 当前实例网关标识：多实例部署时用于区分连接挂在哪台机器上 */
    private final String gatewayId;

    public ChatOnlineService(StringRedisTemplate redis) {
        this.redis = redis;
        this.gatewayId = resolveGatewayId();
    }

    /** 连接加入群：登记在线状态，并刷新 TTL */
    public void register(Long userId, String sessionId, Long trainingId, String device) {
        if (userId == null || trainingId == null || sessionId == null) return;
        String key = key(trainingId);
        String value = sessionId + "|" + (device == null || device.isBlank() ? "web" : device);
        redis.opsForHash().put(key, String.valueOf(userId), value);
        redis.expire(key, java.time.Duration.ofSeconds(ONLINE_TTL_SECONDS));
        log.debug("[WS] 在线登记 userId={} room={} gateway={}", userId, trainingId, gatewayId);
    }

    /** 心跳续期：只刷新 TTL，不改动在线成员 */
    public void renew(Long trainingId) {
        if (trainingId == null) return;
        redis.expire(key(trainingId), java.time.Duration.ofSeconds(ONLINE_TTL_SECONDS));
    }

    /**
     * 连接断开：先比对 value 里的会话标识，一致才删除自己，防止误删多端记录。
     */
    public void unregister(Long userId, String sessionId, Long trainingId) {
        if (userId == null || trainingId == null || sessionId == null) return;
        String key = key(trainingId);
        Object raw = redis.opsForHash().get(key, String.valueOf(userId));
        if (raw == null) return;
        String value = String.valueOf(raw);
        String ownerSession = value.contains("|") ? value.substring(0, value.indexOf('|')) : value;
        if (sessionId.equals(ownerSession)) {
            redis.opsForHash().delete(key, String.valueOf(userId));
        }
    }

    /** 在线用户 ID 列表（多实例口径一致） */
    public List<Long> onlineUserIds(Long trainingId) {
        Map<Object, Object> entries = redis.opsForHash().entries(key(trainingId));
        List<Long> ids = new ArrayList<>();
        for (Object field : entries.keySet()) {
            try {
                ids.add(Long.valueOf(String.valueOf(field)));
            } catch (NumberFormatException ignore) {
                // 跳过非数字字段
            }
        }
        return ids;
    }

    /** 在线人数 */
    public long onlineCount(Long trainingId) {
        Long size = redis.opsForHash().size(key(trainingId));
        return size == null ? 0 : size;
    }

    public String gatewayId() {
        return gatewayId;
    }

    private String key(Long trainingId) {
        return KEY_PREFIX + trainingId;
    }

    private static String resolveGatewayId() {
        String host;
        try {
            host = InetAddress.getLocalHost().getHostName();
        } catch (Exception e) {
            host = "gw";
        }
        return host + "-" + Integer.toHexString((int) (Math.random() * 0xffff));
    }
}
