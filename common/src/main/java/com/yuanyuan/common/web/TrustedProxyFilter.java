package com.yuanyuan.common.web;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Enumeration;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.web.filter.ForwardedHeaderFilter;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * 来源 IP 只信任已知代理（迭代 4 #120，安全自查 U-02；API 与鉴权规范 §7 / §8）。替代 {@code server.forward-headers-strategy: framework}
 * （Spring 的 ForwardedHeaderFilter 无条件采信任何来源的 X-Forwarded-For 最左值与 Forwarded，按 IP 的限流、IP 黑名单、风控身份可被伪造头绕过）。
 *
 * <ul>
 *   <li>TCP 对端不在可信网段：删除全部转发头（Forwarded、X-Forwarded-*），来源 IP、协议、主机都取直连值
 *   <li>对端可信（网关 / 负载均衡）：合并所有 X-Forwarded-For 行，从右往左跳过可信地址，取第一个不可信地址为客户端 IP
 *       （全部可信时取最左；遇到不是 IP 字面量的值则停在它右侧那一跳）；把 X-Forwarded-For 改写为这一个值、丢弃 Forwarded 与
 *       X-Forwarded-Prefix，再交给 Spring 的 ForwardedHeaderFilter——协议、主机、端口的推导（X-Forwarded-Proto / Host / Port）与原来完全一致，
 *       重定向地址与 {@code ServletUriComponentsBuilder} 不受影响
 * </ul>
 *
 * 接口代码继续用 {@code request.getRemoteAddr()}，不必改动。须排在会话、安全头、CSRF 过滤器之前（Cookie 的 Secure 与 HSTS 依赖 isSecure）。
 * 前置代理须保证追加或覆盖 X-Forwarded-For：AWS ALB 追加真实客户端地址；dev / staging 的 nginx 网关是边缘节点，用 {@code $remote_addr} 覆盖
 * （浏览器经 Docker 端口映射到达网关时对端是网桥地址，落在可信网段内，若网关只追加，左侧伪造值会被当成客户端）。
 */
public class TrustedProxyFilter extends OncePerRequestFilter {

    static final String XFF = "X-Forwarded-For";

    /** 对可信对端也不采信的头：Forwarded（RFC 7239，Spring 优先于 X-Forwarded-*）与 X-Forwarded-Prefix（本系统不用）。 */
    static final Set<String> DROPPED = Set.of("forwarded", "x-forwarded-prefix");

    private static final Pattern IPV4_WITH_PORT = Pattern.compile("^(\\d{1,3}(?:\\.\\d{1,3}){3})(?::\\d{1,5})?$");
    private static final Pattern IPV6_BRACKETED = Pattern.compile("^\\[([0-9A-Fa-f:.]+)](?::\\d{1,5})?$");
    /** 首字符必须是十六进制位或冒号：否则（如 {@code .:1}）InetAddress.getByName 不当字面量，会去查 DNS。 */
    static final Pattern IPV6 = Pattern.compile("^(?=[0-9A-Fa-f:])[0-9A-Fa-f:.]*:[0-9A-Fa-f:.]*$");

    private final List<IpRange> trusted;
    private final ForwardedHeaderFilter forwarded = new ForwardedHeaderFilter();
    private final ForwardedHeaderFilter removeOnly = new ForwardedHeaderFilter();

    public TrustedProxyFilter(List<String> trustedProxies) {
        List<IpRange> list = new ArrayList<>();
        for (String s : trustedProxies == null ? List.<String>of() : trustedProxies) {
            if (s != null && !s.isBlank()) {
                list.add(IpRange.parse(s.trim()));
            }
        }
        this.trusted = List.copyOf(list);
        this.removeOnly.setRemoveOnly(true);
    }

    /** 与 Spring 的 ForwardedHeaderFilter 一致：异步与错误分派同样处理（错误页、异步响应里的来源 IP 与 scheme 不回退）。 */
    @Override
    protected boolean shouldNotFilterAsyncDispatch() {
        return false;
    }

    @Override
    protected boolean shouldNotFilterErrorDispatch() {
        return false;
    }

    /** 嵌套错误分派（转发到 /error）同样重新解析，否则错误页拿到的是未包装的请求（与 Spring ForwardedHeaderFilter 一致）。 */
    @Override
    protected void doFilterNestedErrorDispatch(
            HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        doFilterInternal(request, response, chain);
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String peer = request.getRemoteAddr();
        if (!isTrusted(peer)) {
            // 直连的不可信客户端：转发头一律丢弃
            removeOnly.doFilter(request, response, chain);
            return;
        }
        String client = clientIp(peer, request.getHeaders(XFF));
        // ForwardedHeaderFilter 把 IPv6 写成带方括号的主机串；来源 IP 以解析结果为准（与直连时的 getRemoteAddr 格式一致）
        forwarded.doFilter(
                new ResolvedRequest(request, client),
                response,
                (req, res) -> chain.doFilter(new ClientAddressRequest((HttpServletRequest) req, client), res));
    }

    /** 对端可信时的客户端 IP：从右往左跳过可信地址，取第一个不可信地址；没有 X-Forwarded-For 时为对端本身。 */
    String clientIp(String peer, Enumeration<String> xffLines) {
        List<String> hops = new ArrayList<>();
        if (xffLines != null) {
            for (String line : Collections.list(xffLines)) {
                for (String part : line.split(",")) {
                    if (!part.isBlank()) {
                        hops.add(part.trim());
                    }
                }
            }
        }
        String current = peer;
        for (int i = hops.size() - 1; i >= 0; i--) {
            String ip = literal(hops.get(i));
            if (ip == null) {
                return current; // 不是 IP 字面量：停在报告它的那一跳
            }
            current = ip;
            if (!isTrusted(ip)) {
                return ip;
            }
        }
        return current;
    }

    boolean isTrusted(String ip) {
        InetAddress a = parse(literal(ip));
        if (a == null) {
            return false;
        }
        for (IpRange r : trusted) {
            if (r.contains(a)) {
                return true;
            }
        }
        return false;
    }

    /** 规范为 IP 字面量（去掉端口与方括号）；不是 IP 字面量时为空（不做 DNS 解析）。 */
    static String literal(String value) {
        if (value == null) {
            return null;
        }
        String v = value.trim();
        Matcher m4 = IPV4_WITH_PORT.matcher(v);
        if (m4.matches()) {
            return parse(m4.group(1)) == null ? null : m4.group(1);
        }
        Matcher m6 = IPV6_BRACKETED.matcher(v);
        if (m6.matches()) {
            v = m6.group(1);
        }
        if (IPV6.matcher(v).matches() && parse(v) != null) {
            return v;
        }
        return null;
    }

    /** 只解析字面量：IPv4 点分四段（每段 0–255）或含冒号的 IPv6，不会触发 DNS。 */
    static InetAddress parse(String literal) {
        if (literal == null || literal.isEmpty()) {
            return null;
        }
        try {
            if (literal.indexOf(':') >= 0) {
                return IPV6.matcher(literal).matches() ? InetAddress.getByName(literal) : null;
            }
            String[] parts = literal.split("\\.", -1);
            if (parts.length != 4) {
                return null;
            }
            byte[] b = new byte[4];
            for (int i = 0; i < 4; i++) {
                if (parts[i].isEmpty()
                        || parts[i].length() > 3
                        || !parts[i].chars().allMatch(Character::isDigit)) {
                    return null;
                }
                int n = Integer.parseInt(parts[i]);
                if (n > 255) {
                    return null;
                }
                b[i] = (byte) n;
            }
            return InetAddress.getByAddress(b);
        } catch (UnknownHostException e) {
            return null;
        }
    }

    /** 网段（CIDR 或单个地址）。IPv4 映射的 IPv6 地址按 IPv4 比较（Java 解析时已转换）。 */
    record IpRange(byte[] network, int prefix) {

        static IpRange parse(String cidr) {
            int slash = cidr.indexOf('/');
            String addr = slash < 0 ? cidr : cidr.substring(0, slash);
            InetAddress a = TrustedProxyFilter.parse(addr);
            if (a == null) {
                throw new IllegalArgumentException("invalid trusted proxy: " + cidr);
            }
            int bits = a.getAddress().length * 8;
            int prefix = slash < 0 ? bits : Integer.parseInt(cidr.substring(slash + 1));
            if (prefix < 0 || prefix > bits) {
                throw new IllegalArgumentException("invalid trusted proxy prefix: " + cidr);
            }
            return new IpRange(a.getAddress(), prefix);
        }

        boolean contains(InetAddress a) {
            byte[] b = a.getAddress();
            if (b.length != network.length) {
                return false;
            }
            int full = prefix / 8;
            for (int i = 0; i < full; i++) {
                if (b[i] != network[i]) {
                    return false;
                }
            }
            int rest = prefix % 8;
            if (rest == 0) {
                return true;
            }
            int mask = (0xFF << (8 - rest)) & 0xFF;
            return (b[full] & mask) == (network[full] & mask);
        }
    }

    /** 来源 IP 固定为解析出的客户端地址。 */
    static final class ClientAddressRequest extends HttpServletRequestWrapper {

        private final String client;

        ClientAddressRequest(HttpServletRequest request, String client) {
            super(request);
            this.client = client;
        }

        @Override
        public String getRemoteAddr() {
            return client;
        }

        @Override
        public String getRemoteHost() {
            return client;
        }
    }

    /** 可信对端：X-Forwarded-For 只剩解析出的客户端 IP，Forwarded 与 X-Forwarded-Prefix 不可见。 */
    static final class ResolvedRequest extends HttpServletRequestWrapper {

        private final String client;

        ResolvedRequest(HttpServletRequest request, String client) {
            super(request);
            this.client = client;
        }

        @Override
        public String getHeader(String name) {
            String n = name.toLowerCase(Locale.ROOT);
            if (DROPPED.contains(n)) {
                return null;
            }
            return XFF.equalsIgnoreCase(name) ? client : super.getHeader(name);
        }

        @Override
        public Enumeration<String> getHeaders(String name) {
            String n = name.toLowerCase(Locale.ROOT);
            if (DROPPED.contains(n)) {
                return Collections.emptyEnumeration();
            }
            return XFF.equalsIgnoreCase(name) ? Collections.enumeration(List.of(client)) : super.getHeaders(name);
        }

        @Override
        public Enumeration<String> getHeaderNames() {
            List<String> names = new ArrayList<>();
            boolean hasXff = false;
            for (String n : Collections.list(super.getHeaderNames())) {
                if (DROPPED.contains(n.toLowerCase(Locale.ROOT))) {
                    continue;
                }
                hasXff |= XFF.equalsIgnoreCase(n);
                names.add(n);
            }
            if (!hasXff) {
                names.add(XFF);
            }
            return Collections.enumeration(names);
        }
    }
}
