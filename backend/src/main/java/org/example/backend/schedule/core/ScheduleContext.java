package org.example.backend.schedule.core;

/**
 * 单次任务执行上下文：由调度器创建，传给具体处理器。
 * 处理器通过它回写影响条数与结果摘要，最终落入执行日志。
 */
public class ScheduleContext {

    private final String taskCode;
    private int affectedCount;
    private String message;

    public ScheduleContext(String taskCode) {
        this.taskCode = taskCode;
    }

    public String getTaskCode() {
        return taskCode;
    }

    /** 累计影响条数（清理多少条、提醒多少人等） */
    public void addAffected(int count) {
        if (count > 0) {
            this.affectedCount += count;
        }
    }

    public int getAffectedCount() {
        return affectedCount;
    }

    public void setMessage(String message) {
        this.message = message;
    }

    public String getMessage() {
        return message;
    }
}
