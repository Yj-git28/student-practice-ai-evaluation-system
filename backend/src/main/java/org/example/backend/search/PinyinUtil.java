package org.example.backend.search;

import net.sourceforge.pinyin4j.PinyinHelper;
import net.sourceforge.pinyin4j.format.HanyuPinyinCaseType;
import net.sourceforge.pinyin4j.format.HanyuPinyinOutputFormat;
import net.sourceforge.pinyin4j.format.HanyuPinyinToneType;
import net.sourceforge.pinyin4j.format.HanyuPinyinVCharType;

import java.util.ArrayList;
import java.util.List;

/**
 * 拼音工具：把中文标题转成"全拼"和"首字母"，用于索引期预生成，而不是查询期现算。
 *
 * 为什么在写入时算：搜索是高频操作，一条搜索要拼几条查询条件，
 * 若每次都遍历字符串转拼音，CPU 白花；索引时算一次，查询时只做前缀匹配。
 *
 * 例："数据库原理课程实训" → 全拼 shujukuyuanlikechengshixun，首字母 sjkylkcsx
 */
public final class PinyinUtil {

    private static final HanyuPinyinOutputFormat FMT = new HanyuPinyinOutputFormat();
    private static final int MAX_LEN = 60;      // 超长标题截断，避免后缀切片把索引撑爆

    static {
        FMT.setCaseType(HanyuPinyinCaseType.LOWERCASE);
        FMT.setToneType(HanyuPinyinToneType.WITHOUT_TONE);   // 不带声调，用户不会打 shù
        FMT.setVCharType(HanyuPinyinVCharType.WITH_V);       // ü 统一写成 v，键盘能打出来
    }

    private PinyinUtil() {
    }

    /** 全拼：汉字转拼音，字母数字原样保留，其余字符（空格、标点）丢弃 */
    public static String full(String text) {
        if (text == null || text.isEmpty()) return "";
        StringBuilder sb = new StringBuilder();
        for (char c : text.toCharArray()) {
            if (sb.length() >= MAX_LEN) break;
            String[] py = toPinyin(c);
            if (py != null && py.length > 0) {
                sb.append(py[0]);
            } else if (Character.isLetterOrDigit(c)) {
                sb.append(Character.toLowerCase(c));
            }
        }
        return sb.toString();
    }

    /** 首字母：汉字取拼音首字母，字母数字原样保留 */
    public static String initials(String text) {
        if (text == null || text.isEmpty()) return "";
        StringBuilder sb = new StringBuilder();
        for (char c : text.toCharArray()) {
            if (sb.length() >= MAX_LEN) break;
            String[] py = toPinyin(c);
            if (py != null && py.length > 0) {
                sb.append(py[0].charAt(0));
            } else if (Character.isLetterOrDigit(c)) {
                sb.append(Character.toLowerCase(c));
            }
        }
        return sb.toString();
    }

    /**
     * 后缀切片：把 "shujukuyuanli" 拆成 shujukuyuanli、hujukuyuanli、ujukuyuanli…
     * 这样用户从中间开始打（kecheng）也能命中，而不是只认从头匹配。
     * 数量有限（≤60），千级数据量下索引膨胀可以忽略。
     */
    public static List<String> suffixTokens(String s) {
        List<String> out = new ArrayList<>();
        if (s == null || s.isEmpty()) return out;
        out.add(s);
        for (int i = 1; i < s.length(); i++) {
            out.add(s.substring(i));
        }
        return out;
    }

    /** 单个字符转拼音；非汉字或转换失败返回 null */
    private static String[] toPinyin(char c) {
        if (c < 0x4E00 || c > 0x9FA5) return null;   // 基本汉字区，先做范围判断省掉异常开销
        try {
            return PinyinHelper.toHanyuPinyinStringArray(c, FMT);
        } catch (Exception e) {
            return null;    // 生僻字转换失败就当普通字符跳过，绝不能因为一个字把写索引搞挂
        }
    }
}