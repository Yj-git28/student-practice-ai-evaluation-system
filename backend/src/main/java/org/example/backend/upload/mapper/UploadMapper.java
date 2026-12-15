package org.example.backend.upload.mapper;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * 分片上传：任务主表 + 分片明细的持久化。
 *
 * 断点信息落 MySQL（重启不丢）；任务表以整文件 MD5 做秒传/去重，分片表记录每片校验值与落盘路径，
 * 断点续传时按表内已传索引跳过，合并时按序号升序重组。
 */
@Repository
public class UploadMapper {

    private static final String TASK_SELECT = """
            SELECT id, upload_id AS uploadId, file_md5 AS fileMd5, file_name AS fileName,
                   file_suffix AS fileSuffix, file_size AS fileSize, chunk_size AS chunkSize,
                   chunk_count AS chunkCount, status, training_id AS trainingId, student_id AS studentId,
                   stored_path AS storedPath, result_id AS resultId
            FROM upload_task
            """;

    private final JdbcClient jdbc;

    public UploadMapper(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** 新建上传任务（uploadId 由服务层生成的 UUID，作为业务主键） */
    public void insertTask(String uploadId, String fileMd5, String fileName, String fileSuffix,
                           long fileSize, int chunkSize, int chunkCount,
                           Long trainingId, Long studentId) {
        jdbc.sql("""
                INSERT INTO upload_task(upload_id, file_md5, file_name, file_suffix, file_size,
                                        chunk_size, chunk_count, status, training_id, student_id)
                VALUES (:uploadId, :fileMd5, :fileName, :fileSuffix, :fileSize,
                        :chunkSize, :chunkCount, 'UPLOADING', :trainingId, :studentId)
                """)
                .param("uploadId", uploadId)
                .param("fileMd5", fileMd5)
                .param("fileName", fileName)
                .param("fileSuffix", fileSuffix)
                .param("fileSize", fileSize)
                .param("chunkSize", chunkSize)
                .param("chunkCount", chunkCount)
                .param("trainingId", trainingId)
                .param("studentId", studentId)
                .update();
    }

    /** 按会话号 + 学生归属查任务（越权访问直接查不到） */
    public Optional<Map<String, Object>> findTask(String uploadId, Long studentId) {
        List<Map<String, Object>> rows = jdbc.sql(TASK_SELECT + " WHERE upload_id = :uploadId AND student_id = :studentId")
                .param("uploadId", uploadId)
                .param("studentId", studentId)
                .query()
                .listOfRows();
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.get(0));
    }

    /** 秒传命中：同一学生同一份文件已完成并入库 */
    public Optional<Map<String, Object>> findCompletedByMd5(String fileMd5, Long studentId) {
        List<Map<String, Object>> rows = jdbc.sql(TASK_SELECT + """
                WHERE file_md5 = :fileMd5 AND student_id = :studentId
                  AND status = 'COMPLETED' AND result_id IS NOT NULL
                """)
                .param("fileMd5", fileMd5)
                .param("studentId", studentId)
                .query()
                .listOfRows();
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.get(0));
    }

    /** 断点续传：同一学生同文件尚未完成（UPLOADING/FAILED），可复用该任务接着传 */
    public Optional<Map<String, Object>> findOngoingByMd5(String fileMd5, Long studentId) {
        List<Map<String, Object>> rows = jdbc.sql(TASK_SELECT + """
                WHERE file_md5 = :fileMd5 AND student_id = :studentId
                  AND status <> 'COMPLETED'
                """)
                .param("fileMd5", fileMd5)
                .param("studentId", studentId)
                .query()
                .listOfRows();
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.get(0));
    }

    /** 分片 upsert：同一任务同一序号重复提交时覆盖校验值、路径与状态 */
    public void upsertChunk(String uploadId, int chunkIndex, String chunkMd5, int chunkSize, String chunkPath) {
        jdbc.sql("""
                INSERT INTO upload_chunk(upload_id, chunk_index, chunk_md5, chunk_size, status, chunk_path)
                VALUES (:uploadId, :chunkIndex, :chunkMd5, :chunkSize, 'UPLOADED', :chunkPath)
                ON DUPLICATE KEY UPDATE
                    chunk_md5 = :chunkMd5, chunk_size = :chunkSize,
                    status = 'UPLOADED', chunk_path = :chunkPath
                """)
                .param("uploadId", uploadId)
                .param("chunkIndex", chunkIndex)
                .param("chunkMd5", chunkMd5)
                .param("chunkSize", chunkSize)
                .param("chunkPath", chunkPath)
                .update();
    }

    /** 分片校验失败：标记为 FAILED，等前端只重传这一片 */
    public void markChunkFailed(String uploadId, int chunkIndex) {
        jdbc.sql("UPDATE upload_chunk SET status = 'FAILED' WHERE upload_id = :uploadId AND chunk_index = :chunkIndex")
                .param("uploadId", uploadId)
                .param("chunkIndex", chunkIndex)
                .update();
    }

    /** 该任务全部分片明细（含状态/路径），合并时按序号排序重组 */
    public List<Map<String, Object>> selectChunks(String uploadId) {
        return jdbc.sql("""
                SELECT chunk_index AS chunkIndex, chunk_md5 AS chunkMd5, chunk_size AS chunkSize,
                       status, chunk_path AS chunkPath
                FROM upload_chunk WHERE upload_id = :uploadId
                ORDER BY chunk_index
                """)
                .param("uploadId", uploadId)
                .query()
                .listOfRows();
    }

    /** 已校验通过的分片序号集合，断点续传时前端据此跳过 */
    public List<Integer> selectUploadedIndexes(String uploadId) {
        return jdbc.sql("""
                SELECT chunk_index AS chunkIndex
                FROM upload_chunk
                WHERE upload_id = :uploadId AND status = 'UPLOADED'
                ORDER BY chunk_index
                """)
                .param("uploadId", uploadId)
                .query(Integer.class)
                .list();
    }

    /** 合并入库完成：回填最终路径与成果记录号 */
    public void completeTask(String uploadId, String storedPath, Long resultId) {
        jdbc.sql("""
                UPDATE upload_task
                SET status = 'COMPLETED', stored_path = :storedPath, result_id = :resultId
                WHERE upload_id = :uploadId
                """)
                .param("storedPath", storedPath)
                .param("resultId", resultId)
                .param("uploadId", uploadId)
                .update();
    }

    /** 校验/合并失败：任务置为 FAILED，等待重新上传 */
    public void failTask(String uploadId) {
        jdbc.sql("UPDATE upload_task SET status = 'FAILED' WHERE upload_id = :uploadId")
                .param("uploadId", uploadId)
                .update();
    }

    /** 合并成功后清理分片明细（临时文件由服务层删除） */
    public void deleteChunks(String uploadId) {
        jdbc.sql("DELETE FROM upload_chunk WHERE upload_id = :uploadId")
                .param("uploadId", uploadId)
                .update();
    }
}
