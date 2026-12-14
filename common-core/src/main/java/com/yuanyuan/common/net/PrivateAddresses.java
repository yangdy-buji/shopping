package com.yuanyuan.common.net;

import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.UnknownHostException;

/**
 * 内网与保留地址判定（服务端按外部给的链接发请求前用，防 SSRF）：回环、链路本地、私网、组播、运营商 NAT、基准测试、保留段，
 * IPv6 唯一本地与 NAT64。由发品抓图 {@code SafeImageFetcher} 搬来共用（全局 review 2026-12-13 M6，变更 iteration-5 #1004）。
 */
public final class PrivateAddresses {

    private PrivateAddresses() {}

    /** 地址是否属于内网或保留段。 */
    public static boolean isPrivate(InetAddress a) {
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

    /** 主机名解析出的任一地址在内网或保留段（解析失败按不可访问处理，返回 true）。 */
    public static boolean resolvesToPrivate(String host) {
        if (host == null || host.isBlank()) {
            return true;
        }
        try {
            for (InetAddress a : InetAddress.getAllByName(host)) {
                if (isPrivate(a)) {
                    return true;
                }
            }
            return false;
        } catch (UnknownHostException e) {
            return true;
        }
    }
}
