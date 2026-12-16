package org.example.backend.security.upload;

import org.example.backend.common.BizException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 上传文件安全校验（安全验收点③：传输/文件安全校验）。
 *
 * 为什么光校验扩展名不够：
 *   浏览器上报的文件名和 Content-Type 完全由客户端控制，攻击者把 webshell 改名成 .jpg 就能过白名单。
 *   真正的类型只能看文件头（魔数）。这里对每个白名单扩展名要求"文件头必须匹配"，
 *   名字是 .pdf 但内容其实是 ZIP/HTML 的请求会被直接拒绝，并返回明确原因（论文里可写成"伪造类型上传"案例）。
 *
 * 校验链：文件名净化 → 扩展名白名单 → 大小上限 → 文件头魔数 → （落盘后）SHA-256 摘要入库用于完整性校验
 */
@Component
public class FileSecurityValidator {

    /** 扩展名 → 允许的文件头类型 */
    private static final Map<String, FileSignature> SIGNATURES = new LinkedHashMap<>();

    static {
        SIGNATURES.put("pdf", new FileSignature("PDF 文档", new byte[]{'%', 'P', 'D', 'F', '-'}));
        SIGNATURES.put("doc", new FileSignature("Word 97-2003 文档",
                new byte[]{(byte) 0xD0, (byte) 0xCF, 0x11, (byte) 0xE0, (byte) 0xA1, (byte) 0xB1, 0x1A, (byte) 0xE1}));
        SIGNATURES.put("docx", new FileSignature("Word 文档（OOXML）", new byte[]{'P', 'K', 0x03, 0x04}));
        SIGNATURES.put("pptx", new FileSignature("PowerPoint 文档（OOXML）", new byte[]{'P', 'K', 0x03, 0x04}));
        SIGNATURES.put("xlsx", new FileSignature("Excel 文档（OOXML）", new byte[]{'P', 'K', 0x03, 0x04}));
        SIGNATURES.put("jpg", new FileSignature("JPEG 图片", new byte[]{(byte) 0xFF, (byte) 0xD8, (byte) 0xFF}));
        SIGNATURES.put("jpeg", new FileSignature("JPEG 图片", new byte[]{(byte) 0xFF, (byte) 0xD8, (byte) 0xFF}));
        SIGNATURES.put("png", new FileSignature("PNG 图片",
                new byte[]{(byte) 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A}));
        SIGNATURES.put("zip", new FileSignature("ZIP 压缩包", new byte[]{'P', 'K', 0x03, 0x04}));
    }

    private static final int MAX_NAME_LENGTH = 200;

    /** 是否强制校验文件头；默认 true，只有做"绕过演示"时才关掉 */
    @Value("${app.security.upload.enforce-magic:true}")
    private boolean enforceMagic = true;

    /**
     * 校验并返回净化后的文件名与扩展名。
     *
     * @param file            上传文件
     * @param allowedSuffixes 后缀白名单（小写，不含点）
     * @param maxBytes        大小上限
     */
    public CheckedFile check(MultipartFile file, Set<String> allowedSuffixes, long maxBytes) {
        if (file == null || file.isEmpty()) {
            throw new BizException(4001, "请选择要提交的文件");
        }
        if (file.getSize() <= 0) {
            throw new BizException(4001, "文件内容为空");
        }
        if (maxBytes > 0 && file.getSize() > maxBytes) {
            throw new BizException(4002, "文件大小不能超过 " + (maxBytes / 1024 / 1024) + "MB");
        }

        String safeName = sanitizeFileName(file.getOriginalFilename());
        String suffix = suffixOf(safeName);
        if (suffix.isEmpty() || !allowedSuffixes.contains(suffix)) {
            throw new BizException(4002, "仅支持 " + String.join("/", allowedSuffixes) + " 格式");
        }

        if (enforceMagic) {
            verifyMagic(file, suffix);
        }
        return new CheckedFile(safeName, suffix);
    }

    /** 校验文件头魔数，防止"改扩展名"的伪造上传 */
    private void verifyMagic(MultipartFile file, String suffix) {
        byte[] head = new byte[magicOf(suffix).length];
        int read;
        try (InputStream in = file.getInputStream()) {
            read = in.readNBytes(head, 0, head.length);
        } catch (IOException e) {
            throw new BizException(500, "读取上传文件失败：" + e.getMessage());
        }
        assertMagic(head, read, suffix);
    }

    /**
     * 校验磁盘上已存在文件的文件头 —— 分片上传合并后的整文件用这条路，
     * 否则"分片绕过普通提交"就能把伪造类型的文件塞进成果库。
     */
    public void verifyFileMagic(Path file, String suffix) {
        if (!enforceMagic || file == null) {
            return;
        }
        byte[] head = new byte[magicOf(suffix).length];
        int read;
        try (InputStream in = Files.newInputStream(file)) {
            read = in.readNBytes(head, 0, head.length);
        } catch (IOException e) {
            throw new BizException(500, "读取合并文件失败：" + e.getMessage());
        }
        assertMagic(head, read, suffix);
    }

    private byte[] magicOf(String suffix) {
        FileSignature signature = SIGNATURES.get(suffix);
        if (signature == null) {
            // 白名单里有、但没有登记文件头的类型：宁可拒绝，也不放行未知格式
            throw new BizException(4002, "该文件类型未开放上传：" + suffix);
        }
        return signature.magic();
    }

    private void assertMagic(byte[] head, int read, String suffix) {
        FileSignature expected = SIGNATURES.get(suffix);
        if (read < head.length || !startsWith(head, expected.magic())) {
            throw new BizException(4002,
                    "文件内容与扩展名不符（." + suffix + " 应为 " + expected.name() + "），已拒绝疑似伪造类型的上传");
        }
    }

    public boolean isEnforceMagic() {
        return enforceMagic;
    }

    private static boolean startsWith(byte[] data, byte[] prefix) {
        for (int i = 0; i < prefix.length; i++) {
            if (data[i] != prefix[i]) {
                return false;
            }
        }
        return true;
    }

    /**
     * 文件名净化：
     *   1. 去掉客户端可能带上的路径（Windows 反斜杠 / Unix 斜杠），只保留最后一段；
     *   2. 去掉控制字符、引号、尖括号、竖线等会污染响应头/日志的字符；
     *   3. 限制长度，避免超长文件名撑爆列或响应头。
     * 注意：落盘永远用 UUID 重命名，原文件名只用于展示与下载时的 Content-Disposition。
     */
    public static String sanitizeFileName(String original) {
        if (original == null) {
            return "未命名文件";
        }
        String text = original.replace('\\', '/');
        int slash = text.lastIndexOf('/');
        if (slash >= 0) {
            text = text.substring(slash + 1);
        }
        text = text.replaceAll("[\\p{Cntrl}\"<>|:*?]", "").trim();
        while (text.startsWith(".")) {
            text = text.substring(1);
        }
        if (text.length() > MAX_NAME_LENGTH) {
            text = text.substring(text.length() - MAX_NAME_LENGTH);
        }
        return text.isBlank() ? "未命名文件" : text;
    }

    public static String suffixOf(String fileName) {
        if (fileName == null) {
            return "";
        }
        int dot = fileName.lastIndexOf('.');
        if (dot < 0 || dot == fileName.length() - 1) {
            return "";
        }
        return fileName.substring(dot + 1).toLowerCase(Locale.ROOT);
    }

    /** 校验结果 */
    public record CheckedFile(String fileName, String suffix) {
    }

    /** 一种文件类型允许的文件头 */
    private record FileSignature(String name, byte[] magic) {
    }
}
