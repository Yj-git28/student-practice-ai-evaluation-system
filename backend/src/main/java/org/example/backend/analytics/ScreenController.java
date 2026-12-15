package org.example.backend.analytics;

import org.example.backend.common.R;
import org.example.backend.security.LoginUser;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/**
 * 数据大屏接口。
 * 前端首屏用 HTTP 拿一次快照，之后靠 /ws/screen 推送增量；
 * 这样即使 WebSocket 握手失败，大屏也不是白屏——只是不实时（对应"假连接"那个坑）。
 */
@RestController
@RequestMapping("/api/screen")
public class ScreenController {

    private final ScreenService screenService;
    private final BehaviorService behaviorService;

    public ScreenController(ScreenService screenService, BehaviorService behaviorService) {
        this.screenService = screenService;
        this.behaviorService = behaviorService;
    }

    /**
     * @param role 仅管理员有效（teacher/student/admin），用于演示三种视角；
     *             教师/学生传什么都无效，避免越权看别人的数据。
     *
     * 权限说明：登录即可看（isAuthenticated），但数据范围由 ScreenService 按登录身份裁剪，
     * 不需要单独配权限码——大屏是"看自己的数据"，不是"进某个菜单"。
     */
    @PreAuthorize("isAuthenticated()")
    @GetMapping("/overview")
    public R<Map<String, Object>> overview(@AuthenticationPrincipal LoginUser user,
                                           @RequestParam(required = false) String role) {
        return R.ok(screenService.overview(user, role));
    }

    /** 生成演示行为数据（只有管理员能调），用于没有真实流量时把大屏跑起来 */
    @PreAuthorize("hasRole('ADMIN')")
    @PostMapping("/seed")
    public R<Map<String, Object>> seed(@RequestParam(defaultValue = "160") int count) {
        return R.ok(behaviorService.seed(count));
    }
}
