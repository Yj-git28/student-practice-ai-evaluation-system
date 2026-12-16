package org.example.backend.security;

import org.example.backend.common.BizException;
import org.example.backend.security.crypto.AesGcmCipher;
import org.example.backend.security.crypto.CryptoKeys;
import org.example.backend.security.crypto.Digests;
import org.example.backend.security.crypto.EncryptedPropertySource;
import org.example.backend.security.upload.FileSecurityValidator;
import org.example.backend.security.web.OutboundUrlGuard;
import org.example.backend.security.web.XssSanitizer;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.core.env.MapPropertySource;
import org.springframework.mock.web.MockMultipartFile;

import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 安全加固单元测试：覆盖"加密-解密-篡改"、"配置项 ENC()"、"上传文件魔数"、"XSS 清洗"四条链路。
 * 不启动 Spring 容器，跑得快，可以在答辩现场当场执行给老师看。
 */
class SecurityHardeningTest {

    private static final String PASSPHRASE = "unit-test-passphrase";
    private static final String SALT = "unit-test-salt";

    // ===================== ① 加解密 =====================

    @Test
    @DisplayName("AES-GCM：同一明文两次加密结果不同，但都能解回原文")
    void encryptTwiceThenDecrypt() {
        AesGcmCipher cipher = CryptoKeys.fromPassphrase(PASSPHRASE, SALT);

        String c1 = cipher.wrap("MySql@2026!");
        String c2 = cipher.wrap("MySql@2026!");

        assertThat(c1).isNotEqualTo(c2);                       // 随机 IV：密文不可比对
        assertThat(c1).startsWith(AesGcmCipher.PREFIX);
        assertThat(cipher.unwrap(c1)).isEqualTo("MySql@2026!");
        assertThat(cipher.unwrap(c2)).isEqualTo("MySql@2026!");
    }

    @Test
    @DisplayName("AES-GCM：密文被改一个字符，解密必须失败（完整性校验）")
    void tamperedCipherTextIsRejected() {
        AesGcmCipher cipher = CryptoKeys.fromPassphrase(PASSPHRASE, SALT);
        String cipherText = cipher.wrap("sensitive-value").substring(AesGcmCipher.PREFIX.length());

        char last = cipherText.charAt(cipherText.length() - 1);
        String tampered = cipherText.substring(0, cipherText.length() - 1) + (last == 'A' ? 'B' : 'A');

        assertThatThrownBy(() -> cipher.decryptFromBase64(tampered))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("解密失败");
    }

    @Test
    @DisplayName("AES-GCM：换口令（换密钥）后旧密文解不开，且历史明文原样返回")
    void wrongKeyAndLegacyPlainText() {
        AesGcmCipher cipher = CryptoKeys.fromPassphrase(PASSPHRASE, SALT);
        String cipherText = cipher.wrap("db-password");

        AesGcmCipher other = CryptoKeys.fromPassphrase("another-passphrase", SALT);
        assertThatThrownBy(() -> other.unwrap(cipherText)).isInstanceOf(IllegalStateException.class);

        // 老数据没有 enc:v1: 前缀 → 原样返回，实现无感迁移
        assertThat(cipher.unwrap("legacy-plain-123")).isEqualTo("legacy-plain-123");
    }

    // ===================== ① 配置项 ENC() =====================

    @Test
    @DisplayName("配置解密：ENC(密文) 被透明解成明文，普通配置不受影响")
    void encryptedPropertySourceDecryptsEncWrappedValue() {
        AesGcmCipher cipher = CryptoKeys.fromPassphrase(PASSPHRASE, SALT);
        String encrypted = "ENC(" + cipher.encryptToBase64("Root@123456") + ")";

        Map<String, Object> values = new LinkedHashMap<>();
        values.put("spring.datasource.password", encrypted);
        values.put("spring.datasource.username", "root");
        values.put("server.port", 8080);

        EncryptedPropertySource source =
                new EncryptedPropertySource(new MapPropertySource("demo", values), cipher);

        assertThat(source.getProperty("spring.datasource.password")).isEqualTo("Root@123456");
        assertThat(source.getProperty("spring.datasource.username")).isEqualTo("root");   // 原样透传
        assertThat(source.getProperty("server.port")).isEqualTo(8080);                    // 非字符串透传
        assertThat(source.getPropertyNames()).contains("spring.datasource.password");
    }

    @Test
    @DisplayName("配置解密：密钥不对时启动即失败，避免带着错密钥继续跑")
    void encryptedPropertySourceFailsFastOnWrongKey() {
        AesGcmCipher right = CryptoKeys.fromPassphrase(PASSPHRASE, SALT);
        AesGcmCipher wrong = CryptoKeys.fromPassphrase("wrong-passphrase", SALT);
        String encrypted = "ENC(" + right.encryptToBase64("Root@123456") + ")";

        EncryptedPropertySource source = new EncryptedPropertySource(
                new MapPropertySource("demo", Map.of("spring.datasource.password", encrypted)), wrong);

        assertThatThrownBy(() -> source.getProperty("spring.datasource.password"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("解密失败");
    }

    // ===================== ② 落库掩码 =====================

    @Test
    @DisplayName("脱敏：接口只返回打码值，打码值不会被误判成新密钥")
    void maskSecretForDisplay() {
        assertThat(Digests.mask("sk-1234567890abcdef", 3, 4)).isEqualTo("sk-****cdef");
        assertThat(Digests.mask("short", 3, 4)).isEqualTo("****");
        assertThat(Digests.mask("", 3, 4)).isEmpty();
        assertThat(Digests.isMasked("sk-****cdef")).isTrue();
        assertThat(Digests.isMasked("sk-1234567890abcdef")).isFalse();
    }

    // ===================== ③ 上传文件安全校验 =====================

    @Test
    @DisplayName("上传校验：改了扩展名的伪造文件会被拒绝（jpg 里其实是 HTML）")
    void rejectsFakeSuffixByMagicNumber() {
        FileSecurityValidator validator = fixedValidator();
        byte[] html = "<html><script>alert(1)</script></html>".getBytes(StandardCharsets.UTF_8);
        MockMultipartFile fakeJpg = new MockMultipartFile("file", "evil.jpg", "image/jpeg", html);

        assertThatThrownBy(() -> validator.check(fakeJpg, Set.of("jpg", "png"), 10 * 1024 * 1024))
                .isInstanceOf(BizException.class)
                .hasMessageContaining("文件内容与扩展名不符");
    }

    @Test
    @DisplayName("上传校验：真实 PDF / PNG 文件头通过，并返回净化后的文件名")
    void acceptsRealFileHeaders() {
        FileSecurityValidator validator = fixedValidator();
        byte[] pdf = "%PDF-1.7\n...".getBytes(StandardCharsets.UTF_8);
        MockMultipartFile realPdf = new MockMultipartFile("file", "../../报告.pdf", "application/pdf", pdf);

        FileSecurityValidator.CheckedFile checked =
                validator.check(realPdf, Set.of("pdf", "png"), 10 * 1024 * 1024);

        assertThat(checked.suffix()).isEqualTo("pdf");
        assertThat(checked.fileName()).isEqualTo("报告.pdf");      // 路径穿越的前缀被剥掉
    }

    @Test
    @DisplayName("上传校验：扩展名不在白名单 / 超过大小上限 / 空文件都拒绝")
    void rejectsBadSuffixSizeAndEmpty() {
        FileSecurityValidator validator = fixedValidator();

        MockMultipartFile exe = new MockMultipartFile("file", "a.exe", "application/octet-stream",
                new byte[]{0x4D, 0x5A});
        assertThatThrownBy(() -> validator.check(exe, Set.of("pdf"), 1024))
                .isInstanceOf(BizException.class)
                .hasMessageContaining("仅支持");

        MockMultipartFile big = new MockMultipartFile("file", "a.pdf", "application/pdf",
                new byte[2048]);
        assertThatThrownBy(() -> validator.check(big, Set.of("pdf"), 1024))
                .isInstanceOf(BizException.class)
                .hasMessageContaining("大小");

        MockMultipartFile empty = new MockMultipartFile("file", "a.pdf", "application/pdf", new byte[0]);
        assertThatThrownBy(() -> validator.check(empty, Set.of("pdf"), 1024))
                .isInstanceOf(BizException.class);
    }

    @Test
    @DisplayName("文件名净化：去掉路径分隔符、控制字符与首部点号")
    void sanitizeFileName() {
        assertThat(FileSecurityValidator.sanitizeFileName("C:\\temp\\..\\a.pdf")).isEqualTo("a.pdf");
        assertThat(FileSecurityValidator.sanitizeFileName("/etc/passwd")).isEqualTo("passwd");
        assertThat(FileSecurityValidator.sanitizeFileName("a\u0000b\"c.pdf")).isEqualTo("abc.pdf");
        assertThat(FileSecurityValidator.sanitizeFileName(null)).isEqualTo("未命名文件");
    }

    // ===================== ⑤ XSS 清洗 =====================

    @Test
    @DisplayName("XSS 清洗：脚本、事件属性、伪协议被剥离，正常文本不受影响")
    void xssSanitizerStripsDangerousConstructs() {
        assertThat(XssSanitizer.clean("<script>alert(1)</script>正常内容")).isEqualTo("正常内容");
        assertThat(XssSanitizer.clean("<img src=x onerror=alert(1)>")).doesNotContain("onerror");
        assertThat(XssSanitizer.clean("[点击](javascript:alert(1))")).doesNotContain("javascript:");
        assertThat(XssSanitizer.clean("第 3 章 需求分析")).isEqualTo("第 3 章 需求分析");
        assertThat(XssSanitizer.suspicious("<iframe src=//evil>")).isTrue();
        assertThat(XssSanitizer.suspicious("普通的评语")).isFalse();
    }

    /** 构造一个"强制校验魔数"的校验器（@Value 字段在单测里手工赋值） */
    private FileSecurityValidator fixedValidator() {
        FileSecurityValidator validator = new FileSecurityValidator();
        try {
            var field = FileSecurityValidator.class.getDeclaredField("enforceMagic");
            field.setAccessible(true);
            field.setBoolean(validator, true);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
        return validator;
    }

    // ===================== ① 端到端：Spring 启动时真的解密 =====================

    @Test
    @DisplayName("Spring 启动链路：EnvironmentPostProcessor 已注册，配置项 ENC() 在 Bean 创建前被解密")
    void springBootDecryptsEncryptedPropertyAtStartup() {
        AesGcmCipher cipher = CryptoKeys.fromPassphrase("e2e-passphrase", "e2e-salt");
        String encryptedValue = "ENC(" + cipher.encryptToBase64("hello-from-enc") + ")";

        // 密钥走系统属性（等价于生产上的环境变量 APP_CRYPTO_PASSPHRASE，环境准备阶段就能读到）
        System.setProperty("app.crypto.passphrase", "e2e-passphrase");
        System.setProperty("app.crypto.salt", "e2e-salt");
        try {
            org.springframework.boot.SpringApplication app =
                    new org.springframework.boot.SpringApplication(EmptyConfig.class);
            app.setWebApplicationType(org.springframework.boot.WebApplicationType.NONE);
            app.setBannerMode(org.springframework.boot.Banner.Mode.OFF);
            app.setDefaultProperties(Map.of(
                    "demo.secret", encryptedValue,
                    "demo.plain", "plain-value"));

            try (var context = app.run()) {
                assertThat(context.getEnvironment().getProperty("demo.secret")).isEqualTo("hello-from-enc");
                assertThat(context.getEnvironment().getProperty("demo.plain")).isEqualTo("plain-value");
            }
        } finally {
            System.clearProperty("app.crypto.passphrase");
            System.clearProperty("app.crypto.salt");
        }
    }

    @Test
    @DisplayName("真实配置：application.properties 里的 ENC() 数据库密码/JWT 密钥启动时解密为明文")
    void realConfigSecretsAreEncryptedAndDecryptedAtStartup() throws Exception {
        // 用反射读取内置演示口令（与生成 application.properties 中密文时使用的密钥一致）
        var f = CryptoKeys.class.getDeclaredField("DEMO_PASSPHRASE");
        f.setAccessible(true);
        String demoPassphrase = (String) f.get(null);
        var sf = CryptoKeys.class.getDeclaredField("DEFAULT_SALT");
        sf.setAccessible(true);
        String defaultSalt = (String) sf.get(null);

        System.setProperty("app.crypto.passphrase", demoPassphrase);
        System.setProperty("app.crypto.salt", defaultSalt);
        // 系统属性优先级高于 application.properties，强制一个不存在的 profile 以避开 local 覆盖
        System.setProperty("spring.profiles.active", "enctest");
        try {
            org.springframework.boot.SpringApplication app =
                    new org.springframework.boot.SpringApplication(EmptyConfig.class);
            app.setWebApplicationType(org.springframework.boot.WebApplicationType.NONE);
            app.setBannerMode(org.springframework.boot.Banner.Mode.OFF);
            try (var context = app.run()) {
                var env = context.getEnvironment();
                String dbPassword = env.getProperty("spring.datasource.password");
                String jwtSecret = env.getProperty("app.jwt.secret");
                assertThat(dbPassword).isEqualTo("123456");
                assertThat(jwtSecret).isEqualTo("GROUP10_DEMO_JWT_SECRET_2026_PLEASE_CHANGE_ME");
                assertThat(dbPassword).doesNotContain("ENC(");
                assertThat(jwtSecret).doesNotContain("ENC(");
            }
        } finally {
            System.clearProperty("app.crypto.passphrase");
            System.clearProperty("app.crypto.salt");
            System.clearProperty("spring.profiles.active");
        }
    }

    // ===================== ⑤ SSRF 出站地址校验 =====================

    @Test
    @DisplayName("SSRF：非 http/https 协议与云元数据地址一律拒绝，正常公网地址放行")
    void outboundGuardRejectsDangerousTargets() {
        // 参数：blockPrivateNetwork, allowedHosts, aiBaseUrl, aiLocalBaseUrl, esUrl
        OutboundUrlGuard guard = new OutboundUrlGuard(false, "", "https://api.deepseek.com/v1", "", "");

        guard.assertSafe("https://api.deepseek.com/v1");   // 正常地址：放行
        assertThatThrownBy(() -> guard.assertSafe("file:///etc/passwd"))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("http/https");
        assertThatThrownBy(() -> guard.assertSafe("http://169.254.169.254/latest/meta-data"))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("元数据");
    }

    @Test
    @DisplayName("SSRF：开启内网拦截后，解析到回环/内网的地址被拒绝，白名单主机放行")
    void outboundGuardBlocksPrivateNetworkWhenEnabled() {
        OutboundUrlGuard strict = new OutboundUrlGuard(true, "", "", "", "");
        assertThatThrownBy(() -> strict.assertSafe("http://127.0.0.1:9200"))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("内网");

        OutboundUrlGuard withWhitelist = new OutboundUrlGuard(true, "127.0.0.1,localhost", "", "", "");
        withWhitelist.assertSafe("http://127.0.0.1:11434/v1");  // 私有化部署开口子
    }

    /** 只有配置类、没有自动配置：本次启动只验证"环境准备阶段"的解密行为 */
    @org.springframework.context.annotation.Configuration(proxyBeanMethods = false)
    static class EmptyConfig {
    }
}
