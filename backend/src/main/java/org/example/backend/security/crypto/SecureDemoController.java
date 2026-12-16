package org.example.backend.security.crypto;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import org.example.backend.common.BizException;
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

import tools.jackson.databind.JsonNode;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 加密请求体的演示接口（安全验收点④）。
 *
 * 这是一条"看得见"的证据链，答辩时可以现场演示：
 *   1. 调 /api/secure/demo/cipher 把明文 JSON 加密成 {"data":"..."}；
 *   2. 把这个密文 POST 到 /api/secure/demo/profile，服务端解密后才做 @Valid 校验；
 *   3. 故意构造非法参数（年龄 200、昵称空），会看到 400 校验错误 —— 说明"解密"没有绕过"校验"；
 *   4. 把密文改一个字符再提交，会看到 400 解密失败 —— 说明 GCM 的完整性校验生效。
 *
 * 业务接口需要加密时，复制 {@code @DecryptParams} 注解到方法上即可，其余代码零改动。
 */
@RestController
@RequestMapping("/api/secure")
public class SecureDemoController {

    private static final int MAX_DEMO_PLAIN = 500;

    private final CryptoService cryptoService;

    public SecureDemoController(CryptoService cryptoService) {
        this.cryptoService = cryptoService;
    }

    /** 联调辅助：把明文 JSON 加密成可提交的密文（只能加密、不能解密，不构成解密预言机） */
    @PreAuthorize("isAuthenticated()")
    @GetMapping("/demo/cipher")
    public R<Map<String, Object>> cipher(@RequestParam("json") String plainJson) {
        if (plainJson == null || plainJson.isBlank()) {
            throw new BizException(4002, "json 参数不能为空");
        }
        if (plainJson.length() > MAX_DEMO_PLAIN) {
            throw new BizException(4002, "演示明文不超过 " + MAX_DEMO_PLAIN + " 字符");
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("data", cryptoService.encryptFromTransport(plainJson));
        return R.ok(out);
    }

    /**
     * 联调辅助（真实业务也在用）：把任意 JSON 对象加密成 {@code {"data":"密文"}} 信封。
     * 前端调用本接口把明文 DTO 加密后，再 POST 给 {@code @DecryptParams} 标注的业务接口。
     * 只提供加密、不提供解密，因此不构成"解密预言机"，密钥始终留在服务端。
     */
    @PreAuthorize("isAuthenticated()")
    @PostMapping("/encrypt")
    public R<Map<String, Object>> encrypt(@RequestBody JsonNode payload) {
        if (payload == null) {
            throw new BizException(4002, "待加密内容不能为空");
        }
        String plain = payload.toString();
        if (plain.length() > 16 * 1024) {
            throw new BizException(4002, "待加密内容不能超过 16KB");
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("data", cryptoService.encryptFromTransport(plain));
        return R.ok(out);
    }

    /** 解密 + 校验演示：先解密报文，再由 @Valid 校验业务参数 */
    @DecryptParams
    @PostMapping("/demo/profile")
    @PreAuthorize("isAuthenticated()")
    public R<Map<String, Object>> profile(@Valid @RequestBody SecureProfileDTO dto,
                                          @AuthenticationPrincipal LoginUser user) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("receivedBy", user == null ? "" : user.getUsername());
        out.put("nickname", dto.getNickname());
        out.put("age", dto.getAge());
        out.put("email", dto.getEmail());
        out.put("note", "报文已解密（AES-256-GCM）并通过 @Valid 参数校验");
        return R.ok(out);
    }

    /** 演示用入参：字段上的约束就是"解密后校验"的校验规则 */
    public static class SecureProfileDTO {

        @NotBlank(message = "昵称不能为空")
        @Size(max = 32, message = "昵称不能超过 32 字")
        private String nickname;

        @NotNull(message = "年龄不能为空")
        @Min(value = 1, message = "年龄需在 1-150 之间")
        @Max(value = 150, message = "年龄需在 1-150 之间")
        private Integer age;

        @Email(message = "邮箱格式不正确")
        @Size(max = 100, message = "邮箱不能超过 100 字")
        private String email;

        public String getNickname() { return nickname; }
        public void setNickname(String nickname) { this.nickname = nickname; }
        public Integer getAge() { return age; }
        public void setAge(Integer age) { this.age = age; }
        public String getEmail() { return email; }
        public void setEmail(String email) { this.email = email; }
    }
}
