package org.example.backend.security.crypto;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;

/** 摘要与掩码工具：文件完整性摘要、日志/接口脱敏都用这里，避免各写一套 */
public final class Digests {

    private Digests() {
    }

    public static String sha256Hex(byte[] data) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(md.digest(data));
        } catch (Exception e) {
            throw new IllegalStateException("SHA-256 不可用", e);
        }
    }

    public static String sha256Hex(String text) {
        return sha256Hex(text == null ? new byte[0] : text.getBytes(StandardCharsets.UTF_8));
    }

    /**
     * 掩码：保留前 head 位与后 tail 位，中间用 **** 代替。
     * 例：sk-abcdefghijklmn → sk-a****klmn。太短的值整体打码，避免"掩码等于明文"。
     */
    public static String mask(String value, int head, int tail) {
        if (value == null || value.isBlank()) {
            return "";
        }
        String text = value.trim();
        if (text.length() <= head + tail) {
            return "****";
        }
        return text.substring(0, head) + "****" + text.substring(text.length() - tail);
    }

    /** 判断一个值是不是"已经打过码"的，防止把掩码当新值存回去 */
    public static boolean isMasked(String value) {
        return value != null && value.contains("****");
    }
}
