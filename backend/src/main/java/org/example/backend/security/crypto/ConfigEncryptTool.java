package org.example.backend.security.crypto;

import org.springframework.core.env.StandardEnvironment;

/**
 * 配置项的加密工具：把明文变成可以直接写进 application.properties 的 ENC(密文)。
 *
 * 用法一（推荐，构建好 jar 之后）：
 *   java -jar backend.jar --tool:encrypt=你的数据库密码
 *
 * 用法二（直接跑类）：
 *   java -cp target/classes org.example.backend.security.crypto.ConfigEncryptTool 你的数据库密码
 *
 * 密钥来源与运行期完全一致（App.crypto.key / APP_CRYPTO_KEY，或口令 APP_CRYPTO_PASSPHRASE），
 * 否则"加密用的钥匙"和"启动时解密的钥匙"不是同一把，应用会启动失败。
 */
public final class ConfigEncryptTool {

    private ConfigEncryptTool() {
    }

    public static void main(String[] args) {
        if (args.length == 0) {
            System.out.println("用法: java -cp target/classes " + ConfigEncryptTool.class.getName() + " 明文1 [明文2 ...]");
            System.out.println("密钥: 通过 -Dapp.crypto.key= 或 -Dapp.crypto.passphrase= 指定，与 application.properties 保持一致");
            return;
        }
        System.out.println(encryptLines(args));
    }

    /** 返回可直接粘贴进 properties 的多行文本 */
    public static String encryptLines(String... plains) {
        AesGcmCipher cipher = CryptoKeys.resolve(new StandardEnvironment());
        StringBuilder sb = new StringBuilder();
        for (String plain : plains) {
            sb.append("ENC(").append(cipher.encryptToBase64(plain)).append(")");
            sb.append(System.lineSeparator());
        }
        return sb.toString();
    }
}
