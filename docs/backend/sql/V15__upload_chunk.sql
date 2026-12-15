-- ============================================================
-- V15 文件分片上传（断点续传 + 秒传去重 + 分片校验重组）
-- 适用库：training_eval（MySQL 8）
-- 说明：幂等可重复执行。
--   1. upload_task  上传任务主表：整文件 MD5 作为秒传/去重键，记录断点状态与最终落盘路径
--   2. upload_chunk 分片明细表：每片序号、分片 MD5、临时落盘路径，用于断点跳过与乱序重组
-- 存储位置约定：
--   - 分片临时目录：uploads/chunks/{uploadId}/{chunkIndex}
--   - 合并后文件：  uploads/yyyyMM/{uuid}.{suffix}
-- ============================================================

-- ---------- 1. 上传任务主表（断点信息 + 秒传去重） ----------
CREATE TABLE IF NOT EXISTS upload_task (
    id          BIGINT(20)   NOT NULL AUTO_INCREMENT COMMENT '主键',
    upload_id   VARCHAR(64)  NOT NULL COMMENT '上传会话号（UUID，业务主键）',
    file_md5    VARCHAR(64)  NOT NULL COMMENT '整文件 MD5，秒传/去重键',
    file_name   VARCHAR(256) NOT NULL COMMENT '原始文件名',
    file_suffix VARCHAR(32)  NOT NULL COMMENT '后缀（小写，不含点）',
    file_size   BIGINT(20)   NOT NULL COMMENT '整文件字节数',
    chunk_size  INT(11)      NOT NULL COMMENT '分片大小（字节）',
    chunk_count  INT(11)      NOT NULL COMMENT '分片总数',
    status      VARCHAR(16)  NOT NULL DEFAULT 'UPLOADING' COMMENT 'UPLOADING=传片中 COMPLETED=已完成 FAILED=校验失败',
    training_id BIGINT(20)   NOT NULL COMMENT '所属实训',
    student_id  BIGINT(20)   NOT NULL COMMENT '提交学生',
    stored_path VARCHAR(512) NULL COMMENT '合并后落盘相对路径',
    result_id   BIGINT(20)   NULL COMMENT '关联 train_result.result_id',
    create_time DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    update_time DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    PRIMARY KEY (id),
    UNIQUE KEY uk_upload_id (upload_id),
    KEY idx_md5_student (file_md5, student_id),
    KEY idx_student_training (student_id, training_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='分片上传任务主表';

-- ---------- 2. 分片明细表（断点续传 + 乱序重组依据） ----------
CREATE TABLE IF NOT EXISTS upload_chunk (
    id          BIGINT(20)   NOT NULL AUTO_INCREMENT COMMENT '主键',
    upload_id   VARCHAR(64)  NOT NULL COMMENT '上传会话号',
    chunk_index INT(11)      NOT NULL COMMENT '分片序号（从 0 开始）',
    chunk_md5   VARCHAR(64)  NOT NULL COMMENT '分片 MD5（损坏校验依据）',
    chunk_size  INT(11)      NOT NULL COMMENT '分片字节数',
    status      VARCHAR(16)  NOT NULL DEFAULT 'UPLOADED' COMMENT 'UPLOADED=已上传校验通过 FAILED=校验失败待重传',
    chunk_path  VARCHAR(512) NULL COMMENT '分片临时落盘路径',
    create_time DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    PRIMARY KEY (id),
    UNIQUE KEY uk_task_index (upload_id, chunk_index)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='分片明细表';
