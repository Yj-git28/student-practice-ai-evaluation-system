package org.example.backend.security.web;

import jakarta.annotation.PostConstruct;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.net.InetAddress;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.UnknownHostException;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Set;

/**
 * 出站地址校验（安全验收点⑤：SSRF 的成因与服务端防范）。
 *
 * SSRF 的成因：服务端把"用户可控的 URL"直接拿去发起请求，攻击者让服务器去访问内网服务
 * （如 169.254.169.254 云元数据、内网管理端口、Redis/ES 等），等于借用服务器的网络位置绕过防火墙。
 *
 * 项目的现状：真正会发起出站请求的只有"大模型接口地址"和"Elasticsearch 地址"，
 * 两者都来自配置文件而不是用户入参，所以默认没有 SSRF 攻击面。
 * 这里补的是"纵深防御"：
 *   1. 只允许 http/https（挡住 file://、gopher://、jar:// 这类协议处理器攻击）；
 *   2. 打开 app.security.ssrf.block-private-network=true 后，禁止解析到回环/内网/链路本地/云元数据地址；
 *   3. 提供 {@link #assertSafe(String)} 给将来"用户可填 URL"的功能直接复用。
 *
 * 默认关闭（false）的原因：本地开发要连 127.0.0.1 的 Ollama、内网的 ES，
 * 一刀切会把自己的正常部署也挡掉；上线时按 README 打开即可。
 */
@Component
public class OutboundUrlGuard {

    private static final Logger log = LoggerFactory.getLogger(OutboundUrlGuard.class);

    /** 云厂商元数据服务的固定主机名，无论配置如何都拒绝 */
    private static final Set<String> METADATA_HOSTS = Set.of(
            "metadata.google.internal", "metadata", "instance-data", "169.254.169.254");

    private static final Set<String> ALLOWED_SCHEMES = Set.of("http", "https");

    private final boolean blockPrivateNetwork;
    private final Set<String> allowedHosts = new LinkedHashSet<>();
    private final String aiBaseUrl;
    private final String aiLocalBaseUrl;
    private final String esUrl;

    public OutboundUrlGuard(@Value("${app.security.ssrf.block-private-network:false}") boolean blockPrivateNetwork,
                            @Value("${app.security.ssrf.allowed-hosts:}") String allowedHosts,
                            @Value("${app.ai.base-url:}") String aiBaseUrl,
                            @Value("${app.ai.local-base-url:}") String aiLocalBaseUrl,
                            @Value("${app.es.url:}") String esUrl) {
        this.blockPrivateNetwork = blockPrivateNetwork;
        this.aiBaseUrl = aiBaseUrl;
        this.aiLocalBaseUrl = aiLocalBaseUrl;
        this.esUrl = esUrl;
        if (allowedHosts != null && !allowedHosts.isBlank()) {
            Arrays.stream(allowedHosts.split(","))
                    .map(String::trim)
                    .map(host -> host.toLowerCase(Locale.ROOT))
                    .filter(host -> !host.isEmpty())
                    .forEach(host -> this.allowedHosts.add(host));
        }
    }

    /** 启动即体检：配置里的出站地址是否越界，越界直接启动失败（安全配置写错不该带病上线） */
    @PostConstruct
    public void checkConfiguredTargets() {
        assertSafe(aiBaseUrl);
        assertSafe(aiLocalBaseUrl);
        assertSafe(esUrl);
        log.info("出站地址校验完成：block-private-network={} 白名单={}", blockPrivateNetwork,
                allowedHosts.isEmpty() ? "无" : allowedHosts);
    }

    /**
     * 校验一个出站 URL，不合法直接抛异常。
     * 空值视为"未配置"，跳过校验（功能未启用不算违规）。
     */
    public void assertSafe(String url) {
        if (url == null || url.isBlank()) {
            return;
        }
        URI uri;
        try {
            uri = new URI(url.trim());
        } catch (URISyntaxException e) {
            throw new IllegalStateException("非法的出站地址：" + url);
        }
        String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
        if (!ALLOWED_SCHEMES.contains(scheme)) {
            throw new IllegalStateException("出站地址只允许 http/https，当前：" + url);
        }
        String host = uri.getHost();
        if (host == null || host.isBlank()) {
            throw new IllegalStateException("出站地址缺少主机名：" + url);
        }
        String lowerHost = host.toLowerCase(Locale.ROOT);
        if (METADATA_HOSTS.contains(lowerHost)) {
            throw new IllegalStateException("禁止访问云元数据地址：" + url);
        }
        if (allowedHosts.contains(lowerHost)) {
            return;
        }
        if (!blockPrivateNetwork) {
            return;   // 未开启严格模式：只挡协议与元数据地址
        }
        for (InetAddress address : resolve(host)) {
            if (isInternal(address)) {
                throw new IllegalStateException(
                        "已开启 app.security.ssrf.block-private-network，但 " + host + " 解析到内网地址 "
                                + address.getHostAddress() + "，如为私有化部署请把主机加入 app.security.ssrf.allowed-hosts");
            }
        }
    }

    private static InetAddress[] resolve(String host) {
        try {
            return InetAddress.getAllByName(host);
        } catch (UnknownHostException e) {
            // 解析不了就当不可信，避免 DNS 重绑定之类的问题被利用
            throw new IllegalStateException("出站地址无法解析：" + host, e);
        }
    }

    private static boolean isInternal(InetAddress address) {
        return address.isLoopbackAddress()
                || address.isAnyLocalAddress()
                || address.isLinkLocalAddress()
                || address.isSiteLocalAddress()
                || address.isMulticastAddress();
    }

    public boolean isBlockPrivateNetwork() {
        return blockPrivateNetwork;
    }
}
