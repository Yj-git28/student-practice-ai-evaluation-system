package org.example.backend.storage;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 按 app.storage.type 装配存储实现：
 *   local → 本地磁盘（开发默认，无需任何云配置）
 *   cos   → 腾讯云 COS（需填 secret-id / secret-key / bucket / region，缺一项启动即报错）
 */
@Configuration
@EnableConfigurationProperties(StorageProperties.class)
public class StorageConfig {

    private static final Logger log = LoggerFactory.getLogger(StorageConfig.class);

    @Bean
    public LocalFileStorage localFileStorage(@Value("${app.upload.dir:uploads}") String uploadDir) {
        return new LocalFileStorage(uploadDir);
    }

    @Bean
    public FileStorage fileStorage(StorageProperties props, LocalFileStorage local) {
        String type = props.getType() == null ? "local" : props.getType().trim().toLowerCase();
        if ("local".equals(type)) {
            log.info("文件存储使用本地磁盘模式");
            return local;
        }
        if ("cos".equals(type)) {
            StorageProperties.Cos cos = props.getCos();
            require("app.storage.cos.secret-id", cos.getSecretId());
            require("app.storage.cos.secret-key", cos.getSecretKey());
            require("app.storage.cos.bucket", cos.getBucket());
            require("app.storage.cos.region", cos.getRegion());
            return new CosFileStorage(cos, local);
        }
        throw new IllegalStateException("app.storage.type 只支持 local 或 cos，当前值：" + props.getType());
    }

    private static void require(String name, String value) {
        if (value == null || value.isBlank()) {
            throw new IllegalStateException("已启用 COS 存储，但配置项 " + name + " 为空，请检查 application-local.properties");
        }
    }
}
