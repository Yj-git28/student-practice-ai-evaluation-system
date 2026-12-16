package org.example.backend.security.crypto;

import javax.crypto.Cipher;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.Base64;

/**
 * AES-256-GCM 加解密工具（配置项加密、数据库敏感字段加密共用同一把密钥）。
 *
 * 为什么选 GCM：
 *   1. 同时提供机密性与完整性（认证标签 128 bit），密文被篡改解密直接失败，不会有"解出乱码但流程继续"的隐患；
 *   2. 每次加密使用随机 12 字节 IV，同一明文两次加密得到的密文不同，避免可比对；
 *   3. 是 JDK 自带实现，不引入任何第三方加密库，答辩现场不会因依赖缺失跑不起来。
 *
 * 密文格式：Base64(IV(12B) || 密文+Tag)。落库/写配置时再套一层 {@link #PREFIX} 前缀，
 * 用来区分"密文"和"历史明文"，支持老数据无感迁移。
 */
public final class AesGcmCipher {

    /** 密文前缀，用于识别库里/配置里这一项是不是密文 */
    public static final String PREFIX = "enc:v1:";

    private static final String TRANSFORMATION = "AES/GCM/NoPadding";
    private static final int IV_LENGTH = 12;
    private static final int TAG_BITS = 128;

    private final SecretKey secretKey;
    private final SecureRandom random = new SecureRandom();

    public AesGcmCipher(byte[] keyBytes) {
        if (keyBytes == null || keyBytes.length != 32) {
            throw new IllegalArgumentException(
                    "AES-256 密钥必须是 32 字节，当前为 " + (keyBytes == null ? 0 : keyBytes.length) + " 字节");
        }
        this.secretKey = new SecretKeySpec(keyBytes, "AES");
    }

    /** 加密并返回 Base64(IV||密文)，不带宽前缀（配置里的 ENC(...) 用这个） */
    public String encryptToBase64(String plain) {
        if (plain == null) {
            return null;
        }
        try {
            byte[] iv = new byte[IV_LENGTH];
            random.nextBytes(iv);
            Cipher cipher = Cipher.getInstance(TRANSFORMATION);
            cipher.init(Cipher.ENCRYPT_MODE, secretKey, new GCMParameterSpec(TAG_BITS, iv));
            byte[] body = cipher.doFinal(plain.getBytes(StandardCharsets.UTF_8));

            byte[] out = new byte[iv.length + body.length];
            System.arraycopy(iv, 0, out, 0, iv.length);
            System.arraycopy(body, 0, out, iv.length, body.length);
            return Base64.getEncoder().encodeToString(out);
        } catch (Exception e) {
            throw new IllegalStateException("加密失败：" + e.getMessage(), e);
        }
    }

    /** 解密 Base64(IV||密文) */
    public String decryptFromBase64(String base64) {
        if (base64 == null) {
            return null;
        }
        try {
            byte[] all = Base64.getDecoder().decode(base64.trim());
            if (all.length <= IV_LENGTH) {
                throw new IllegalArgumentException("密文长度不足");
            }
            byte[] iv = new byte[IV_LENGTH];
            byte[] body = new byte[all.length - IV_LENGTH];
            System.arraycopy(all, 0, iv, 0, IV_LENGTH);
            System.arraycopy(all, IV_LENGTH, body, 0, body.length);

            Cipher cipher = Cipher.getInstance(TRANSFORMATION);
            cipher.init(Cipher.DECRYPT_MODE, secretKey, new GCMParameterSpec(TAG_BITS, iv));
            return new String(cipher.doFinal(body), StandardCharsets.UTF_8);
        } catch (Exception e) {
            throw new IllegalStateException("解密失败（密钥不匹配或密文被篡改）：" + e.getMessage(), e);
        }
    }

    /** 带前缀加密：落库时用，便于识别密文 */
    public String wrap(String plain) {
        return PREFIX + encryptToBase64(plain);
    }

    /** 只对带前缀的密文解密，历史明文原样返回（无感迁移） */
    public String unwrap(String value) {
        if (value == null || !isWrapped(value)) {
            return value;
        }
        return decryptFromBase64(value.substring(PREFIX.length()));
    }

    public static boolean isWrapped(String value) {
        return value != null && value.startsWith(PREFIX);
    }
}
