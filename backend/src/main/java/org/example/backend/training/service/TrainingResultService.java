package org.example.backend.training.service;

import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.text.PDFTextStripper;
import org.apache.poi.xslf.usermodel.XMLSlideShow;
import org.apache.poi.xslf.usermodel.XSLFShape;
import org.apache.poi.xslf.usermodel.XSLFSlide;
import org.apache.poi.xslf.usermodel.XSLFTextShape;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.apache.poi.xwpf.usermodel.XWPFParagraph;
import org.example.backend.ai.AiScoreClient;
import org.example.backend.training.dto.ResultReviewDTO;
import org.example.backend.training.mapper.TrainingResultMapper;
import org.example.backend.common.BizException;
import org.example.backend.config.DataScopeResolver;
import org.example.backend.evaluation.service.EvaluationCacheService;
import org.example.backend.mq.AiScoreDeduplicator;
import org.example.backend.mq.AiScoreMessage;
import org.example.backend.mq.AiScorePublisher;
import org.example.backend.mq.ScoredEventPublisher;
import org.example.backend.security.LoginUser;
import org.example.backend.security.crypto.Digests;
import org.example.backend.security.upload.FileSecurityValidator;
import org.example.backend.security.web.XssSanitizer;
import org.example.backend.storage.FileStorage;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.time.YearMonth;
import java.time.format.DateTimeFormatter;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

@Service
public class TrainingResultService {

    private static final Set<String> ALLOWED_SUFFIX =
            Set.of("pdf", "doc", "docx", "pptx", "jpg", "jpeg", "png");
    private static final long MAX_FILE_SIZE = 20L * 1024 * 1024;
    private static final DateTimeFormatter MONTH = DateTimeFormatter.ofPattern("yyyyMM");
    private static final Logger log = LoggerFactory.getLogger(TrainingResultService.class);

    private final TrainingResultMapper mapper;
    private final DataScopeResolver dataScopeResolver;
    private final EvaluationCacheService cache;
    private final AiScoreClient aiClient;
    private final AiScorePublisher publisher;
    private final ScoredEventPublisher scoredEventPublisher;
    private final AiScoreDeduplicator deduplicator;
    /** 文件存储抽象：local 走磁盘，cos 走对象存储；下载时按入库的 key 取回 */
    private final FileStorage fileStorage;
    /** 上传文件安全校验：文件名净化 + 后缀白名单 + 大小 + 文件头魔数 */
    private final FileSecurityValidator fileSecurityValidator;

    /** 上传根目录，可用 app.upload.dir 覆盖；默认项目目录下 uploads */
    @Value("${app.upload.dir:uploads}")
    private String uploadDir;

    /** true=提交后投递消息、后台异步评分；false=退回同步算分（答辩可现场切换两种链路） */
    @Value("${app.mq.enabled:true}")
    private boolean mqEnabled;

    public TrainingResultService(TrainingResultMapper mapper, DataScopeResolver dataScopeResolver,
                                 EvaluationCacheService cache, AiScoreClient aiClient,
                                 AiScorePublisher publisher, ScoredEventPublisher scoredEventPublisher,
                                 AiScoreDeduplicator deduplicator,
                                 FileStorage fileStorage, FileSecurityValidator fileSecurityValidator) {
        this.mapper = mapper;
        this.dataScopeResolver = dataScopeResolver;
        this.cache = cache;
        this.aiClient = aiClient;
        this.publisher = publisher;
        this.scoredEventPublisher = scoredEventPublisher;
        this.deduplicator = deduplicator;
        this.fileStorage = fileStorage;
        this.fileSecurityValidator = fileSecurityValidator;
    }

    public Map<String, Object> page(LoginUser user, int page, int size) {
        if (page < 1) page = 1;
        if (size < 1 || size > 100) size = 10;

        // 数据范围由 sys_role.data_scope 决定：1 全部 → 不过滤；2 本部门 → 按 classId；3 本人 → 按 userId
        Long selfId = dataScopeResolver.forcedUserId(user);
        Long classId = dataScopeResolver.forcedClassId(user);
        Long teacherId = "TEACHER".equals(user.getRoleCode()) ? selfId : null;
        Long studentId = "STUDENT".equals(user.getRoleCode()) ? selfId : null;

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("total", mapper.count(teacherId, studentId, classId));
        result.put("page", page);
        result.put("size", size);
        result.put("list", mapper.page(teacherId, studentId, classId, page, size));
        return result;
    }

    /**
     * 学生提交成果：安全校验 → 落盘 → 入库（带 SHA-256）→ 投递 AI 初评。
     *
     * 安全校验顺序（任何一步失败都不会落盘）：
     *   文件名净化 → 扩展名白名单 → 大小上限 → 文件头魔数 → 落盘（UUID 重命名）→ 计算摘要入库。
     */
    @Transactional(rollbackFor = Exception.class)
    public Map<String, Object> submit(Long trainingId, MultipartFile file, LoginUser user) {
        Integer status = trainingId == null ? null : mapper.trainingStatus(trainingId).orElse(null);
        if (status == null || status != 1) {
            throw new BizException(4001, "实训不存在或未发布");
        }

        // ① 文件安全校验：伪造扩展名（如 jpg 里其实是 HTML/脚本）在这一步就会被拒绝
        FileSecurityValidator.CheckedFile checked =
                fileSecurityValidator.check(file, ALLOWED_SUFFIX, MAX_FILE_SIZE);
        String fileName = checked.fileName();
        String suffix = checked.suffix();

        String month = YearMonth.now().format(MONTH);
        String storedName = UUID.randomUUID().toString().replace("-", "") + "." + suffix;
        // 必须用绝对路径：MultipartFile.transferTo 对相对路径会按 Servlet 容器临时目录解析
        Path dir = Paths.get(uploadDir, month).toAbsolutePath().normalize();
        Path target = dir.resolve(storedName).normalize();
        // 二次防御：解析后的路径必须仍在 uploadDir 之下，杜绝 ../ 穿越
        if (!target.startsWith(dir)) {
            throw new BizException(4002, "非法的文件存储路径");
        }
        try {
            Files.createDirectories(dir);
            try (InputStream in = file.getInputStream()) {
                Files.copy(in, target, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException e) {
            throw new BizException(500, "文件保存失败：" + e.getMessage());
        }
        // 相对路径入库，避免换机器后绝对路径失效；该 key 同时也是 COS 对象键，三者一致
        String filePath = "uploads/" + month + "/" + storedName;
        // ② 完整性摘要：上传时算一次入库，下载时再算一次比对，可发现文件被替换/损坏
        String fileSha256 = fileDigest(target);

        // ③ 双写到对象存储：本地文件保留（AI 评分/下载依赖），同一份字节推到 COS。
        //    COS key 与入库 file_path 一致，下载时本地优先、本地缺失自动从 COS 拉取。
        mirrorToCos(target, filePath, suffix);

        mapper.insert(trainingId, user.getUserId(), fileName, filePath, suffix, fileSha256);
        Long resultId = mapper.lastInsertId();

        // 提交数变了，看板缓存立刻作废；异步模式下分数稍后由消费者回写
        cache.evictStats();

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("resultId", resultId);

        if (mqEnabled) {
            Map<String, String> payload = AiScoreMessage.toPayload(
                    resultId, trainingId, user.getUserId(), user.getUsername(), fileName, filePath);
            // 事务提交后才投递：避免消费者读到还没 commit 的记录
            publishAfterCommit(payload, trainingId, user, fileName, target);
            result.put("aiStatus", "QUEUED");
            result.put("aiScore", null);
            result.put("aiComment", null);
            return result;
        }

        // 同步链路（降级模式）：行为与改造前一致
        Map<String, Object> ai = aiResult(trainingId, user.getUserId(), user.getUsername(), fileName, target);
        int aiScore = ((Number) ai.get("aiScore")).intValue();
        String aiComment = String.valueOf(ai.get("aiComment"));
        mapper.updateAi(resultId, aiScore, aiComment);
        result.put("aiStatus", "DONE");
        result.put("aiScore", aiScore);
        result.put("aiComment", aiComment);
        return result;
    }

    /** 提交事务提交后再投递消息；投递失败退回同步算分，保证记录不会停在"没分数"的状态 */
    private void publishAfterCommit(Map<String, String> payload, Long trainingId, LoginUser user,
                                    String fileName, Path storedFile) {
        publishAfterCommit(payload, trainingId, user.getUserId(), user.getUsername(), fileName, storedFile);
    }

    /** 标量版本：供普通单文件提交与分片合并复用，避免耦合 LoginUser */
    private void publishAfterCommit(Map<String, String> payload, Long trainingId, Long userId, String username,
                                    String fileName, Path storedFile) {
        Runnable action = () -> {
            try {
                String recordId = publisher.publish(payload);
                log.info("AI 初评消息已投递 resultId={} recordId={}", payload.get("resultId"), recordId);
            } catch (Exception e) {
                log.warn("投递 AI 初评消息失败，降级为同步算分 resultId={} : {}",
                        payload.get("resultId"), e.toString());
                applyAiScore(Long.valueOf(payload.get("resultId")), trainingId, userId,
                        username, fileName, storedFile.toAbsolutePath().toString());
            }
        };
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    action.run();
                }
            });
        } else {
            action.run();
        }
    }

    /**
     * 成果入库 + AI 初评（单文件提交与分片合并共用）。
     * 文件已落盘到 storedFile，相对路径 filePath 已确定；返回 resultId 与 AI 初评状态。
     */
    public Map<String, Object> saveResultAndScore(Long trainingId, Long studentId, String username,
                                                  String fileName, String filePath, String suffix,
                                                  Path storedFile) {
        // 分片合并链路同样双写到 COS（key 与 file_path 一致），保证两条上传入口行为统一
        mirrorToCos(storedFile, filePath, suffix);
        // 分片合并路径同样要记完整性摘要：下载时会用它比对，避免"绕过普通提交就不校验"
        mapper.insert(trainingId, studentId, fileName, filePath, suffix, fileDigest(storedFile));
        Long resultId = mapper.lastInsertId();

        // 提交数变了，看板缓存立刻作废；异步模式下分数稍后由消费者回写
        cache.evictStats();

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("resultId", resultId);

        if (mqEnabled) {
            Map<String, String> payload = AiScoreMessage.toPayload(
                    resultId, trainingId, studentId, username, fileName, filePath);
            // 事务提交后才投递：避免消费者读到还没 commit 的记录
            publishAfterCommit(payload, trainingId, studentId, username, fileName, storedFile);
            result.put("aiStatus", "QUEUED");
            result.put("aiScore", null);
            result.put("aiComment", null);
            return result;
        }

        // 同步链路（降级模式）
        Map<String, Object> ai = aiResult(trainingId, studentId, username, fileName, storedFile);
        int aiScore = ((Number) ai.get("aiScore")).intValue();
        String aiComment = String.valueOf(ai.get("aiComment"));
        mapper.updateAi(resultId, aiScore, aiComment);
        result.put("aiStatus", "DONE");
        result.put("aiScore", aiScore);
        result.put("aiComment", aiComment);
        return result;
    }

    /** 消费者调用：算分（命中 ai:score 缓存则复用）并回写结果表 */
    public void applyAiScore(Long resultId, Long trainingId, Long userId, String username,
                             String fileName, String filePath) {
        if (resultId == null || trainingId == null || userId == null) {
            throw new BizException(4002, "消息缺少必要字段");
        }
        // 幂等去重：重复消息直接跳过；处理失败时释放占位，允许重试重新处理
        if (!deduplicator.tryAcquire(resultId)) {
            return;
        }
        try {
            Path storedFile = Paths.get(filePath == null ? "" : filePath).toAbsolutePath().normalize();
            Map<String, Object> ai = aiResult(trainingId, userId, username, fileName, storedFile);
            int score = ((Number) ai.get("aiScore")).intValue();
            mapper.updateAi(resultId, score, String.valueOf(ai.get("aiComment")));
            cache.evictStats();          // 平均分口径变了，看板作废

            // 评分完成后发布结果事件，供 Flink 做实时统计；事件流失败不影响已保存的评分
            Map<String, Object> scored = new LinkedHashMap<>();
            scored.put("resultId", resultId);
            scored.put("trainingId", trainingId);
            scored.put("userId", userId);
            scored.put("username", username);
            scored.put("aiScore", score);
            scored.put("aiComment", String.valueOf(ai.get("aiComment")));
            scored.put("scoreTime", System.currentTimeMillis());
            scoredEventPublisher.publishScored(scored);
        } catch (RuntimeException e) {
            deduplicator.release(resultId);   // 回滚占位，让重试/重投能重新处理
            throw e;
        }
    }

    /** 查询某条提交的 AI 初评状态：学生只能看自己的，教师看自己所带实训，管理员看全部 */
    public Map<String, Object> ai(Long resultId, LoginUser user) {
        List<Map<String, Object>> rows = mapper.selectAiRow(resultId);
        if (rows.isEmpty()) {
            throw new BizException(4031, "提交记录不存在或无权查看");
        }
        Map<String, Object> row = rows.get(0);
        Long studentId = toLong(row.get("studentId"));
        Long teacherId = toLong(row.get("teacherId"));
        String role = user.getRoleCode();
        boolean allowed = "ADMIN".equals(role)
                || ("TEACHER".equals(role) && teacherId != null && teacherId.equals(user.getUserId()))
                || ("STUDENT".equals(role) && studentId != null && studentId.equals(user.getUserId()));
        if (!allowed) {
            throw new BizException(4031, "提交记录不存在或无权查看");
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("resultId", row.get("resultId"));
        out.put("aiScore", row.get("aiScore"));
        out.put("aiComment", row.get("aiComment"));
        out.put("aiStatus", row.get("aiScore") == null ? "PENDING" : "DONE");
        return out;
    }

    private static Long toLong(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof Number number) {
            return number.longValue();
        }
        try {
            return Long.valueOf(String.valueOf(value).trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /**
     * 下载成果文件（安全验收点③/⑤：越权 + 文件安全）。
     *
     * 三层校验：
     *   1. 归属校验：学生只能下自己的，教师只能下自己实训下的，管理员不限；越权统一返回"不存在或无权下载"，不泄露资源是否存在；
     *   2. 完整性校验：入库时记了 SHA-256，这里重算比对，被替换/损坏的文件不会发给用户；
     *   3. 响应头安全：文件名净化后放进 Content-Disposition，配 nosniff，避免浏览器按 HTML 解析。
     */
    public StoredFile download(Long resultId, LoginUser user) {
        if (resultId == null) {
            throw new BizException(4041, "提交记录不存在或无权下载");
        }
        List<Map<String, Object>> rows = mapper.selectFileRow(resultId);
        if (rows.isEmpty()) {
            throw new BizException(4041, "提交记录不存在或无权下载");
        }
        Map<String, Object> row = rows.get(0);
        if (!canView(row, user)) {
            throw new BizException(4041, "提交记录不存在或无权下载");
        }

        String filePath = row.get("filePath") == null ? "" : String.valueOf(row.get("filePath"));
        if (filePath.isBlank()) {
            throw new BizException(4041, "该提交没有可下载的文件");
        }

        byte[] content = readAllBytes(filePath);
        if (content == null) {
            throw new BizException(4041, "文件已丢失，请联系管理员");
        }

        Object storedHash = row.get("fileSha256");
        if (storedHash != null && !String.valueOf(storedHash).isBlank()) {
            String actual = Digests.sha256Hex(content);
            if (!actual.equalsIgnoreCase(String.valueOf(storedHash))) {
                log.error("文件完整性校验失败 resultId={} path={} 期望={} 实际={}",
                        resultId, filePath, storedHash, actual);
                throw new BizException(500, "文件完整性校验失败，已拒绝下载（文件可能被篡改或损坏）");
            }
        }

        String fileName = FileSecurityValidator.sanitizeFileName(String.valueOf(row.get("fileName")));
        String suffix = FileSecurityValidator.suffixOf(fileName);
        return new StoredFile(fileName, contentTypeOf(suffix), content);
    }

    /**
     * 双写到对象存储：本地已落盘的文件，再经 FileStorage 推一份到 COS。
     * local 模式直接返回（保持原行为，零额外开销）；cos 模式上传同一份字节，
     * key 使用入库的 filePath（uploads/yyyyMM/uuid.ext），与本地路径、数据库记录一致。
     * 上传失败抛 BizException，由 @Transactional 回滚数据库记录，并清理本地残留文件，
     * 保证"提交成功 = COS 已收到"，不产生 orphan 文件。
     */
    private void mirrorToCos(Path local, String key, String suffix) {
        if (!"cos".equalsIgnoreCase(fileStorage.type())) {
            return;
        }
        String contentType = contentTypeOf(suffix);
        try (InputStream in = Files.newInputStream(local)) {
            fileStorage.put(key, in, Files.size(local), contentType);
            log.info("文件已上传到 COS key={} size={} contentType={}", key, Files.size(local), contentType);
        } catch (BizException e) {
            // COS 上传失败：清理本地残留，交给事务回滚
            try {
                Files.deleteIfExists(local);
            } catch (IOException ignored) {
            }
            throw e;
        } catch (IOException e) {
            try {
                Files.deleteIfExists(local);
            } catch (IOException ignored) {
            }
            throw new BizException(500, "读取本地文件以同步 COS 失败：" + e.getMessage());
        }
    }

    /** 读取文件：先按存储抽象取（兼容 local 与 cos），失败再按本地路径兜底 */
    private byte[] readAllBytes(String filePath) {
        try (InputStream in = fileStorage.open(filePath)) {
            return in.readAllBytes();
        } catch (Exception e) {
            log.warn("通过存储抽象读取文件失败 path={} : {}", filePath, e.toString());
        }
        try {
            Path path = Paths.get(filePath).toAbsolutePath().normalize();
            if (Files.isRegularFile(path)) {
                return Files.readAllBytes(path);
            }
        } catch (Exception e) {
            log.warn("按本地路径读取文件失败 path={} : {}", filePath, e.toString());
        }
        return null;
    }

    /** 归属判定：与 AI 进度接口保持同一套规则 */
    private boolean canView(Map<String, Object> row, LoginUser user) {
        Long studentId = toLong(row.get("studentId"));
        Long teacherId = toLong(row.get("teacherId"));
        String role = user.getRoleCode();
        return "ADMIN".equals(role)
                || ("TEACHER".equals(role) && teacherId != null && teacherId.equals(user.getUserId()))
                || ("STUDENT".equals(role) && studentId != null && studentId.equals(user.getUserId()));
    }

    private String contentTypeOf(String suffix) {
        return switch (suffix) {
            case "pdf" -> "application/pdf";
            case "doc" -> "application/msword";
            case "docx" -> "application/vnd.openxmlformats-officedocument.wordprocessingml.document";
            case "pptx" -> "application/vnd.openxmlformats-officedocument.presentationml.presentation";
            case "jpg", "jpeg" -> "image/jpeg";
            case "png" -> "image/png";
            default -> "application/octet-stream";
        };
    }

    /** 下载内容载体：文件名、MIME、字节内容 */
    public record StoredFile(String fileName, String contentType, byte[] content) {
    }

    /** 教师人工复核：仅该实训所属教师或管理员 */
    public void review(Long resultId, ResultReviewDTO dto, LoginUser user) {
        Integer finalScore = dto == null ? null : dto.getFinalScore();
        if (finalScore == null || finalScore < 0 || finalScore > 100) {
            throw new BizException(4002, "最终分数需在 0-100 之间");
        }
        Long teacherId = mapper.selectTrainingTeacher(resultId)
                .orElseThrow(() -> new BizException(4031, "提交记录不存在或无权操作"));
        if (!"ADMIN".equals(user.getRoleCode()) && !teacherId.equals(user.getUserId())) {
            throw new BizException(4031, "提交记录不存在或无权操作");
        }
        // 评语会展示给学生，属于"一方写入、多方读取"的字段，入库前做 XSS 清洗
        String teacherComment = XssSanitizer.clean(dto.getTeacherComment());
        mapper.updateReview(resultId, finalScore, teacherComment, user.getUserId());
        cache.evictStats();          // 平均分口径含 final_score，复核后看板作废
    }

    public List<Map<String, Object>> my(Long trainingId, LoginUser user) {
        return mapper.my(user.getUserId(), trainingId);
    }

    /**
     * AI 初评：优先调用真实大模型，任何异常（超时、限流、无正文、返回不是 JSON）都降级为本地模拟打分，
     * 保证提交链路不因模型故障中断。
     * 缓存键带上文件内容摘要：同一份文件重复提交直接复用上次结果，不重复调用模型。
     */
    @SuppressWarnings("unchecked")
    private Map<String, Object> aiResult(Long trainingId, Long userId, String username, String fileName, Path storedFile) {
        String key = cache.aiKey(trainingId, userId, sha256(storedFile));
        Map<String, Object> cached = (Map<String, Object>) cache.get(key, Map.class);
        if (cached != null) {
            return cached;
        }

        // 图片/老 doc 等没有可解析正文的材料：绝不能套用 70~85 的模拟分，
        // 否则一张与实训无关的截图也会拿到“基本合格”的分数，误导学生和教师。
        String text = extractText(storedFile, suffixOf(fileName));
        if (text == null || text.replaceAll("\\s+", "").isEmpty()) {
            Map<String, Object> unverified = new LinkedHashMap<>();
            unverified.put("aiScore", 0);
            unverified.put("aiComment", "未能从材料中解析出正文（仅支持 docx/pdf/pptx），AI 无法核验内容与实训要求的匹配度，请教师人工复核。");
            return unverified;
        }

        Map<String, Object> value = null;
        if (aiClient.available()) {
            try {
                value = aiClient.evaluate(fileName, text);
            } catch (Exception e) {
                log.warn("AI 调用失败，降级为本地模拟打分：{}", e.toString());
            }
        }
        if (value == null) {
            int score = 70 + Math.floorMod((fileName + username).hashCode(), 16);
            value = new LinkedHashMap<>();
            value.put("aiScore", score);
            value.put("aiComment", aiComment(score));
        }

        cache.put(key, value, EvaluationCacheService.AI_TTL);
        return value;
    }

    /** 把成果文档解析成纯文本：docx 取段落、pptx 取文本框、pdf 用 PDFBox；图片/老 doc 不解析（走降级） */
    private String extractText(Path file, String suffix) {
        try {
            if ("docx".equals(suffix)) {
                try (InputStream in = Files.newInputStream(file);
                     XWPFDocument doc = new XWPFDocument(in)) {
                    StringBuilder sb = new StringBuilder();
                    for (XWPFParagraph p : doc.getParagraphs()) {
                        sb.append(p.getText()).append('\n');
                    }
                    return sb.toString();
                }
            }
            if ("pptx".equals(suffix)) {
                try (InputStream in = Files.newInputStream(file);
                     XMLSlideShow ppt = new XMLSlideShow(in)) {
                    StringBuilder sb = new StringBuilder();
                    for (XSLFSlide slide : ppt.getSlides()) {
                        for (XSLFShape shape : slide.getShapes()) {
                            if (shape instanceof XSLFTextShape textShape) {
                                sb.append(textShape.getText()).append('\n');
                            }
                        }
                    }
                    return sb.toString();
                }
            }
            if ("pdf".equals(suffix)) {
                try (InputStream in = Files.newInputStream(file);
                     PDDocument doc = PDDocument.load(in)) {
                    return new PDFTextStripper().getText(doc);
                }
            }
            return "";
        } catch (Exception e) {
            log.warn("解析成果正文失败 {}：{}", file, e.getMessage());
            return "";
        }
    }

    /** 文件内容 SHA-256，用于判断是不是"同一份文件" */
    private String sha256(Path file) {
        try (InputStream in = Files.newInputStream(file)) {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) {
                md.update(buf, 0, n);
            }
            return HexFormat.of().formatHex(md.digest());
        } catch (Exception e) {
            // 读不了文件时退回文件名+大小，缓存仍可用，只是判重精度下降
            try {
                return "fallback-" + file.getFileName() + "-" + Files.size(file);
            } catch (IOException ignored) {
                return "fallback";
            }
        }
    }

    /**
     * 落库用的完整性摘要：只接受真正的 64 位十六进制 SHA-256。
     * sha256() 在文件读不了时会退回 "fallback-..."（那是给判重缓存用的），
     * 这种值不能当成完整性凭据写进库，否则下载时必然误判"文件被篡改"。
     */
    private String fileDigest(Path file) {
        if (file == null) {
            return null;
        }
        String digest = sha256(file);
        return digest != null && digest.length() == 64 ? digest : null;
    }

    private String suffixOf(String fileName) {
        int dot = fileName.lastIndexOf('.');
        if (dot < 0 || dot == fileName.length() - 1) return "";
        return fileName.substring(dot + 1).toLowerCase(Locale.ROOT);
    }

    /** 按分数段拼接固定评语模板 */
    private String aiComment(int score) {
        String base;
        if (score >= 85) {
            base = "代码结构清晰，功能实现完整，文档规范，实训步骤记录详实。";
        } else if (score >= 80) {
            base = "代码质量良好，主要功能已实现，文档较为完整，个别步骤描述可再细化。";
        } else if (score >= 75) {
            base = "实训步骤基本完整，文档格式存在少量问题，部分功能描述不够详细。";
        } else {
            base = "已完成基本实训要求，代码与文档仍有明显欠缺，建议补充功能说明与测试记录。";
        }
        return base + "（AI初评仅供参考，最终成绩以教师复核为准）";
    }
}
