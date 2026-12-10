package org.example.backend.ai;

import org.example.backend.common.R;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.Map;

/** 大模型接入自检：给前端/组员确认"这台机器到底有没有真的调模型" */
@RestController
@RequestMapping("/api/ai")
@PreAuthorize("isAuthenticated()")
public class AiController {

    private final AiScoreClient ai;

    public AiController(AiScoreClient ai) {
        this.ai = ai;
    }

    /** 只看配置状态，不产生请求、不花钱 */
    @GetMapping("/status")
    public R<Map<String, Object>> status() {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("enabled", ai.available());
        out.put("keyConfigured", ai.keyConfigured());
        out.put("mode", ai.mode());
        out.put("model", ai.model());
        return R.ok(out);
    }

    /** 真实探活：确实向模型发一次极短请求，失败即返回错误原因 */
    @GetMapping("/health")
    public R<Map<String, Object>> health() {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("mode", ai.mode());
        out.put("model", ai.model());
        try {
            out.put("ok", true);
            out.put("reply", ai.ping());
            return R.ok(out);
        } catch (Exception e) {
            out.put("ok", false);
            return R.fail(500, "AI 不可用：" + e.getMessage());
        }
    }
}
