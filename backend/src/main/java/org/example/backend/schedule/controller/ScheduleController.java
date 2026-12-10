package org.example.backend.schedule.controller;

import org.example.backend.common.R;
import org.example.backend.schedule.core.ScheduleDispatcher;
import org.example.backend.schedule.dto.TaskConfigDTO;
import org.example.backend.schedule.mapper.ScheduleLogMapper;
import org.example.backend.schedule.mapper.ScheduleTaskMapper;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

/**
 * 定时任务后台管理（仅管理员）。
 * 查看任务配置、调整周期/开关/重试、手动触发、查看执行日志。
 */
@RestController
@RequestMapping("/api/schedule")
public class ScheduleController {

    private final ScheduleTaskMapper taskMapper;
    private final ScheduleLogMapper logMapper;
    private final ScheduleDispatcher dispatcher;

    public ScheduleController(ScheduleTaskMapper taskMapper,
                             ScheduleLogMapper logMapper,
                             ScheduleDispatcher dispatcher) {
        this.taskMapper = taskMapper;
        this.logMapper = logMapper;
        this.dispatcher = dispatcher;
    }

    /** 任务列表 */
    @PreAuthorize("hasAuthority('schedule:list')")
    @GetMapping("/tasks")
    public R<List<Map<String, Object>>> tasks() {
        return R.ok(taskMapper.selectAll());
    }

    /** 修改任务配置：触发方式、间隔、cron、开关、最大重试、备注 */
    @PreAuthorize("hasAuthority('schedule:edit')")
    @PutMapping("/tasks/{code}")
    public R<String> updateTask(@PathVariable String code, @RequestBody TaskConfigDTO dto) {
        taskMapper.updateConfig(code, dto.getTriggerType(), dto.getIntervalMinutes(),
                dto.getCronExpr(), dto.getEnabled(), dto.getMaxRetry(), dto.getRemark());
        return R.ok("ok");
    }

    /** 手动触发一次任务（仍走分布式锁与执行日志） */
    @PreAuthorize("hasAuthority('schedule:edit')")
    @PostMapping("/tasks/{code}/run")
    public R<String> run(@PathVariable String code) {
        dispatcher.manualRun(code);
        return R.ok("ok");
    }

    /** 执行日志，可按任务编码过滤 */
    @PreAuthorize("hasAuthority('schedule:list')")
    @GetMapping("/logs")
    public R<List<Map<String, Object>>> logs(@RequestParam(required = false) String taskCode,
                                              @RequestParam(defaultValue = "100") int limit) {
        return R.ok(logMapper.listRecent(taskCode, limit));
    }
}
