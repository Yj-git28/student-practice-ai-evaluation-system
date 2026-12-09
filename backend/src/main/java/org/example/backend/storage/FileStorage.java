package org.example.backend.storage;

import java.io.InputStream;

/**
 * 文件存储抽象：本地磁盘（local）与腾讯云 COS（cos）两种实现，由 app.storage.type 切换。
 *
 * 存储键（key）统一形如 "{prefix}/{yyyyMM}/{uuid}.{suffix}"，直接作为 train_result.file_path 入库；
 * 本地实现把它解析为 app.upload.dir 下的相对路径，COS 实现把它当作对象键。
 */
public interface FileStorage {

    /** 保存文件；size 用于 COS 分块/断点校验，contentType 写入对象元数据 */
    void put(String key, InputStream in, long size, String contentType);

    /** 读取文件，调用方负责关闭返回的流 */
    InputStream open(String key);

    /** 删除文件（事务回滚时清理孤儿文件用） */
    void delete(String key);

    /** 当前存储类型：local / cos */
    String type();
}
