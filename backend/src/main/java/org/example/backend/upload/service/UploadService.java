package org.example.backend.upload.service;

import org.example.backend.common.BizException;
import org.example.backend.security.LoginUser;
import org.example.backend.security.upload.FileSecurityValidator;
import org.example.backend.training.mapper.TrainingResultMapper;
import org.example.backend.training.service.TrainingResultService;
import org.example.backend.upload.dto.InitUploadRequest;
import org.example.backend.upload.dto.MergeUploadRequest;
import org.example.backend.upload.mapper.UploadMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.time.YearMonth;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * 文件分片上传服务：
 *
 * 1. 分块损坏校验：每片前端算 MD5 随片上报，后端落盘前重算比对，不一致标记 FAILED 并只重传该片；
 *    合并后再对整文件做一次 MD5 复核兜底。
 * 2. 分片乱序重组：分片按序号落盘命名，不依赖到达顺序；合并时按序号升序逐片写出。
 * 3. 断点信息/秒传去重：任务与分片明细落 MySQL（重启不丢），整文件 MD5 作为秒传/去重键，
 *    续传时按表内已传序号跳过，已完成的同文件直接复用成果记录。
 */
@Service
public class UploadService {

    private static final Set<String> ALLOWED_SUFFIX =
            Set.of("pdf", "doc", "docx", "pptx", "jpg", "jpeg", "png");
    private static final long MAX_FILE_SIZE = 20L * 1024 * 1024;
    private static final DateTimeFormatter MONTH = DateTimeFormatter.ofPattern("yyyyMM");
    private static final Logger log = LoggerFactory.getLogger(UploadService.class);

    private final UploadMapper mapper;
    private final TrainingResultMapper resultMapper;
    private final TrainingResultService resultService;
    /** 与普通提交同一套文件安全校验：文件名净化 + 后缀白名单 + 合并后的文件头魔数 */
    private final FileSecurityValidator fileSecurityValidator;

    /** 上传根目录，可用 app.upload.dir 覆盖；默认项目目录下 uploads */
    @Value("${app.upload.dir:uploads}")
    private String uploadDir;

    public UploadService(UploadMapper mapper, TrainingResultMapper resultMapper,
                         TrainingResultService resultService,
                         FileSecurityValidator fileSecurityValidator) {
        this.mapper = mapper;
        this.resultMapper = resultMapper;
        this.resultService = resultService;
        this.fileSecurityValidator = fileSecurityValidator;
    }

    /**
     * 初始化上传：判断秒传命中 / 断点续传 / 新建任务。
     * 返回 uploadedChunks 为已校验通过的分片序号，前端据此跳过。
     */
    public Map<String, Object> init(InitUploadRequest req, LoginUser user) {
        if (req == null || req.getTrainingId() == null) {
            throw new BizException(4001, "缺少实训信息");
        }
        Integer status = resultMapper.trainingStatus(req.getTrainingId()).orElse(null);
        if (status == null || status != 1) {
            throw new BizException(4001, "实训不存在或未发布");
        }
        // 与普通提交一致：文件名先净化（剥路径、控制字符），再判后缀白名单
        String fileName = FileSecurityValidator.sanitizeFileName(req.getFileName());
        String suffix = FileSecurityValidator.suffixOf(fileName);
        if (!ALLOWED_SUFFIX.contains(suffix)) {
            throw new BizException(4002, "仅支持 pdf/doc/docx/pptx/jpg/jpeg/png 格式");
        }
        if (req.getFileSize() == null || req.getFileSize() <= 0) {
            throw new BizException(4002, "文件大小不能为空");
        }
        if (req.getFileSize() > MAX_FILE_SIZE) {
            throw new BizException(4002, "文件大小不能超过 20MB");
        }
        if (req.getChunkCount() == null || req.getChunkCount() < 1) {
            throw new BizException(4002, "分片数量不合法");
        }
        String md5 = normalizeMd5(req.getFileMd5());

        // 秒传：同一学生同一份文件已经提交过，直接复用成果记录，不再传分片
        var doneOpt = mapper.findCompletedByMd5(md5, user.getUserId());
        if (doneOpt.isPresent()) {
            Map<String, Object> done = doneOpt.get();
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("uploaded", true);
            out.put("resultId", done.get("resultId"));
            out.put("fileMd5", md5);
            out.put("fileName", fileName);
            out.put("chunkCount", done.get("chunkCount"));
            return out;
        }

        // 断点续传：上次没传完（UPLOADING/FAILED），复用同一任务，只补未传的片
        var ongoingOpt = mapper.findOngoingByMd5(md5, user.getUserId());
        if (ongoingOpt.isPresent()) {
            Map<String, Object> ongoing = ongoingOpt.get();
            String uploadId = String.valueOf(ongoing.get("uploadId"));
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("uploaded", false);
            out.put("uploadId", uploadId);
            out.put("chunkCount", ongoing.get("chunkCount"));
            out.put("uploadedChunks", mapper.selectUploadedIndexes(uploadId));
            return out;
        }

        // 新建任务：uploadId 用去横线 UUID 作为业务主键
        String uploadId = UUID.randomUUID().toString().replace("-", "");
        mapper.insertTask(uploadId, md5, fileName, suffix, req.getFileSize(),
                req.getChunkSize() == null ? 0 : req.getChunkSize(), req.getChunkCount(),
                req.getTrainingId(), user.getUserId());

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("uploaded", false);
        out.put("uploadId", uploadId);
        out.put("chunkCount", req.getChunkCount());
        out.put("uploadedChunks", new ArrayList<Integer>());
        return out;
    }

    /**
     * 接收一片分片：MD5 校验通过后落临时目录并登记明细；损坏则标记 FAILED 要求重传该片。
     */
    public Map<String, Object> chunk(String uploadId, int chunkIndex, String chunkMd5,
                                     MultipartFile file, LoginUser user) {
        Map<String, Object> task = requireTask(uploadId, user);
        if ("COMPLETED".equals(String.valueOf(task.get("status")))) {
            throw new BizException(4002, "文件已合并完成，无需重复上传分片");
        }
        if (file == null || file.isEmpty()) {
            throw new BizException(4001, "分片内容为空");
        }

        byte[] bytes;
        try {
            bytes = file.getBytes();
        } catch (IOException e) {
            throw new BizException(500, "分片读取失败：" + e.getMessage());
        }

        String actualMd5 = md5Hex(bytes);
        String expectMd5 = normalizeMd5(chunkMd5);
        if (!actualMd5.equals(expectMd5)) {
            // 内容损坏：只标记这一片，前端重传该片即可
            mapper.markChunkFailed(uploadId, chunkIndex);
            throw new BizException(4091, "分片 #" + chunkIndex + " 校验失败（内容损坏），请重传该分片");
        }

        Path chunkDir = chunkDir(uploadId);
        Path chunkFile = chunkDir.resolve(String.valueOf(chunkIndex));
        try {
            Files.createDirectories(chunkDir);
            Files.write(chunkFile, bytes, StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING);
        } catch (IOException e) {
            throw new BizException(500, "分片保存失败：" + e.getMessage());
        }
        mapper.upsertChunk(uploadId, chunkIndex, actualMd5, bytes.length,
                chunkFile.toAbsolutePath().normalize().toString());

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("chunkIndex", chunkIndex);
        out.put("status", "UPLOADED");
        return out;
    }

    /** 查询断点进度：已传序号 + 总数，供前端刷新/续传时拉取 */
    public Map<String, Object> progress(String uploadId, LoginUser user) {
        Map<String, Object> task = requireTask(uploadId, user);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("uploadId", uploadId);
        out.put("status", task.get("status"));
        out.put("chunkCount", task.get("chunkCount"));
        out.put("uploadedChunks", mapper.selectUploadedIndexes(uploadId));
        return out;
    }

    /**
     * 合并重组：校验分片齐全 → 按序号升序拼接 → 整文件 MD5 复核 → 入库并触发 AI 初评。
     */
    @Transactional(rollbackFor = Exception.class)
    public Map<String, Object> merge(MergeUploadRequest req, LoginUser user) {
        if (req == null || req.getUploadId() == null || req.getUploadId().isBlank()) {
            throw new BizException(4001, "缺少上传任务编号");
        }
        Map<String, Object> task = requireTask(req.getUploadId(), user);

        // 重复点击合并：已完成直接回填已有成果
        if ("COMPLETED".equals(String.valueOf(task.get("status")))) {
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("resultId", task.get("resultId"));
            out.put("aiStatus", "DONE");
            out.put("aiScore", null);
            out.put("aiComment", null);
            return out;
        }

        int chunkCount = ((Number) task.get("chunkCount")).intValue();
        List<Map<String, Object>> chunks = mapper.selectChunks(req.getUploadId());

        Set<Integer> uploaded = new HashSet<>();
        for (Map<String, Object> c : chunks) {
            if ("UPLOADED".equals(String.valueOf(c.get("status")))) {
                uploaded.add(((Number) c.get("chunkIndex")).intValue());
            }
        }
        List<Integer> missing = new ArrayList<>();
        for (int i = 0; i < chunkCount; i++) {
            if (!uploaded.contains(i)) {
                missing.add(i);
            }
        }
        if (!missing.isEmpty()) {
            throw new BizException(4092, "仍有分片未上传：" + missing + "，请补齐后再合并");
        }

        String suffix = String.valueOf(task.get("fileSuffix"));
        String fileName = String.valueOf(task.get("fileName"));
        String month = YearMonth.now().format(MONTH);
        String storedName = UUID.randomUUID().toString().replace("-", "") + "." + suffix;
        Path dir = Paths.get(uploadDir, month).toAbsolutePath().normalize();
        Path target = dir.resolve(storedName).normalize();
        // 二次防御：拼出来的路径必须仍在 uploadDir 之下
        if (!target.startsWith(dir)) {
            throw new BizException(4002, "非法的文件存储路径");
        }

        // 按序号升序流式拼接；分片到达顺序不影响最终结果
        try {
            Files.createDirectories(dir);
            try (OutputStream out = Files.newOutputStream(target, StandardOpenOption.CREATE,
                    StandardOpenOption.TRUNCATE_EXISTING)) {
                for (Map<String, Object> c : chunks) {
                    int index = ((Number) c.get("chunkIndex")).intValue();
                    Path part = Paths.get(String.valueOf(c.get("chunkPath")));
                    if (!Files.exists(part)) {
                        throw new BizException(4092, "分片 #" + index + " 临时文件缺失，请重传");
                    }
                    Files.copy(part, out);
                }
            }
        } catch (BizException e) {
            throw e;
        } catch (IOException e) {
            throw new BizException(500, "文件合并失败：" + e.getMessage());
        }

        // 整文件 MD5 复核：兜底防止分片丢失/损坏导致拼出坏文件
        String mergedMd5;
        try {
            mergedMd5 = md5Hex(Files.readAllBytes(target));
        } catch (IOException e) {
            throw new BizException(500, "合并文件校验失败：" + e.getMessage());
        }
        String expectMd5 = normalizeMd5(String.valueOf(task.get("fileMd5")));
        if (!mergedMd5.equals(expectMd5)) {
            deleteQuietly(target);
            mapper.failTask(req.getUploadId());
            throw new BizException(4093, "合并后文件校验不一致，可能分片丢失或损坏，请重新上传");
        }

        // 分片链路同样要做文件头校验：MD5 只能证明"和前端算的一致"，证明不了"这不是伪装的文件"
        try {
            fileSecurityValidator.verifyFileMagic(target, suffix);
        } catch (BizException e) {
            deleteQuietly(target);
            mapper.failTask(req.getUploadId());
            throw e;
        }

        String filePath = "uploads/" + month + "/" + storedName;
        // 复用既有入库 + AI 初评链路（MQ 投递或同步降级）
        Map<String, Object> scored = resultService.saveResultAndScore(
                Long.valueOf(String.valueOf(task.get("trainingId"))), user.getUserId(),
                user.getUsername(), fileName, filePath, suffix, target);
        Long resultId = ((Number) scored.get("resultId")).longValue();

        mapper.completeTask(req.getUploadId(), filePath, resultId);

        // 清理临时分片文件与明细
        deleteChunkDir(req.getUploadId());
        mapper.deleteChunks(req.getUploadId());

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("resultId", resultId);
        out.put("aiStatus", scored.get("aiStatus"));
        out.put("aiScore", scored.get("aiScore"));
        out.put("aiComment", scored.get("aiComment"));
        return out;
    }

    /** 校验任务存在且归属当前学生；越权/不存在统一按 4031 处理 */
    private Map<String, Object> requireTask(String uploadId, LoginUser user) {
        return mapper.findTask(uploadId, user.getUserId())
                .orElseThrow(() -> new BizException(4031, "上传任务不存在或无权操作"));
    }

    private Path chunkDir(String uploadId) {
        return Paths.get(uploadDir, "chunks", uploadId).toAbsolutePath().normalize();
    }

    private void deleteChunkDir(String uploadId) {
        Path dir = chunkDir(uploadId);
        try {
            if (!Files.exists(dir)) {
                return;
            }
            List<Path> parts = Files.list(dir).toList();
            for (Path p : parts) {
                deleteQuietly(p);
            }
            Files.deleteIfExists(dir);
        } catch (IOException e) {
            log.warn("清理分片临时目录失败 uploadId={} : {}", uploadId, e.toString());
        }
    }

    private void deleteQuietly(Path path) {
        try {
            Files.deleteIfExists(path);
        } catch (IOException ignored) {
            // 临时文件清理失败不阻断主流程，记录日志即可
        }
    }

    private static String md5Hex(byte[] bytes) {
        try {
            MessageDigest md = MessageDigest.getInstance("MD5");
            return HexFormat.of().formatHex(md.digest(bytes));
        } catch (Exception e) {
            throw new BizException(500, "摘要计算失败：" + e.getMessage());
        }
    }

    private static String normalizeMd5(String md5) {
        String text = md5 == null ? "" : md5.trim().toLowerCase(Locale.ROOT);
        if (text.isEmpty()) {
            throw new BizException(4002, "文件校验值不能为空");
        }
        return text;
    }
}
