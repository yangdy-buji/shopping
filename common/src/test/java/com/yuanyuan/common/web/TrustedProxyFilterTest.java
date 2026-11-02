package com.yuanyuan.common.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import jakarta.servlet.http.HttpServletRequest;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.web.servlet.support.ServletUriComponentsBuilder;

/** 来源 IP 只信任已知代理（迭代 4 #120，自查 U-02）。 */
class TrustedProxyFilterTest {

    static final List<String> DEFAULTS = List.of("127.0.0.0/8", "::1/128", "172.16.0.0/12", "192.168.0.0/16");

    final TrustedProxyFilter filter = new TrustedProxyFilter(DEFAULTS);

    /** 经过过滤器后，业务代码看到的请求。 */
    HttpServletRequest pass(MockHttpServletRequest req) throws Exception {
        AtomicReference<HttpServletRequest> seen = new AtomicReference<>();
        filter.doFilter(req, new MockHttpServletResponse(), new MockFilterChain() {
            @Override
            public void doFilter(jakarta.servlet.ServletRequest request, jakarta.servlet.ServletResponse response) {
                seen.set((HttpServletRequest) request);
            }
        });
        return seen.get();
    }

    static MockHttpServletRequest from(String peer) {
        MockHttpServletRequest req = new MockHttpServletRequest("GET", "/api/buyer/v1/auth/providers");
        req.setRemoteAddr(peer);
        req.setServerName("web");
        req.setServerPort(8080);
        return req;
    }

    @Test
    void untrustedPeerCannotSpoofIpOrHostAndForwardedHeadersAreRemoved() throws Exception {
        MockHttpServletRequest req = from("203.0.113.9");
        req.addHeader("X-Forwarded-For", "1.2.3.4");
        req.addHeader("Forwarded", "for=5.6.7.8;proto=https;host=evil.example");
        req.addHeader("X-Forwarded-Host", "evil.example");
        req.addHeader("X-Forwarded-Proto", "https");
        HttpServletRequest seen = pass(req);
        assertThat(seen.getRemoteAddr()).isEqualTo("203.0.113.9");
        assertThat(seen.getServerName()).isEqualTo("web");
        assertThat(seen.isSecure()).isFalse();
        assertThat(seen.getHeader("X-Forwarded-For")).isNull();
        assertThat(seen.getHeader("Forwarded")).isNull();
        assertThat(seen.getHeader("X-Forwarded-Host")).isNull();
    }

    @Test
    void trustedProxyChainResolvesRightmostUntrustedAddress() throws Exception {
        // 客户端伪造 spoof，ALB / 网关依次追加真实客户端 198.51.100.7 与内网跳 172.18.0.2
        MockHttpServletRequest req = from("172.18.0.5");
        req.addHeader("X-Forwarded-For", "6.6.6.6, 198.51.100.7, 172.18.0.2");
        assertThat(pass(req).getRemoteAddr()).isEqualTo("198.51.100.7");
    }

    @Test
    void multipleHeaderLinesAreMergedInOrder() throws Exception {
        MockHttpServletRequest req = from("127.0.0.1");
        req.addHeader("X-Forwarded-For", "6.6.6.6");
        req.addHeader("X-Forwarded-For", "198.51.100.8, 192.168.1.1");
        assertThat(pass(req).getRemoteAddr()).isEqualTo("198.51.100.8");
    }

    @Test
    void gatewayOverwrittenSingleValueIsTheClient() throws Exception {
        // dev / staging 网关以 $remote_addr 覆盖：唯一值即客户端（这里是 Docker 网桥，全部可信时取最左）
        MockHttpServletRequest req = from("172.18.0.3");
        req.addHeader("X-Forwarded-For", "172.18.0.1");
        assertThat(pass(req).getRemoteAddr()).isEqualTo("172.18.0.1");
        MockHttpServletRequest pub = from("172.18.0.3");
        pub.addHeader("X-Forwarded-For", "198.51.100.10");
        assertThat(pass(pub).getRemoteAddr()).isEqualTo("198.51.100.10");
    }

    @Test
    void trustedPeerWithoutForwardedForKeepsPeerAddress() throws Exception {
        assertThat(pass(from("127.0.0.1")).getRemoteAddr()).isEqualTo("127.0.0.1");
    }

    @Test
    void forwardedHeaderIsIgnoredEvenFromTrustedPeer() throws Exception {
        MockHttpServletRequest req = from("127.0.0.1");
        req.addHeader("Forwarded", "for=1.2.3.4;host=evil.example");
        req.addHeader("X-Forwarded-Prefix", "/evil");
        req.addHeader("X-Forwarded-For", "198.51.100.11");
        HttpServletRequest seen = pass(req);
        assertThat(seen.getRemoteAddr()).isEqualTo("198.51.100.11");
        assertThat(seen.getServerName()).isEqualTo("web");
        assertThat(seen.getContextPath()).isEmpty();
        assertThat(seen.getHeader("Forwarded")).isNull();
        assertThat(Collections.list(seen.getHeaders("Forwarded"))).isEmpty();
    }

    @Test
    void schemeHostAndPortStillDerivedFromTrustedGateway() throws Exception {
        // staging：网关传 Host / X-Forwarded-Host = 浏览器看到的 localhost:9000，重定向与技能包基址照旧
        MockHttpServletRequest req = from("172.18.0.3");
        req.addHeader("X-Forwarded-For", "172.18.0.1");
        req.addHeader("X-Forwarded-Host", "localhost:9000");
        req.addHeader("X-Forwarded-Proto", "http");
        HttpServletRequest seen = pass(req);
        assertThat(seen.getServerName()).isEqualTo("localhost");
        assertThat(seen.getServerPort()).isEqualTo(9000);
        assertThat(ServletUriComponentsBuilder.fromContextPath(seen).build().toUriString())
                .isEqualTo("http://localhost:9000");
        MockHttpServletRequest https = from("127.0.0.1");
        https.addHeader("X-Forwarded-Proto", "https");
        https.addHeader("X-Forwarded-Host", "shop.example.com");
        assertThat(pass(https).isSecure()).isTrue();
    }

    @Test
    void ipv6AndPortsAndGarbageAreHandledWithoutDns() throws Exception {
        MockHttpServletRequest v6 = from("0:0:0:0:0:0:0:1"); // Tomcat 报告的 IPv6 回环
        v6.addHeader("X-Forwarded-For", "[2001:db8::1]:443, ::1");
        assertThat(pass(v6).getRemoteAddr()).isEqualTo("2001:db8::1");

        MockHttpServletRequest port = from("127.0.0.1");
        port.addHeader("X-Forwarded-For", "198.51.100.12:5678");
        assertThat(pass(port).getRemoteAddr()).isEqualTo("198.51.100.12");

        // 不是 IP 字面量（不做 DNS 解析）：停在报告它的那一跳
        MockHttpServletRequest junk = from("127.0.0.1");
        junk.addHeader("X-Forwarded-For", "198.51.100.13, evil.example, 172.18.0.9");
        assertThat(pass(junk).getRemoteAddr()).isEqualTo("172.18.0.9");
        MockHttpServletRequest unknown = from("127.0.0.1");
        unknown.addHeader("X-Forwarded-For", "unknown");
        assertThat(pass(unknown).getRemoteAddr()).isEqualTo("127.0.0.1");

        assertThat(TrustedProxyFilter.literal("256.1.1.1")).isNull();
        assertThat(TrustedProxyFilter.literal("1.2.3")).isNull();
        assertThat(TrustedProxyFilter.literal("localhost")).isNull();
        assertThat(TrustedProxyFilter.literal(null)).isNull();
        assertThat(TrustedProxyFilter.parse("1.2.3.04x")).isNull();
    }

    @Test
    void cidrMatchingAndConfigValidation() {
        assertThat(filter.isTrusted("172.16.0.1")).isTrue();
        assertThat(filter.isTrusted("172.31.255.255")).isTrue();
        assertThat(filter.isTrusted("172.32.0.1")).isFalse();
        assertThat(filter.isTrusted("10.0.0.1")).isFalse(); // 生产 VPC 网段须显式配置
        assertThat(filter.isTrusted("::1")).isTrue();
        assertThat(filter.isTrusted("2001:db8::1")).isFalse();
        assertThat(filter.isTrusted("not-an-ip")).isFalse();
        TrustedProxyFilter exact = new TrustedProxyFilter(List.of("10.1.2.3", " ", "10.8.0.0/13"));
        assertThat(exact.isTrusted("10.1.2.3")).isTrue();
        assertThat(exact.isTrusted("10.1.2.4")).isFalse();
        assertThat(exact.isTrusted("10.15.0.1")).isTrue();
        assertThat(exact.isTrusted("10.16.0.1")).isFalse();
        assertThat(new TrustedProxyFilter(null).isTrusted("127.0.0.1")).isFalse();
        assertThatThrownBy(() -> new TrustedProxyFilter(List.of("10.0.0.0/33")))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new TrustedProxyFilter(List.of("gateway.internal")))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
