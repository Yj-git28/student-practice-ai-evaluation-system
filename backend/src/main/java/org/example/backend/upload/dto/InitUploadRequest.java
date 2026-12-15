package org.example.backend.upload.dto;

/**
 * 初始化分片上传入参：前端在切片前先上报整文件元信息，
 * 后端据此判断秒传命中、断点续传或新建任务。
 */
public class InitUploadRequest {

    private Long trainingId;
    private String fileName;
    private Long fileSize;
    private String fileMd5;
    private Integer chunkSize;
    private Integer chunkCount;

    public Long getTrainingId() { return trainingId; }
    public void setTrainingId(Long trainingId) { this.trainingId = trainingId; }

    public String getFileName() { return fileName; }
    public void setFileName(String fileName) { this.fileName = fileName; }

    public Long getFileSize() { return fileSize; }
    public void setFileSize(Long fileSize) { this.fileSize = fileSize; }

    public String getFileMd5() { return fileMd5; }
    public void setFileMd5(String fileMd5) { this.fileMd5 = fileMd5; }

    public Integer getChunkSize() { return chunkSize; }
    public void setChunkSize(Integer chunkSize) { this.chunkSize = chunkSize; }

    public Integer getChunkCount() { return chunkCount; }
    public void setChunkCount(Integer chunkCount) { this.chunkCount = chunkCount; }
}
