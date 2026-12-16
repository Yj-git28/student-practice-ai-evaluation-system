package org.example.backend.system.service;

import org.example.backend.security.crypto.CryptoService;
import org.example.backend.security.crypto.Digests;
import org.example.backend.system.dto.SystemConfigDTO;
import org.example.backend.system.mapper.SysConfigMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 系统参数配置：sys_config 按 key 存储，缺省值兜底。
 *
 * 安全验收点②：数据库敏感数据加密
 *   - api_key 是"拿到就能花钱"的高价值凭证，落库前用 AES-256-GCM 加密，库里只有 enc:v1:xxx 密文；
 *   - 读出来只在内存里解密，接口出参一律打码（sk-a****wxyz），前端拿不到完整密钥；
 *   - 前端把打码值原样提交回来时视为"不修改"，避免管理员误把 **** 当成新密钥存进库；
 *   - 历史明文数据无需刷库：decrypt() 遇到没有前缀的值原样返回，下一次保存自然升级成密文。
 */
@Service
public class SystemConfigService {

    private static final Logger log = LoggerFactory.getLogger(SystemConfigService.class);

    private static final String KEY_MODEL_MODE = "model_mode";
    private static final String KEY_API_KEY = "api_key";
    private static final String KEY_MAX_FILE_SIZE = "max_file_size";
    private static final String KEY_ALLOW_SUFFIX = "allow_suffix";

    private static final String DEFAULT_MODEL_MODE = "cloud";
    private static final int DEFAULT_MAX_FILE_SIZE = 10;
    private static final String DEFAULT_ALLOW_SUFFIX = "pdf,doc,docx,jpg,png";

    private final SysConfigMapper configMapper;
    private final CryptoService cryptoService;

    public SystemConfigService(SysConfigMapper configMapper, CryptoService cryptoService) {
        this.configMapper = configMapper;
        this.cryptoService = cryptoService;
    }

    public Map<String, Object> get() {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("modelMode", configMapper.select(KEY_MODEL_MODE)
                .filter(v -> !v.isBlank()).orElse(DEFAULT_MODEL_MODE));

        String plainApiKey = cryptoService.decrypt(configMapper.select(KEY_API_KEY).orElse(""));
        result.put("apiKey", cryptoService.maskForDisplay(plainApiKey));   // 只给打码值
        result.put("apiKeyConfigured", plainApiKey != null && !plainApiKey.isBlank());

        result.put("maxFileSize", configMapper.select(KEY_MAX_FILE_SIZE)
                .map(this::parseInt).orElse(DEFAULT_MAX_FILE_SIZE));
        result.put("allowSuffix", configMapper.select(KEY_ALLOW_SUFFIX)
                .filter(v -> !v.isBlank()).orElse(DEFAULT_ALLOW_SUFFIX));
        return result;
    }

    public void save(SystemConfigDTO dto) {
        String modelMode = dto.getModelMode() == null || dto.getModelMode().isBlank()
                ? DEFAULT_MODEL_MODE : dto.getModelMode().trim();
        int maxFileSize = dto.getMaxFileSize() == null || dto.getMaxFileSize() < 1
                ? DEFAULT_MAX_FILE_SIZE : dto.getMaxFileSize();
        String allowSuffix = dto.getAllowSuffix() == null || dto.getAllowSuffix().isBlank()
                ? DEFAULT_ALLOW_SUFFIX : dto.getAllowSuffix().trim();

        configMapper.upsert(KEY_MODEL_MODE, modelMode);
        saveApiKey(dto.getApiKey());
        configMapper.upsert(KEY_MAX_FILE_SIZE, String.valueOf(maxFileSize));
        configMapper.upsert(KEY_ALLOW_SUFFIX, allowSuffix);
    }

    /**
     * API Key 的三态处理：
     *   1. 传了打码值（含 ****）→ 用户没改，保持库里密文不动；
     *   2. 传了空串       → 明确要清空；
     *   3. 传了真实新值   → 加密后落库。
     */
    private void saveApiKey(String apiKeyInput) {
        if (apiKeyInput == null) {
            return;
        }
        String value = apiKeyInput.trim();
        if (Digests.isMasked(value)) {
            return;
        }
        if (value.isEmpty()) {
            configMapper.upsert(KEY_API_KEY, "");
            log.info("系统配置：api_key 已被清空");
            return;
        }
        String cipherText = cryptoService.encrypt(value);
        configMapper.upsert(KEY_API_KEY, cipherText);
        log.info("系统配置：api_key 已加密落库 len={} cipher={}", value.length(), Digests.mask(cipherText, 10, 4));
    }

    /** 供 AI 客户端读取真实密钥：只在服务内部使用，不经过任何接口 */
    public String resolveApiKey() {
        String stored = configMapper.select(KEY_API_KEY).orElse("");
        return cryptoService.decrypt(stored);
    }

    private int parseInt(String value) {
        try {
            return Integer.parseInt(value.trim());
        } catch (NumberFormatException e) {
            return DEFAULT_MAX_FILE_SIZE; // 脏数据按默认值处理
        }
    }
}
