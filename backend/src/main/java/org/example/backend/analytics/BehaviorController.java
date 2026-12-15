package org.example.backend.analytics;

import org.example.backend.common.R;
import org.example.backend.security.LoginUser;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

/**
 * 行为采集接口。
 * /report 是高频接口，前端用 keepalive + 批量上报，这里只做入库和转手给实时特征。
 */
@RestController
@RequestMapping("/api/behavior")
public class BehaviorController {

    private final BehaviorService behaviorService;

    public BehaviorController(BehaviorService behaviorService) {
        this.behaviorService = behaviorService;
    }

    /** 埋点上报：登录用户都能报自己的行为，用户身份从 token 里取，不信前端传的 userId */
    @PreAuthorize("isAuthenticated()")
    @PostMapping("/report")
    public R<Map<String, Object>> report(@AuthenticationPrincipal LoginUser user,
                                         @RequestBody(required = false) BehaviorReportRequest req) {
        int accepted = behaviorService.report(user, req);
        return R.ok(Map.of("accepted", accepted));
    }

    /** 行为类型分布，管理员排查埋点是否正常 */
    @PreAuthorize("hasRole('ADMIN')")
    @GetMapping("/summary")
    public R<List<Map<String, Object>>> summary(@RequestParam(defaultValue = "24") int hours) {
        return R.ok(behaviorService.summary(Math.max(1, Math.min(hours, 168))));
    }
}
