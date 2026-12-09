-- ============================================================
-- V14 用户行为事件表
-- 适用库：training_eval（MySQL 8）
-- 说明：可重复执行；用于页面访问、按钮操作、接口成败等行为采集统计。
-- ============================================================

CREATE TABLE IF NOT EXISTS sys_behavior_event (
    event_id        BIGINT NOT NULL AUTO_INCREMENT COMMENT '事件ID',
    user_id         BIGINT NULL COMMENT '用户ID；匿名事件可为空',
    username        VARCHAR(64) NULL COMMENT '用户名快照',
    real_name       VARCHAR(64) NULL COMMENT '姓名快照',
    role_code       VARCHAR(32) NULL COMMENT '角色编码：STUDENT/TEACHER/ADMIN',
    class_id        BIGINT NULL COMMENT '班级ID',

    event_type      VARCHAR(32) NOT NULL COMMENT '事件类型：PAGE_VIEW/CLICK/SUBMIT/API',
    event_name      VARCHAR(64) NOT NULL COMMENT '事件名称，如 page_view/submit_work_success',
    target_id       VARCHAR(64) NULL COMMENT '业务对象ID，如实训ID/成果ID',
    target_type     VARCHAR(32) NULL COMMENT '业务对象类型：TASK/RESULT/MESSAGE',

    page_path       VARCHAR(255) NULL COMMENT '前端路由路径',
    referrer_path   VARCHAR(255) NULL COMMENT '来源页面路径',
    request_url     VARCHAR(255) NULL COMMENT '后端接口路径',
    request_method  VARCHAR(10) NULL COMMENT 'HTTP 方法：GET/POST/PUT/DELETE',
    response_status INT NULL COMMENT '响应状态码',
    cost_ms         BIGINT NULL COMMENT '接口耗时毫秒',
    success         TINYINT NULL COMMENT '是否成功：1成功 0失败',
    event_payload   TEXT NULL COMMENT '事件附加参数 JSON 字符串',

    client_ip       VARCHAR(64) NULL COMMENT '客户端IP',
    user_agent      VARCHAR(512) NULL COMMENT '浏览器 UA',
    event_time      DATETIME NOT NULL COMMENT '事件发生时间',
    create_time     DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '入库时间',

    PRIMARY KEY (event_id),
    KEY idx_user_time (user_id, event_time),
    KEY idx_event_time (event_type, event_time),
    KEY idx_class_time (class_id, event_time),
    KEY idx_target (target_type, target_id)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4
  COMMENT = '用户行为事件表';
