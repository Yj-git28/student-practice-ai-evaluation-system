package org.example.backend;

import org.example.backend.security.crypto.ConfigEncryptTool;
import org.example.backend.security.crypto.CryptoKeys;
import org.mybatis.spring.annotation.MapperScan;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

@SpringBootApplication
// MyBatis：扫描 Mapper 接口（当前 ClassMapper 已迁移为 @Mapper 接口 + XML 映射）
@MapperScan("org.example.backend.system.mapper")
public class BackendApplication {

    private static final String TOOL_ENCRYPT = "--tool:encrypt=";
    private static final String TOOL_GEN_KEY = "--tool:genkey";

    public static void main(String[] args) {
        // 安全工具入口：不启动整个应用，只做一次性的密钥/密文计算
        //   java -jar backend.jar --tool:encrypt=明文   生成可写进配置文件的 ENC(密文)
        //   java -jar backend.jar --tool:genkey         生成一把随机 AES-256 密钥（Base64）
        if (runTool(args)) {
            return;
        }
        SpringApplication.run(BackendApplication.class, args);
    }

    private static boolean runTool(String[] args) {
        for (String arg : args) {
            if (arg.startsWith(TOOL_ENCRYPT)) {
                System.out.println(ConfigEncryptTool.encryptLines(arg.substring(TOOL_ENCRYPT.length())));
                return true;
            }
            if (TOOL_GEN_KEY.equals(arg)) {
                System.out.println(CryptoKeys.randomBase64Key());
                return true;
            }
        }
        return false;
    }
}
