package org.example.backend.search;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import java.time.Duration;

/**
 * 接口限流：Redis 固定窗口计数，防止有人写脚本狂刷搜索把 ES 打满。
 *
 * 为什么用 Redis 不用 Guava RateLimiter：项目本来就是多实例部署，
 * 计数放本机内存的话，3 个实例就等于额度 ×3；放 Redis 全组共享一个计数器。
 *
 * key：rate:search:{scene}:{userId}，60 秒后自动过期（第一次计数时顺手设 TTL）。
 * 降级：Redis 挂了直接放行（fail-open）——限流是保护措施，不能因为它自己变成故障点。
 */
@Service
public class RateLimitService {

    private static final Logger log = LoggerFactory.getLogger(RateLimitService.class);

    private final StringRedisTemplate redis;

    @Value("${app.search.rate-limit.enabled:true}")
    private boolean enabled;

    @Value("${app.search.rate-limit.search-per-minute:60}")
    private int searchPerMinute;

    @Value("${app.search.rate-limit.suggest-per-minute:240}")
    private int suggestPerMinute;

    public RateLimitService(StringRedisTemplate redis) {
        this.redis = redis;
    }

    public int searchLimit() {
        return searchPerMinute;
    }

    public int suggestLimit() {
        return suggestPerMinute;
    }

    /** 搜索接口限流：超过阈值抛异常，由 GlobalExceptionHandler 转成 HTTP 429 */
    public void checkSearch(Long userId) {
        if (!allow("search", userId, searchPerMinute)) {
            throw new SearchRateLimitException("搜索太频繁了，每分钟最多 " + searchPerMinute
                    + " 次，请稍后再试");
        }
    }

    public void checkSuggest(Long userId) {
        if (!allow("suggest", userId, suggestPerMinute)) {
            throw new SearchRateLimitException("输入太快了，请放慢一点");
        }
    }

    private boolean allow(String scene, Long userId, int limit) {
        if (!enabled) return true;
        String key = "rate:search:" + scene + ":" + (userId == null ? "anon" : userId);
        try {
            Long n = redis.opsForValue().increment(key);
            if (n != null && n == 1L) {
                redis.expire(key, Duration.ofMinutes(1));   // 只在第一次计数时设过期，省一次往返
            }
            return n == null || n <= limit;
        } catch (Exception e) {
            log.debug("限流计数失败，按放行处理：{}", e.getMessage());
            return true;
        }
    }
}