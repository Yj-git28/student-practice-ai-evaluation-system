package org.example.backend.security.crypto;

import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

/**
 * 敏感数据加解密服务：配置项加密与数据库字段加密共用同一把密钥（{@link CryptoKeys}）。
 *
 * 设计要点：
 *   1. 落库时用 {@link #encrypt} 产出 enc:v1:xxx 密文，读库时用 {@link #decrypt} 还原；
 *   2. {@link #decrypt} 兼容历史明文 —— 老数据没有前缀就原样返回，不需要一次性刷库；
 *   3. 出参用 {@link #maskForDisplay} 打码，接口里永远不出现完整密钥。
 */
@Component
public class CryptoService {

    private final AesGcmCipher cipher;

    public CryptoService(Environment environment) {
        this.cipher = CryptoKeys.resolve(environment);
    }

    /** 加密敏感值，返回带 enc:v1: 前缀的密文；空值不加密，避免库里出现"空的密文" */
    public String encrypt(String plain) {
        if (plain == null || plain.isEmpty()) {
            return plain;
        }
        return cipher.wrap(plain);
    }

    /** 解密；输入不是密文（历史明文）时原样返回 */
    public String decrypt(String stored) {
        return cipher.unwrap(stored);
    }

    public boolean isCipherText(String value) {
        return AesGcmCipher.isWrapped(value);
    }

    /** 出参脱敏：保留前 3 位、后 4 位 */
    public String maskForDisplay(String plain) {
        return Digests.mask(plain, 3, 4);
    }

    /** 传输加密（接口报文用）：返回 Base64(IV||密文)，不带落库前缀 */
    public String encryptFromTransport(String plain) {
        return cipher.encryptToBase64(plain);
    }

    /** 传输解密：与 {@link #encryptFromTransport} 配对，解密失败会抛异常（说明报文不可信） */
    public String decryptFromTransport(String cipherText) {
        return cipher.decryptFromBase64(cipherText);
    }

    public String sha256Hex(byte[] data) {
        return Digests.sha256Hex(data);
    }
}
