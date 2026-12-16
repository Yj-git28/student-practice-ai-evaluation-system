package org.example.backend.security.crypto;

import org.example.backend.common.BizException;
import org.springframework.core.MethodParameter;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpInputMessage;
import org.springframework.http.converter.HttpMessageConverter;
import org.springframework.web.bind.annotation.ControllerAdvice;
import org.springframework.web.servlet.mvc.method.annotation.RequestBodyAdvice;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Type;
import java.nio.charset.StandardCharsets;

/**
 * 加密请求体的解密器（安全验收点④）。
 *
 * 选 RequestBodyAdvice 而不是拦截器/切面的原因：
 *   切面拿到的是"已经反序列化好的对象"，那时明文早就进过 Jackson 了，等于没保护；
 *   RequestBodyAdvice#beforeBodyRead 位于"读字节流之后、反序列化之前"，
 *   是唯一能把密文替换成明文、且后续 @Valid 校验仍然生效的位置。
 *
 * 处理顺序（严格串行，缺一不可）：
 *   字节流 → 解析 {"data":"密文"} 外壳 → AES-256-GCM 解密并校验完整性 → 校验明文是合法 JSON → 反序列化 → @Valid 参数校验
 *
 * 任何一步失败都直接拒绝请求，不会把"半解密的垃圾"交给业务代码。
 */
@ControllerAdvice
public class DecryptRequestBodyAdvice implements RequestBodyAdvice {

    /** 加密报文体积上限，防止超大请求体打满内存 */
    private static final int MAX_ENCRYPTED_BODY = 2 * 1024 * 1024;
    private static final String DEFAULT_FIELD = "data";

    private final ObjectMapper json;
    private final CryptoService cryptoService;

    public DecryptRequestBodyAdvice(ObjectMapper json, CryptoService cryptoService) {
        this.json = json;
        this.cryptoService = cryptoService;
    }

    @Override
    public boolean supports(MethodParameter methodParameter, Type targetType,
                            Class<? extends HttpMessageConverter<?>> converterType) {
        // 只对显式标注 @DecryptParams 的接口生效，其它接口行为完全不变
        return methodParameter.getMethodAnnotation(DecryptParams.class) != null;
    }

    @Override
    public HttpInputMessage beforeBodyRead(HttpInputMessage inputMessage, MethodParameter parameter,
                                           Type targetType,
                                           Class<? extends HttpMessageConverter<?>> converterType) throws IOException {
        DecryptParams annotation = parameter.getMethodAnnotation(DecryptParams.class);
        String field = annotation == null || annotation.field().isBlank()
                ? DEFAULT_FIELD : annotation.field();

        byte[] raw = inputMessage.getBody().readNBytes(MAX_ENCRYPTED_BODY + 1);
        if (raw.length > MAX_ENCRYPTED_BODY) {
            throw new BizException(4130, "加密请求体超过 2MB，请拆分提交");
        }
        if (raw.length == 0) {
            throw new BizException(4003, "加密请求体不能为空");
        }

        String cipherText;
        try {
            JsonNode root = json.readTree(new String(raw, StandardCharsets.UTF_8));
            JsonNode node = root == null ? null : root.get(field);
            if (node == null || !node.isString() || node.asString().isBlank()) {
                throw new BizException(4003,
                        "缺少加密字段 " + field + "，请按 {\"" + field + "\":\"密文\"} 的格式提交");
            }
            cipherText = node.asString();
        } catch (BizException e) {
            throw e;
        } catch (Exception e) {
            throw new BizException(4003, "加密报文格式错误，应为 JSON：{\"" + field + "\":\"密文\"}");
        }

        String plainJson;
        try {
            plainJson = cryptoService.decryptFromTransport(cipherText);
        } catch (Exception e) {
            // 解密失败一律按"报文不可信"处理，不向调用方回显密钥/算法细节
            throw new BizException(4003, "请求体解密失败：报文被篡改或与服务端密钥不匹配");
        }

        try {
            json.readTree(plainJson);
        } catch (Exception e) {
            throw new BizException(4003, "解密后的内容不是合法 JSON");
        }

        return new DecryptedInputMessage(plainJson.getBytes(StandardCharsets.UTF_8), inputMessage.getHeaders());
    }

    @Override
    public Object afterBodyRead(Object body, HttpInputMessage inputMessage, MethodParameter parameter,
                                Type targetType,
                                Class<? extends HttpMessageConverter<?>> converterType) {
        return body;
    }

    @Override
    public Object handleEmptyBody(Object body, HttpInputMessage inputMessage, MethodParameter parameter,
                                  Type targetType,
                                  Class<? extends HttpMessageConverter<?>> converterType) {
        return body;
    }

    /** 把解密出的明文 JSON 当成新的请求体交给消息转换器 */
    private record DecryptedInputMessage(byte[] body, HttpHeaders headers) implements HttpInputMessage {

        @Override
        public InputStream getBody() {
            return new ByteArrayInputStream(body);
        }

        @Override
        public HttpHeaders getHeaders() {
            return headers;
        }
    }
}
