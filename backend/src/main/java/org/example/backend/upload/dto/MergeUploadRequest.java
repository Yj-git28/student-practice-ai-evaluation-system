package org.example.backend.upload.dto;

/**
 * 合并分片入参：前端传完所有片后请求合并，
 * 后端校验分片齐全、重组文件并复核整文件 MD5。
 */
public class MergeUploadRequest {

    private String uploadId;
    private String fileMd5;

    public String getUploadId() { return uploadId; }
    public void setUploadId(String uploadId) { this.uploadId = uploadId; }

    public String getFileMd5() { return fileMd5; }
    public void setFileMd5(String fileMd5) { this.fileMd5 = fileMd5; }
}
