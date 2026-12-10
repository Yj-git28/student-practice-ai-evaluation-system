package org.example.backend.storage;

import org.example.backend.common.BizException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;

/**
 * 本地磁盘实现：文件落在 {app.upload.dir}/{yyyyMM}/{uuid}.{suffix}。
 *
 * 兼容旧数据：改造前入库的 file_path 形如 "uploads/202612/xxx.pdf"（相对项目根目录），
 * open() 遇到这种键仍按旧规则解析，保证历史提交记录的 AI 评分链路不受影响。
 */
public class LocalFileStorage implements FileStorage {

    private static final Logger log = LoggerFactory.getLogger(LocalFileStorage.class);
    private static final String LEGACY_PREFIX = "uploads/";

    private final String uploadDir;

    public LocalFileStorage(@Value("${app.upload.dir:uploads}") String uploadDir) {
        this.uploadDir = uploadDir;
    }

    @Override
    public void put(String key, InputStream in, long size, String contentType) {
        Path target = resolve(key);
        try {
            Files.createDirectories(target.getParent());
            Files.copy(in, target, StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException e) {
            throw new BizException(500, "文件保存到本地磁盘失败：" + e.getMessage());
        }
    }

    @Override
    public InputStream open(String key) {
        Path path = resolve(key);
        try {
            return Files.newInputStream(path);
        } catch (IOException e) {
            throw new BizException(500, "读取本地文件失败：" + key + "（" + e.getMessage() + "）");
        }
    }

    @Override
    public void delete(String key) {
        try {
            Files.deleteIfExists(resolve(key));
        } catch (IOException e) {
            log.warn("删除本地文件失败 key={} : {}", key, e.toString());
        }
    }

    @Override
    public String type() {
        return "local";
    }

    /** 判断该键在本地是否存在（COS 实现迁移旧数据时用） */
    public boolean exists(String key) {
        return Files.isRegularFile(resolve(key));
    }

    private Path resolve(String key) {
        if (key == null || key.isBlank()) {
            throw new BizException(500, "文件存储键为空");
        }
        if (key.startsWith(LEGACY_PREFIX)) {
            // 旧数据：相对项目根目录
            return Paths.get(key).toAbsolutePath().normalize();
        }
        // 新数据：相对 app.upload.dir
        return Paths.get(uploadDir).toAbsolutePath().normalize().resolve(key).normalize();
    }
}
