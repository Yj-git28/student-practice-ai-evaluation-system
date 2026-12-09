package org.example.backend.schedule.dto;

/** 定时任务配置修改入参（后台页面调整周期/开关/重试） */
public class TaskConfigDTO {

    private Integer triggerType;
    private Integer intervalMinutes;
    private String cronExpr;
    private Integer enabled;
    private Integer maxRetry;
    private String remark;

    public Integer getTriggerType() { return triggerType; }
    public void setTriggerType(Integer triggerType) { this.triggerType = triggerType; }

    public Integer getIntervalMinutes() { return intervalMinutes; }
    public void setIntervalMinutes(Integer intervalMinutes) { this.intervalMinutes = intervalMinutes; }

    public String getCronExpr() { return cronExpr; }
    public void setCronExpr(String cronExpr) { this.cronExpr = cronExpr; }

    public Integer getEnabled() { return enabled; }
    public void setEnabled(Integer enabled) { this.enabled = enabled; }

    public Integer getMaxRetry() { return maxRetry; }
    public void setMaxRetry(Integer maxRetry) { this.maxRetry = maxRetry; }

    public String getRemark() { return remark; }
    public void setRemark(String remark) { this.remark = remark; }
}
