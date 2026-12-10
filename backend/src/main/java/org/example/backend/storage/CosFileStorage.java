package org.example.backend.storage;

import com.qcloud.cos.COSClient;
import com.qcloud.cos.ClientConfig;
import com.qcloud.cos.auth.BasicCOSCredentials;
import com.qcloud.cos.auth.COSCredentials;
import com.qcloud.cos.exception.CosClientException;
import com.qcloud.cos.exception.CosServiceException;
import com.qcloud.cos.http.HttpMethodName;
import com.qcloud.cos.http.HttpProtocol;
import com.qcloud.cos.model.GeneratePresignedUrlRequest;
import com.qcloud.cos.model.ObjectMetadata;
import com.qcloud.cos.region.Region;
import org.example.backend.common.BizException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.InputStream;
import java.net.URL;
import java.util.Date;

/**
 * 腾讯云 COS 实现：文件经后端中转上传到私有存储桶，浏览器不直接访问 COS，
 * 因此存储桶无需配置跨域（CORS）规则，也不会向前端暴露密钥。
 *
 * 兼容旧数据：切换到 COS 之前入库的记录仍指向本地 uploads/ 目录，
 * open() 发现本地有文件时优先读本地，否则从 COS 拉取。
 */
public class CosFileStorage implements FileStorage {

    private static final Logger log = LoggerFactory.getLogger(CosFileStorage.class);

    private final COSClient cos;
    private final String bucket;
    private final String region;
    private final LocalFileStorage legacy;

    public CosFileStorage(StorageProperties.Cos props, LocalFileStorage legacy) {
        this.legacy = legacy;
        this.bucket = props.getBucket();
        this.region = props.getRegion();

        COSCredentials cred = new BasicCOSCredentials(props.getSecretId(), props.getSecretKey());
        ClientConfig cfg = new ClientConfig(new Region(props.getRegion()));
        cfg.setHttpProtocol(HttpProtocol.https);
        cfg.setConnectionTimeout(props.getConnectTimeoutMs());
        cfg.setSocketTimeout(props.getSocketTimeoutMs());
        this.cos = new COSClient(cred, cfg);
        log.info("COS 存储已初始化 bucket={} region={}", bucket, region);
    }

    @Override
    public void put(String key, InputStream in, long size, String contentType) {
        ObjectMetadata meta = new ObjectMetadata();
        meta.setContentLength(size);
        if (contentType != null && !contentType.isBlank()) {
            meta.setContentType(contentType);
        }
        try {
            cos.putObject(bucket, key, in, meta);
        } catch (CosServiceException e) {
            // COS 返回了明确错误：NoSuchBucket / SignatureDoesNotMatch / AccessDenied 等
            log.error("上传 COS 失败 key={} code={} requestId={}", key, e.getErrorCode(), e.getRequestId());
            throw new BizException(500, "上传到腾讯云 COS 失败：" + e.getErrorCode() + " - " + e.getErrorMessage());
        } catch (CosClientException e) {
            // 网络/超时等客户端侧异常
            log.error("上传 COS 异常 key={} : {}", key, e.toString());
            throw new BizException(500, "连接腾讯云 COS 失败：" + e.getMessage());
        }
    }

    @Override
    public InputStream open(String key) {
        // 切换 COS 前的历史文件仍留在本地磁盘
        if (legacy.exists(key)) {
            return legacy.open(key);
        }
        try {
            return cos.getObject(bucket, key).getObjectContent();
        } catch (CosServiceException e) {
            log.error("从 COS 读取失败 key={} code={} requestId={}", key, e.getErrorCode(), e.getRequestId());
            throw new BizException(500, "从 COS 读取文件失败：" + e.getErrorCode());
        } catch (CosClientException e) {
            log.error("从 COS 读取异常 key={} : {}", key, e.toString());
            throw new BizException(500, "连接腾讯云 COS 失败：" + e.getMessage());
        }
    }

    @Override
    public void delete(String key) {
        if (legacy.exists(key)) {
            legacy.delete(key);
            return;
        }
        try {
            cos.deleteObject(bucket, key);
        } catch (CosClientException e) {
            log.warn("删除 COS 对象失败 key={} : {}", key, e.toString());
        }
    }

    @Override
    public String type() {
        return "cos";
    }

    /** 生成私有对象的临时访问链接（默认 10 分钟），需要前端直链预览时可调用 */
    public URL presignedUrl(String key, int expireMinutes) {
        GeneratePresignedUrlRequest req = new GeneratePresignedUrlRequest(bucket, key, HttpMethodName.GET);
        req.setExpiration(new Date(System.currentTimeMillis() + expireMinutes * 60L * 1000));
        return cos.generatePresignedUrl(req);
    }

    /** 应用关闭时释放连接池 */
    public void shutdown() {
        if (cos != null) {
            cos.shutdown();
        }
    }
}
