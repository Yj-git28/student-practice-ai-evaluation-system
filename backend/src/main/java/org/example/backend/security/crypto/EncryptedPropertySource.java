package org.example.backend.security.crypto;

import org.springframework.core.env.EnumerablePropertySource;
import org.springframework.lang.Nullable;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 配置源包装器：读取时把 {@code key=ENC(密文)} 形式的配置项解密后再交给 Spring。
 *
 * 只处理形如 ENC(...) 的值，其余配置一律原样返回，对现有配置零侵入。
 * 每个 PropertySource 名称对应一个实例，外层（Environment）无需感知加密的存在，
 * 因此 @Value、@ConfigurationProperties、DataSource 自动配置都能直接拿到明文。
 */
public class EncryptedPropertySource extends EnumerablePropertySource<EnumerablePropertySource<?>> {

    private static final String ENC_START = "ENC(";
    private static final String ENC_END = ")";

    private final AesGcmCipher cipher;
    /** 解密结果缓存，避免同一配置项在启动期被反复解密 */
    private final Map<String, String> decrypted = new ConcurrentHashMap<>();

    public EncryptedPropertySource(EnumerablePropertySource<?> delegate, AesGcmCipher cipher) {
        super(delegate.getName(), delegate);
        this.cipher = cipher;
    }

    @Override
    public String[] getPropertyNames() {
        return getSource().getPropertyNames();
    }

    @Override
    @Nullable
    public Object getProperty(String name) {
        Object raw = getSource().getProperty(name);
        if (!(raw instanceof String text)) {
            return raw;
        }
        String trimmed = text.trim();
        if (!isEncryptedWrapper(trimmed)) {
            return raw;
        }
        return decrypted.computeIfAbsent(name, k -> decrypt(name, trimmed));
    }

    private String decrypt(String name, String wrapper) {
        String body = wrapper.substring(ENC_START.length(), wrapper.length() - ENC_END.length()).trim();
        try {
            return cipher.decryptFromBase64(body);
        } catch (RuntimeException e) {
            // 配置写错（比如换机器没带密钥）必须启动即失败，不能带着错误密码继续跑
            throw new IllegalStateException("配置项 [" + name + "] 解密失败，请检查 app.crypto.key / app.crypto.passphrase 是否与加密时一致", e);
        }
    }

    private static boolean isEncryptedWrapper(String value) {
        return value.length() > ENC_START.length() + ENC_END.length()
                && value.startsWith(ENC_START)
                && value.endsWith(ENC_END);
    }
}
