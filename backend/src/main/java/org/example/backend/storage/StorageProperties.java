package org.example.backend.storage;

import org.springframework.boot.context.properties.ConfigurationProperties;

/** app.storage.* 配置项 */
@ConfigurationProperties(prefix = "app.storage")
public class StorageProperties {

    /** local：本地磁盘；cos：腾讯云 COS */
    private String type = "local";

    /** 存储键前缀，同时也是 COS 对象键的顶层目录 */
    private String keyPrefix = "training";

    private final Cos cos = new Cos();

    public String getType() {
        return type;
    }

    public void setType(String type) {
        this.type = type;
    }

    public String getKeyPrefix() {
        return keyPrefix;
    }

    public void setKeyPrefix(String keyPrefix) {
        this.keyPrefix = keyPrefix;
    }

    public Cos getCos() {
        return cos;
    }

    public static class Cos {
        /** 控制台「访问管理 → API 密钥管理」里的 SecretId */
        private String secretId = "";
        private String secretKey = "";
        /** 存储桶名称，格式：{name}-{appid}，例如 training-eval-1250000000 */
        private String bucket = "";
        /** 地域，例如 ap-chengdu（成都）、ap-guangzhou（广州） */
        private String region = "ap-chengdu";
        /** 连接超时（毫秒） */
        private int connectTimeoutMs = 5000;
        /** 读写超时（毫秒），20MB 文件走服务器中转，给足余量 */
        private int socketTimeoutMs = 60000;

        public String getSecretId() {
            return secretId;
        }

        public void setSecretId(String secretId) {
            this.secretId = secretId;
        }

        public String getSecretKey() {
            return secretKey;
        }

        public void setSecretKey(String secretKey) {
            this.secretKey = secretKey;
        }

        public String getBucket() {
            return bucket;
        }

        public void setBucket(String bucket) {
            this.bucket = bucket;
        }

        public String getRegion() {
            return region;
        }

        public void setRegion(String region) {
            this.region = region;
        }

        public int getConnectTimeoutMs() {
            return connectTimeoutMs;
        }

        public void setConnectTimeoutMs(int connectTimeoutMs) {
            this.connectTimeoutMs = connectTimeoutMs;
        }

        public int getSocketTimeoutMs() {
            return socketTimeoutMs;
        }

        public void setSocketTimeoutMs(int socketTimeoutMs) {
            this.socketTimeoutMs = socketTimeoutMs;
        }
    }
}
