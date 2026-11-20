package com.yuanyuan.product.infrastructure.listing;

import java.io.IOException;
import java.io.InputStream;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.URI;
import java.net.UnknownHostException;
import java.util.Locale;
import org.apache.hc.client5.http.DnsResolver;
import org.apache.hc.client5.http.classic.methods.HttpGet;
import org.apache.hc.client5.http.config.ConnectionConfig;
import org.apache.hc.client5.http.config.RequestConfig;
import org.apache.hc.client5.http.impl.classic.CloseableHttpClient;
import org.apache.hc.client5.http.impl.classic.HttpClients;
import org.apache.hc.client5.http.impl.io.PoolingHttpClientConnectionManagerBuilder;
import org.apache.hc.core5.http.Header;
import org.apache.hc.core5.http.HttpEntity;
import org.apache.hc.core5.util.Timeout;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * 按 URL 抓取商家给的公网图片（设计“公网访问与发布 / 安全”）：只允许 http/https；禁止内网、回环、链路本地与保留地址（防 SSRF）；
 * 限制大小（15 MB）与超时；重定向手动跟随（最多 3 跳），每一跳重新校验。
 *
 * <p>防 DNS rebinding：连接管理器使用自定义 {@link DnsResolver}，每次建连只解析一次、校验全部地址，并只把校验通过的地址交给
 * 连接器——实际连接的就是校验过的 IP，不存在“校验时解析一次、连接时再解析一次”的窗口。请求的 Host 头与 TLS SNI / 证书校验
 * 仍使用原域名（由 HttpClient 按 URI 处理）。不读系统代理设置（代理会绕过本地解析）。
 */
@Component
class SafeImageFetcher {

    private static final Logger log = LoggerFactory.getLogger(SafeImageFetcher.class);
    static final long MAX_BYTES = 15L * 1024 * 1024;
    private static final int MAX_REDIRECTS = 3;

    /**
     * 抓取结果：bytes 与 failure 二选一。retryable：失败是否可能是临时的（网络、超时、5xx、408 / 429、域名暂时解析不了），
     * 地址被拒、协议不合法、超限、4xx 等为 false（素材转存据此决定是否重试，platform-spi #731）。
     */
    record Fetched(byte[] bytes, String failure, boolean retryable) {

        Fetched(byte[] bytes, String failure) {
            this(bytes, failure, false);
        }

        static Fetched failed(String reason) {
            return new Fetched(null, reason, false);
        }

        static Fetched temporary(String reason) {
            return new Fetched(null, reason, true);
        }

        boolean ok() {
            return bytes != null;
        }
    }

    /** 解析出的地址里有内网或保留地址时抛出（区别于真正的解析失败，以便给出准确原因）。 */
    static final class BlockedAddressException extends UnknownHostException {
        BlockedAddressException(String host) {
            super(host);
        }
    }

    private final boolean allowPrivate;
    private final CloseableHttpClient http;

    SafeImageFetcher(@Value("${shop.listing.images.allow-private-hosts:false}") boolean allowPrivate) {
        this.allowPrivate = allowPrivate;
        DnsResolver resolver = new DnsResolver() {
            @Override
            public InetAddress[] resolve(String host) throws UnknownHostException {
                return resolveChecked(host);
            }

            @Override
            public String resolveCanonicalHostname(String host) throws UnknownHostException {
                InetAddress[] all = resolveChecked(host);
                return all.length == 0 ? host : all[0].getCanonicalHostName();
            }
        };
        this.http = HttpClients.custom()
                .setConnectionManager(PoolingHttpClientConnectionManagerBuilder.create()
                        .setDnsResolver(resolver)
                        .setDefaultConnectionConfig(ConnectionConfig.custom()
                                .setConnectTimeout(Timeout.ofSeconds(5))
                                .setSocketTimeout(Timeout.ofSeconds(10))
                                .build())
                        .setMaxConnTotal(20)
                        .setMaxConnPerRoute(4)
                        .build())
                .setDefaultRequestConfig(RequestConfig.custom()
                        .setResponseTimeout(Timeout.ofSeconds(10))
                        .build())
                .disableRedirectHandling()
                .disableAutomaticRetries()
                .disableCookieManagement()
                .disableAuthCaching()
                .setUserAgent("YuanyuanListingBot/1.0")
                .build();
    }

    /** 解析一次并校验全部地址；只返回校验通过的地址（allowPrivate 仅用于本地调试）。 */
    InetAddress[] resolveChecked(String host) throws UnknownHostException {
        InetAddress[] all = InetAddress.getAllByName(host);
        if (!allowPrivate) {
            for (InetAddress a : all) {
                if (isPrivate(a)) {
                    throw new BlockedAddressException(host);
                }
            }
        }
        return all;
    }

    Fetched fetch(String url) {
        URI uri;
        try {
            uri = URI.create(url.trim());
        } catch (IllegalArgumentException e) {
            return Fetched.failed("the URL is malformed");
        }
        for (int hop = 0; hop <= MAX_REDIRECTS; hop++) {
            String invalid = checkUri(uri);
            if (invalid != null) {
                return Fetched.failed(invalid);
            }
            HttpGet get = new HttpGet(uri);
            get.setHeader("Accept", "image/jpeg,image/png,image/gif,image/webp");
            try {
                Step step = http.execute(get, resp -> {
                    int status = resp.getCode();
                    if (status >= 300 && status < 400) {
                        Header location = resp.getFirstHeader("Location");
                        return location == null
                                ? Step.fail("redirect without Location")
                                : new Step(null, null, location.getValue(), false);
                    }
                    if (status != 200) {
                        boolean temporary = status >= 500 || status == 408 || status == 429;
                        return new Step(null, "HTTP " + status, null, temporary);
                    }
                    HttpEntity entity = resp.getEntity();
                    if (entity == null) {
                        return Step.fail("empty response");
                    }
                    if (entity.getContentLength() > MAX_BYTES) {
                        return Step.fail("the image is larger than 15 MB");
                    }
                    try (InputStream in = entity.getContent()) {
                        byte[] bytes = in.readNBytes((int) MAX_BYTES + 1);
                        return bytes.length > MAX_BYTES
                                ? Step.fail("the image is larger than 15 MB")
                                : new Step(bytes, null, null, false);
                    }
                });
                if (step.redirect() != null) {
                    uri = uri.resolve(step.redirect().trim());
                    continue;
                }
                return new Fetched(step.bytes(), step.failure(), step.retryable());
            } catch (BlockedAddressException e) {
                return Fetched.failed("the URL points to a private or reserved address");
            } catch (UnknownHostException e) {
                return Fetched.temporary("the host can't be resolved");
            } catch (IOException | IllegalArgumentException e) {
                log.info(
                        "listing image fetch failed host={} error={}",
                        uri.getHost(),
                        e.getClass().getSimpleName());
                return Fetched.temporary("the image can't be downloaded");
            }
        }
        return Fetched.failed("too many redirects");
    }

    private record Step(byte[] bytes, String failure, String redirect, boolean retryable) {
        static Step fail(String reason) {
            return new Step(null, reason, null, false);
        }
    }

    /** 协议与主机格式；地址校验在建连时由解析器完成。返回拒绝原因，允许时返回 null。 */
    static String checkUri(URI uri) {
        String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
        if (!scheme.equals("http") && !scheme.equals("https")) {
            return "only http and https URLs are allowed";
        }
        if (uri.getHost() == null || uri.getUserInfo() != null) {
            return "the URL host is invalid";
        }
        return null;
    }

    static boolean isPrivate(InetAddress a) {
        if (a.isAnyLocalAddress()
                || a.isLoopbackAddress()
                || a.isLinkLocalAddress()
                || a.isSiteLocalAddress()
                || a.isMulticastAddress()) {
            return true;
        }
        byte[] b = a.getAddress();
        if (a instanceof Inet6Address) {
            return (b[0] & 0xFE) == 0xFC // fc00::/7 唯一本地地址
                    || ((b[0] & 0xFF) == 0x00
                            && (b[1] & 0xFF) == 0x64
                            && (b[2] & 0xFF) == 0xFF
                            && (b[3] & 0xFF) == 0x9B); // 64:ff9b::/96 NAT64
        }
        int first = b[0] & 0xFF;
        int second = b[1] & 0xFF;
        return first == 0 // 0.0.0.0/8
                || (first == 100 && second >= 64 && second <= 127) // 100.64.0.0/10 运营商 NAT
                || (first == 192 && second == 0 && (b[2] & 0xFF) == 0) // 192.0.0.0/24
                || (first == 198 && (second == 18 || second == 19)) // 基准测试
                || first >= 240; // 保留与广播
    }
}
