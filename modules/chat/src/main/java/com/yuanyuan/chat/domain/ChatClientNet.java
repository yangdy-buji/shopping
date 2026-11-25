package com.yuanyuan.chat.domain;

import java.net.Inet6Address;
import java.net.InetAddress;
import java.util.Optional;

/** 按来源计数用的归并：IPv4 按单个地址，IPv6 按 /64（同一用户可以随意换后 64 位）。只认 IP 字面量，不做域名解析。 */
public final class ChatClientNet {

    private ChatClientNet() {}

    /** 不是合法 IP 为空（不计）。 */
    public static Optional<String> of(String ip) {
        if (ip == null) {
            return Optional.empty();
        }
        InetAddress a;
        try {
            a = InetAddress.ofLiteral(ip.strip().replaceFirst("%.*", ""));
        } catch (IllegalArgumentException e) {
            return Optional.empty();
        }
        if (!(a instanceof Inet6Address)) {
            return Optional.of(a.getHostAddress());
        }
        // Java 的规范写法不用 :: 缩写，恰好 8 段
        String[] groups = a.getHostAddress().split(":");
        return Optional.of(String.join(":", groups[0], groups[1], groups[2], groups[3]) + "::/64");
    }
}
