package org.example.backend.chat.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;

/**
 * 启动时初始化群聊 seq 游标。
 *
 * 背景：历史消息的 seq 在迁移时用消息主键回填，而 Redis 发号 key 初始为空，
 * 直接 INCR 会从 1 开始，导致新消息序号比旧消息还小、排序回退。
 * 这里把每个群在库里的最大 seq 写入 Redis（仅当 key 不存在时），
 * 之后下一次 INCR 得到 maxSeq + 1，保证同群序号严格递增；
 * 运行中已经在递增的 key 不会被覆盖。
 */
@Component
public class ChatSeqInitRunner implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(ChatSeqInitRunner.class);
    private static final String SEQ_PREFIX = "chat:seq:";

    private final JdbcClient jdbc;
    private final StringRedisTemplate redis;

    public ChatSeqInitRunner(JdbcClient jdbc, StringRedisTemplate redis) {
        this.jdbc = jdbc;
        this.redis = redis;
    }

    @Override
    public void run(ApplicationArguments args) {
        List<Map<String, Object>> rows = jdbc.sql("""
                SELECT training_id AS trainingId, MAX(seq) AS maxSeq
                FROM chat_message
                GROUP BY training_id
                """).query().listOfRows();

        for (Map<String, Object> row : rows) {
            Object tid = row.get("trainingId");
            Object max = row.get("maxSeq");
            if (tid == null || max == null) continue;
            String key = SEQ_PREFIX + tid;
            Boolean absent = redis.opsForValue().setIfAbsent(key, String.valueOf(max));
            if (Boolean.TRUE.equals(absent)) {
                log.info("[WS] 初始化群 {} seq 游标 = {}", tid, max);
            }
        }
    }
}
