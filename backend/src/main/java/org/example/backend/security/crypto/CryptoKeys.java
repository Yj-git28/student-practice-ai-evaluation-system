package org.example.backend.security.crypto;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.env.PropertyResolver;

import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 密钥来源解析：配置解密（EnvironmentPostProcessor）与数据库字段加密（Spring Bean）共用同一套规则，
 * 保证"写进去的密文"和"读出来的明文"用的是同一把钥匙。
 *
 * 取值优先级（从高到低）：
 *   1. app.crypto.key         —— Base64 编码的 32 字节随机密钥，推荐用于生产；
 *                                对应环境变量 APP_CRYPTO_KEY，密钥本身存在操作系统/密钥管理里，不进代码库；
 *   2. app.crypto.passphrase  —— 口令，启动时用 PBKDF2-HMAC-SHA256（12 万次迭代）派生成 256 位密钥；
 *                                对应环境变量 APP_CRYPTO_PASSPHRASE，适合课程演示；
 *   3. 都没有 → 用内置演示口令，并在启动日志里大声警告（保证 clone 下来能直接跑，但不建议上线）。
 */
public final class CryptoKeys {

    private static final Logger log = LoggerFactory.getLogger(CryptoKeys.class);

    public static final String KEY_PROPERTY = "app.crypto.key";
    public static final String PASSPHRASE_PROPERTY = "app.crypto.passphrase";
    public static final String SALT_PROPERTY = "app.crypto.salt";

    /** 演示口令：只用于"没配密钥也能跑通流程"，上线必须用环境变量覆盖 */
    private static final String DEMO_PASSPHRASE = "GROUP10_DEMO_CRYPTO_PASSPHRASE_2026_PLEASE_CHANGE_ME";
    private static final String DEFAULT_SALT = "training-eval:CryptoKeys:v1";
    private static final int PBKDF2_ITERATIONS = 120_000;
    private static final int KEY_BITS = 256;

    /** PBKDF2 有意做得慢，缓存一下，避免每次解析都重算 */
    private static final Map<String, AesGcmCipher> CACHE = new ConcurrentHashMap<>();

    private CryptoKeys() {
    }

    public static AesGcmCipher resolve(PropertyResolver env) {
        String base64Key = env.getProperty(KEY_PROPERTY);
        if (base64Key != null && !base64Key.isBlank()) {
            return fromBase64Key(base64Key.trim());
        }

        String passphrase = env.getProperty(PASSPHRASE_PROPERTY);
        String salt = env.getProperty(SALT_PROPERTY);
        if (salt == null || salt.isBlank()) {
            salt = DEFAULT_SALT;
        }
        if (passphrase == null || passphrase.isBlank()) {
            passphrase = DEMO_PASSPHRASE;
            log.warn("未配置 {} 或 {}，正在使用内置演示密钥。生产环境请通过环境变量 APP_CRYPTO_KEY / APP_CRYPTO_PASSPHRASE 覆盖！",
                    KEY_PROPERTY, PASSPHRASE_PROPERTY);
        }
        return fromPassphrase(passphrase, salt);
    }

    public static AesGcmCipher fromBase64Key(String base64Key) {
        byte[] bytes;
        try {
            bytes = Base64.getDecoder().decode(base64Key);
        } catch (IllegalArgumentException e) {
            throw new IllegalStateException(KEY_PROPERTY + " 不是合法的 Base64 字符串", e);
        }
        return CACHE.computeIfAbsent("key:" + base64Key, k -> new AesGcmCipher(bytes));
    }

    public static AesGcmCipher fromPassphrase(String passphrase, String salt) {
        String cacheKey = "pwd:" + salt + ":" + passphrase;
        return CACHE.computeIfAbsent(cacheKey, k -> {
            try {
                PBEKeySpec spec = new PBEKeySpec(passphrase.toCharArray(),
                        salt.getBytes(StandardCharsets.UTF_8), PBKDF2_ITERATIONS, KEY_BITS);
                SecretKeyFactory factory = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256");
                return new AesGcmCipher(factory.generateSecret(spec).getEncoded());
            } catch (Exception e) {
                throw new IllegalStateException("PBKDF2 派生密钥失败：" + e.getMessage(), e);
            }
        });
    }

    /** 生成一把可直接放进 app.crypto.key 的随机密钥（Base64） */
    public static String randomBase64Key() {
        byte[] raw = new byte[32];
        new java.security.SecureRandom().nextBytes(raw);
        return Base64.getEncoder().encodeToString(raw);
    }
}
