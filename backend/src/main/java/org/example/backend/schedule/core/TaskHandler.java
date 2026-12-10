package org.example.backend.schedule.core;

/**
 * 定时任务处理器接口。每个业务任务实现一个，code() 与
 * sys_schedule_task.task_code 一一对应，调度器按 code 分发。
 */
public interface TaskHandler {

    /** 任务编码，对应 sys_schedule_task.task_code */
    String code();

    /** 执行任务；抛出异常即记为失败，由调度器按策略重试 */
    void execute(ScheduleContext ctx) throws Exception;
}
