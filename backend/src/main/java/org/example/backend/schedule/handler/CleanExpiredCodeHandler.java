package org.example.backend.schedule.handler;

import org.example.backend.schedule.core.ScheduleContext;
import org.example.backend.schedule.core.TaskHandler;
import org.example.backend.schedule.mapper.ScheduleBizMapper;
import org.springframework.stereotype.Component;

/**
 * ① 定时清理过期验证码。
 * 清理 sys_login_code 中已过期或已使用的记录；
 * 图形人机验证码存 Redis 且自带 120 秒 TTL，由 Redis 自然过期，无需在此扫描。
 */
@Component
public class CleanExpiredCodeHandler implements TaskHandler {

    private final ScheduleBizMapper biz;

    public CleanExpiredCodeHandler(ScheduleBizMapper biz) {
        this.biz = biz;
    }

    @Override
    public String code() {
        return "clean_code";
    }

    @Override
    public void execute(ScheduleContext ctx) {
        int removed = biz.cleanExpiredCodes();
        ctx.addAffected(removed);
        ctx.setMessage("清理过期/已使用验证码 " + removed + " 条");
    }
}
