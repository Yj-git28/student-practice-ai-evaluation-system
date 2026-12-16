package org.example.backend.config;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * 成果文件摘要列的可用性探测（安全验收点③的持久化部分）。
 *
 * 背景：完整性校验需要把文件的 SHA-256 落到 train_result 上，但线上库是共享快照，
 * 不能要求每个开发者手工执行 DDL。这里在启动时做一次幂等升级：
 *   查到 information_schema 里没有 file_sha256 就补一列，有就什么都不做。
 *
 * 失败一律软降级：没有列时上传/下载照常工作，只是不做摘要校验（日志里会明确警告），
 * 避免"因为一个可选安全能力把主流程拖死"。
 */
@Component
public class FileHashColumnSupport {

    private static final Logger log = LoggerFactory.getLogger(FileHashColumnSupport.class);

    private final boolean available;

    public FileHashColumnSupport(JdbcClient jdbc) {
        this.available = detect(jdbc);
    }

    /** 摘要列是否可用 */
    public boolean available() {
        return available;
    }

    private boolean detect(JdbcClient jdbc) {
        try {
            Integer count = jdbc.sql("""
                            SELECT COUNT(1) FROM information_schema.columns
                            WHERE table_schema = DATABASE()
                              AND table_name = 'train_result'
                              AND column_name = 'file_sha256'
                            """)
                    .query(Integer.class)
                    .single();
            if (count != null && count > 0) {
                return true;
            }
            jdbc.sql("""
                            ALTER TABLE train_result
                            ADD COLUMN file_sha256 CHAR(64) NULL COMMENT '成果文件SHA-256，用于上传/下载完整性校验'
                            """)
                    .update();
            log.info("已自动为 train_result 补充 file_sha256 列，成果文件将记录 SHA-256 摘要");
            return true;
        } catch (Exception e) {
            log.warn("train_result.file_sha256 不可用，成果文件摘要将不落库（不影响上传下载）：{}", e.toString());
            return false;
        }
    }
}
