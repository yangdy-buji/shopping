package com.yuanyuan.common.web;

import java.net.InetAddress;
import java.util.Optional;

/** IP 字面量校验：只认 IPv4 点分四段与 IPv6，不带端口、方括号与域标识，绝不触发 DNS 解析。 */
public final class IpLiterals {

    private IpLiterals() {}

    /** 合法则返回规范写法（IPv4 映射的 IPv6 归为 IPv4），否则为空。 */
    public static Optional<String> canonical(String value) {
        if (value == null) {
            return Optional.empty();
        }
        InetAddress a = TrustedProxyFilter.parse(value.strip());
        return a == null ? Optional.empty() : Optional.of(a.getHostAddress());
    }
}
