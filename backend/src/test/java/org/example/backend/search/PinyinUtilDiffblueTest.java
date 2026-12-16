package org.example.backend.search;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 由 Diffblue Cover 生成的 PinyinUtil 单元测试（审查落盘环节因 IDE 兼容问题改为手工接受）。
 *
 * <p>特点：断言照抄被测类的当前输出，不判断业务对错；边界只穷举 null / 空串。
 * 这正是 Diffblue 的局限——能点掉分支，但不懂"拼音转换是否正确"这类业务判断。
 */
class PinyinUtilDiffblueTest {

    @Test
    @DisplayName("full：正常中文 → 返回全拼（照抄当前输出）")
    void testFull_whenText_returnsPinyin() {
        assertEquals("shujuku", PinyinUtil.full("数据库"));
    }

    @Test
    @DisplayName("full：null → 返回空串（边界穷举）")
    void testFull_whenNull_returnsEmptyString() {
        assertEquals("", PinyinUtil.full(null));
    }

    @Test
    @DisplayName("initials：正常中文 → 返回拼音首字母")
    void testInitials_whenText_returnsPinyinInitials() {
        assertEquals("sjk", PinyinUtil.initials("数据库"));
    }

    @Test
    @DisplayName("initials：空串 → 返回空串（边界穷举）")
    void testInitials_whenEmptyString_returnsEmptyString() {
        assertEquals("", PinyinUtil.initials(""));
    }

    @Test
    @DisplayName("full：字母数字原样保留并转小写")
    void testFull_whenMixedText_keepsLettersAndDigits() {
        assertEquals("shujukuabc123", PinyinUtil.full("数据库ABC123"));
    }

    @Test
    @DisplayName("suffixTokens：逐字符剥离生成后缀切片")
    void testSuffixTokens_whenText_returnsSuffixes() {
        assertEquals(List.of("abc", "bc", "c"), PinyinUtil.suffixTokens("abc"));
    }

    @Test
    @DisplayName("suffixTokens：null → 返回空列表（边界穷举）")
    void testSuffixTokens_whenNull_returnsEmptyList() {
        assertTrue(PinyinUtil.suffixTokens(null).isEmpty());
    }
}
