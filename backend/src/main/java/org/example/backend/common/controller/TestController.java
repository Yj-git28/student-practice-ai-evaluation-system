package org.example.backend.common.controller;
import org.example.backend.security.PublicApi;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@PublicApi
@RestController
@RequestMapping({"/test", "/api/test"})
public class TestController {

    /** 负载均衡演示：由环境变量注入实例标识，默认 unknown */
    @Value("${app.instance-id:unknown}")
    private String instanceId;

    @GetMapping
    public String helloTest() {
        return "✅ 前后端联调成功！实例=" + instanceId;
    }
}
