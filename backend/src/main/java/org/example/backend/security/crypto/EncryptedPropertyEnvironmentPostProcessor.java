package org.example.backend.security.crypto;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.EnvironmentPostProcessor;
import org.springframework.boot.SpringApplication;
import org.springframework.core.Ordered;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.EnumerablePropertySource;
import org.springframework.core.env.MutablePropertySources;
import org.springframework.core.env.PropertySource;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 配置解密入口：在 "配置文件读完、Bean 创建之前" 把每个 PropertySource 包一层解密器。
 *
 * 时机很关键：EnvironmentPostProcessor 在 ConfigData 处理之后执行，
 * 此时 application.properties / application-local.properties / 环境变量都已经就位，
 * 而 DataSource、Redis 等 Bean 还没创建 —— 正好是做透明解密的位置。
 *
 * 注册方式见 META-INF/spring.factories。
 */
public class EncryptedPropertyEnvironmentPostProcessor implements EnvironmentPostProcessor, Ordered {

    private static final Logger log = LoggerFactory.getLogger(EncryptedPropertyEnvironmentPostProcessor.class);

    @Override
    public void postProcessEnvironment(ConfigurableEnvironment environment, SpringApplication application) {
        AesGcmCipher cipher = CryptoKeys.resolve(environment);
        MutablePropertySources sources = environment.getPropertySources();

        // 先快照再替换：直接遍历 MutablePropertySources 时修改会抛 ConcurrentModificationException
        List<PropertySource<?>> snapshot = new ArrayList<>();
        for (PropertySource<?> source : sources) {
            snapshot.add(source);
        }

        int wrapped = 0;
        for (PropertySource<?> source : snapshot) {
            if (source instanceof EnumerablePropertySource<?> enumerable
                    && !(source instanceof EncryptedPropertySource)) {
                sources.replace(source.getName(), new EncryptedPropertySource(enumerable, cipher));
                wrapped++;
            }
        }
        log.info("已启用配置项解密：包装 {} 个配置源，配置值可以写成 ENC(密文)", wrapped);
    }

    /** 必须在 ConfigDataEnvironmentPostProcessor 之后执行，否则配置文件还没加载完 */
    @Override
    public int getOrder() {
        return Ordered.LOWEST_PRECEDENCE;
    }
}
