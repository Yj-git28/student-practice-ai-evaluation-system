package org.example.backend.security.crypto;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * 标记"请求体是加密的接口"（安全验收点④：自定义注解解密参数后再校验）。
 *
 * 使用方式：
 * <pre>
 * &#64;DecryptParams
 * &#64;PostMapping("/xxx")
 * public R&lt;?&gt; xxx(&#64;Valid &#64;RequestBody XxxDTO dto) { ... }
 * </pre>
 *
 * 客户端提交：{@code {"data":"Base64(IV||密文)"}}，其中明文是正常的 JSON 业务参数。
 * 处理链：DecryptRequestBodyAdvice 先解密还原 JSON → 反序列化成 DTO → 再由 @Valid 做参数校验，
 * 所以"解密"和"校验"是严格先后关系：先证明报文可信，再判断业务参数是否合法。
 */
@Target(ElementType.METHOD)
@Retention(RetentionPolicy.RUNTIME)
@Documented
public @interface DecryptParams {

    /** 加密报文里存放密文的字段名 */
    String field() default "data";
}
