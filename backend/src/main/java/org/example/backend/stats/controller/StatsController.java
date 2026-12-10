package org.example.backend.stats.controller;

import org.example.backend.common.R;
import org.example.backend.security.LoginUser;
import org.example.backend.stats.dto.BehaviorBatchDTO;
import org.example.backend.stats.service.StatsService;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import jakarta.servlet.http.HttpServletRequest;

import java.util.List;
import java.util.Map;

/**
 * 用户行为统计接口。
 * 教师只看本人发布实训范围内的数据；管理员看全量数据，并额外查看失败接口数量。
 */
@RestController
@RequestMapping("/api/stats")
public class StatsController {

    private final StatsService statsService;

    public StatsController(StatsService statsService) {
        this.statsService = statsService;
    }

    /** 教师概览：今日访问人数、今日提交次数 */
    @PreAuthorize("hasAnyAuthority('evaluation:list', 'evaluation:review', 'ai:list')")
    @GetMapping("/teacher/overview")
    public R<Map<String, Object>> teacherOverview(@AuthenticationPrincipal LoginUser user) {
        return R.ok(statsService.teacherOverview(user));
    }

    /** 教师：每个学生提交次数 */
    @PreAuthorize("hasAnyAuthority('evaluation:list', 'evaluation:review', 'ai:list')")
    @GetMapping("/teacher/student-submits")
    public R<List<Map<String, Object>>> teacherStudentSubmits(@AuthenticationPrincipal LoginUser user) {
        return R.ok(statsService.teacherStudentSubmits(user));
    }

    /** 管理员概览：今日访问人数、今日提交次数、今日失败接口数量 */
    @PreAuthorize("hasAnyAuthority('user:list', 'permission:manage', 'config:list')")
    @GetMapping("/admin/overview")
    public R<Map<String, Object>> adminOverview(@AuthenticationPrincipal LoginUser user) {
        return R.ok(statsService.adminOverview(user));
    }

    /** 管理员：每个学生提交次数 */
    @PreAuthorize("hasAnyAuthority('user:list', 'permission:manage', 'config:list')")
    @GetMapping("/admin/student-submits")
    public R<List<Map<String, Object>>> adminStudentSubmits(@AuthenticationPrincipal LoginUser user) {
        return R.ok(statsService.adminStudentSubmits(user));
    }

    /** 管理员：今日失败接口明细 */
    @PreAuthorize("hasAnyAuthority('user:list', 'permission:manage', 'config:list')")
    @GetMapping("/admin/failed-apis")
    public R<List<Map<String, Object>>> adminFailedApis(@AuthenticationPrincipal LoginUser user) {
        return R.ok(statsService.adminFailedApis(user));
    }

    /** 前端批量上报行为事件；登录用户身份由后端从 JWT 补充。 */
    @PreAuthorize("isAuthenticated()")
    @PostMapping("/events")
    public R<Void> report(@RequestBody BehaviorBatchDTO batch,
                          @AuthenticationPrincipal LoginUser user,
                          HttpServletRequest request) {
        statsService.report(batch, user, request);
        return R.ok(null);
    }
}
