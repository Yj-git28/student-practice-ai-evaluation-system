package org.example.backend.security.crypto;

import jakarta.validation.Validation;
import jakarta.validation.Validator;
import org.example.backend.common.BizException;
import org.example.backend.system.dto.SystemConfigDTO;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.core.MethodParameter;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpInputMessage;
import tools.jackson.databind.json.JsonMapper;
import org.springframework.mock.http.MockHttpInputMessage;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 验收点④（真实业务接入）测试：
 * 证明 @DecryptParams 的 RequestBodyAdvice 把密文还原成明文 JSON，
 * 且还原出的 DTO 仍然受 @Valid 约束校验 —— "解密"没有绕过"校验"。
 */
class DecryptParamsAdviceTest {

    private final CryptoService cryptoService = new CryptoService(new StandardEnvironment());
    private final tools.jackson.databind.ObjectMapper mapper = new JsonMapper();

    @Test
    @DisplayName("密文外壳 -> beforeBodyRead 解密出明文 JSON，随后 @Valid 仍能拦截非法参数")
    void decryptThenValidate() throws Exception {
        String plainJson = "{\"modelMode\":\"cloud\",\"apiKey\":\"sk-test\",\"maxFileSize\":20,\"allowSuffix\":\"pdf\"}";
        String cipher = cryptoService.encryptFromTransport(plainJson);
        String envelope = "{\"data\":\"" + cipher + "\"}";

        Method method = Target.class.getDeclaredMethod("save", SystemConfigDTO.class);
        MethodParameter parameter = new MethodParameter(method, 0);
        DecryptRequestBodyAdvice advice = new DecryptRequestBodyAdvice(mapper, cryptoService);

        assertThat(advice.supports(parameter, SystemConfigDTO.class,
                org.springframework.http.converter.json.MappingJackson2HttpMessageConverter.class))
                .isTrue();

        HttpInputMessage decrypted = advice.beforeBodyRead(
                new MockHttpInputMessage(envelope.getBytes(StandardCharsets.UTF_8)),
                parameter, SystemConfigDTO.class,
                org.springframework.http.converter.json.MappingJackson2HttpMessageConverter.class);

        String body = new String(decrypted.getBody().readAllBytes(), StandardCharsets.UTF_8);
        assertThat(body).isEqualTo(plainJson);
        assertThat(body).doesNotContain("\"data\"");

        // 反序列化 + @Valid：还原出的 DTO 依然要过约束
        SystemConfigDTO dto = mapper.readValue(body, SystemConfigDTO.class);
        Validator validator = Validation.buildDefaultValidatorFactory().getValidator();
        assertThat(validator.validate(dto)).isEmpty();

        // 构造非法参数（maxFileSize=999 超过 @Max(200)），校验必须拦截
        String badJson = "{\"modelMode\":\"cloud\",\"maxFileSize\":999}";
        SystemConfigDTO badDto = mapper.readValue(badJson, SystemConfigDTO.class);
        assertThat(validator.validate(badDto)).isNotEmpty();
    }

    @Test
    @DisplayName("篡改密文 / 缺少 data 字段 -> 直接拒绝，不把垃圾交给业务代码")
    void rejectsTamperedOrMissingCipher() throws Exception {
        Method method = Target.class.getDeclaredMethod("save", SystemConfigDTO.class);
        MethodParameter parameter = new MethodParameter(method, 0);
        DecryptRequestBodyAdvice advice = new DecryptRequestBodyAdvice(mapper, cryptoService);
        var converter = org.springframework.http.converter.json.MappingJackson2HttpMessageConverter.class;

        assertThatThrownBy(() -> advice.beforeBodyRead(
                new MockHttpInputMessage("{\"data\":\"not-a-cipher\"}".getBytes(StandardCharsets.UTF_8)),
                parameter, SystemConfigDTO.class, converter))
                .isInstanceOf(BizException.class).hasMessageContaining("解密失败");

        assertThatThrownBy(() -> advice.beforeBodyRead(
                new MockHttpInputMessage("{\"wrong\":\"x\"}".getBytes(StandardCharsets.UTF_8)),
                parameter, SystemConfigDTO.class, converter))
                .isInstanceOf(BizException.class).hasMessageContaining("缺少加密字段");
    }

    /** 模拟一个真实业务 Controller 方法，带 @DecryptParams 注解 */
    static class Target {
        @DecryptParams
        public void save(SystemConfigDTO dto) { }
    }
}
