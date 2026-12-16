package org.example.backend.security.web;

import java.util.regex.Pattern;

/**
 * XSS 输入清洗（安全验收点⑤：XSS 的服务端校验）。
 *
 * 先明确一件事：XSS 的主防线是"输出编码"，本项目前端是 Vue 的 {{ }} 插值，默认就会转义，
 * 真正危险的只有 v-html（已核查：GlobalSearch 的 highlightText 先 escapeHtml 再拼 em 标签）。
 *
 * 那服务端还要做什么？做"危险构造剥离"，把攻击载荷在他落库之前就打掉，
 * 这样即使将来某个页面误用了 v-html，库里也没有可执行的脚本。所以这里：
 *   - 剥掉 <script>/<iframe>/<style> 等可执行标签及其内容；
 *   - 剥掉 onerror= / onload= 这类事件属性；
 *   - 剥掉 javascript: / data:text/html / vbscript: 这类伪协议。
 *
 * 刻意不做"全量 HTML 转义"：库里存 &lt;b&gt; 会让前端的二次转义把符号原样显示出来（用户看到乱码），
 * 属于用错误的方式解决问题 —— 转义是"渲染时"的事，不是"入库时"的事。
 */
public final class XssSanitizer {

    /** 可执行标签：连同内容一起删除 */
    private static final Pattern SCRIPT_LIKE = Pattern.compile(
            "(?is)<\\s*(script|style|iframe|object|embed|link|meta|base|form)\\b[^>]*>.*?<\\s*/\\s*\\1\\s*>");
    /** 自闭合/无内容的可执行标签 */
    private static final Pattern SELF_CLOSING_DANGEROUS = Pattern.compile(
            "(?is)<\\s*/?\\s*(script|style|iframe|object|embed|link|meta|base|form)\\b[^>]*>");
    /** 事件属性：onerror=、onload=、onclick= … */
    private static final Pattern EVENT_HANDLER = Pattern.compile(
            "(?i)\\son[a-z]+\\s*=\\s*(\"[^\"]*\"|'[^']*'|[^\\s>]+)");
    /** 伪协议 */
    private static final Pattern DANGEROUS_SCHEME = Pattern.compile(
            "(?i)(javascript|vbscript|data)\\s*:\\s*(text/html|text/javascript|application/javascript|image/svg\\+xml)?");

    private XssSanitizer() {
    }

    /** 清洗用户可控文本；null 原样返回，空串不变 */
    public static String clean(String text) {
        if (text == null || text.isEmpty()) {
            return text;
        }
        String result = text;
        // 反复剥离，直到不再变化：防止 "scri<script>pt" 这类嵌套构造一次过滤后重新拼出载荷
        for (int i = 0; i < 5; i++) {
            String before = result;
            result = SCRIPT_LIKE.matcher(result).replaceAll("");
            result = SELF_CLOSING_DANGEROUS.matcher(result).replaceAll("");
            result = EVENT_HANDLER.matcher(result).replaceAll("");
            result = DANGEROUS_SCHEME.matcher(result).replaceAll("");
            if (before.equals(result)) {
                break;
            }
        }
        return result;
    }

    /** 需要把内容渲染成 HTML 时用的全量转义（与前端 escapeHtml 等价） */
    public static String escapeHtml(String text) {
        if (text == null) {
            return null;
        }
        return text.replace("&", "&amp;")
                .replace("<", "&lt;")
                .replace(">", "&gt;")
                .replace("\"", "&quot;")
                .replace("'", "&#39;");
    }

    /** 快速判断是否含有可疑构造（用于打日志/审计） */
    public static boolean suspicious(String text) {
        if (text == null) {
            return false;
        }
        return SCRIPT_LIKE.matcher(text).find()
                || SELF_CLOSING_DANGEROUS.matcher(text).find()
                || EVENT_HANDLER.matcher(text).find()
                || DANGEROUS_SCHEME.matcher(text).find();
    }
}
