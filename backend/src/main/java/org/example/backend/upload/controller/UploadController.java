package org.example.backend.upload.controller;

import org.example.backend.common.R;
import org.example.backend.security.LoginUser;
import org.example.backend.upload.dto.InitUploadRequest;
import org.example.backend.upload.dto.MergeUploadRequest;
import org.example.backend.upload.service.UploadService;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.util.Map;

/**
 * 分片上传接口：初始化（秒传/断点）→ 逐片上传（MD5 校验）→ 进度查询 → 合并重组。
 * 权限与成果提交一致：training:submit。
 */
@RestController
@RequestMapping("/api/upload")
public class UploadController {

    private final UploadService service;

    public UploadController(UploadService service) {
        this.service = service;
    }

    /** 初始化上传：秒传命中 / 断点续传 / 新建任务，返回已传分片序号 */
    @PreAuthorize("hasAuthority('training:submit')")
    @PostMapping("/init")
    public R<Map<String, Object>> init(@RequestBody InitUploadRequest req,
                                       @AuthenticationPrincipal LoginUser user) {
        return R.ok(service.init(req, user));
    }

    /** 上传单个分片：分片序号 + 分片 MD5 + 分片文件，校验失败返回 4091 要求重传该片 */
    @PreAuthorize("hasAuthority('training:submit')")
    @PostMapping("/chunk")
    public R<Map<String, Object>> chunk(@RequestParam String uploadId,
                                        @RequestParam int chunkIndex,
                                        @RequestParam String chunkMd5,
                                        @RequestParam("file") MultipartFile file,
                                        @AuthenticationPrincipal LoginUser user) {
        return R.ok(service.chunk(uploadId, chunkIndex, chunkMd5, file, user));
    }

    /** 查询断点进度：已传序号与分片总数 */
    @PreAuthorize("hasAuthority('training:submit')")
    @GetMapping("/progress")
    public R<Map<String, Object>> progress(@RequestParam String uploadId,
                                           @AuthenticationPrincipal LoginUser user) {
        return R.ok(service.progress(uploadId, user));
    }

    /** 合并分片：校验齐全后重组、整文件复核并入库触发 AI 初评 */
    @PreAuthorize("hasAuthority('training:submit')")
    @PostMapping("/merge")
    public R<Map<String, Object>> merge(@RequestBody MergeUploadRequest req,
                                        @AuthenticationPrincipal LoginUser user) {
        return R.ok(service.merge(req, user));
    }
}
