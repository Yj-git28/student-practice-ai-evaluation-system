package org.example.backend.schedule.lock;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import java.util.UUID;

/**
 * 基于 Redis 的分布式锁（多实例部署防重复执行）。
 *
 * 实现要点：
 * - SET NX PX 抢锁，value=实例唯一令牌，避免误删别人持有的锁；
 * - 释放锁用 Lua 脚本先比对令牌再删除，保证“谁加的锁谁释放”；
 * - 抢不到锁说明其它实例正在执行，本轮直接跳过。
 */
@Component
public class RedisLockService {

    private static final Logger log = LoggerFactory.getLogger(RedisLockService.class);

    /** 释放锁：仅当 value 与令牌一致时删除 */
    private static final String UNLOCK_LUA =
            "if redis.call('get', KEYS[1]) == ARGV[1] then return redis.call('del', KEYS[1]) else return 0 end";

    private final StringRedisTemplate redis;
    private final org.springframework.data.redis.core.script.RedisScript<Long> unlockScript =
            org.springframework.data.redis.core.script.RedisScript.of(UNLOCK_LUA, Long.class);

    public RedisLockService(StringRedisTemplate redis) {
        this.redis = redis;
    }

    /**
     * 尝试加锁。
     *
     * @param lockKey   锁键
     * @param ttlMillis 锁有效期（毫秒），应略大于任务最长执行时间，防止死锁
     * @return 成功返回解锁令牌；失败返回 null
     */
    public String tryLock(String lockKey, long ttlMillis) {
        String token = UUID.randomUUID().toString() + ":" + Thread.currentThread().getId();
        try {
            Boolean ok = redis.opsForValue()
                    .setIfAbsent(lockKey, token, java.time.Duration.ofMillis(ttlMillis));
            return Boolean.TRUE.equals(ok) ? token : null;
        } catch (Exception e) {
            // Redis 不可用：按 fail-closed 视为未抢到锁，本轮跳过，等下一轮
            log.warn("分布式锁获取异常 key={} : {}", lockKey, e.toString());
            return null;
        }
    }

    /** 释放锁；令牌不一致（锁已过期被别人抢走）时不处理 */
    public void unlock(String lockKey, String token) {
        if (token == null) {
            return;
        }
        try {
            redis.execute(unlockScript, java.util.Collections.singletonList(lockKey), token);
        } catch (Exception e) {
            log.warn("释放分布式锁异常 key={} : {}", lockKey, e.toString());
        }
    }
}
