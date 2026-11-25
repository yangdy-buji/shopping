package com.yuanyuan.b2b.domain;

import java.net.URI;
import java.net.URISyntaxException;
import java.util.Locale;
import java.util.Optional;

/** 公司网站：只收 http / https，没写协议按 https。后台页面会做成链接，别的协议（javascript: 等）、带账号的一律不收。 */
public final class CompanyWebsite {

    public static final int MAX = 255;

    private CompanyWebsite() {}

    /** @param raw 已去首尾空白、非空；不合法为空 */
    public static Optional<String> normalize(String raw) {
        String s = raw.matches("(?i)[a-z][a-z0-9+.-]*://.*") ? raw : "https://" + raw;
        if (s.length() > MAX) {
            return Optional.empty();
        }
        try {
            URI u = new URI(s);
            String scheme = u.getScheme().toLowerCase(Locale.ROOT);
            String host = u.getHost();
            boolean ok = (scheme.equals("http") || scheme.equals("https"))
                    && host != null
                    && host.matches("(?i)(?:[a-z0-9](?:[a-z0-9-]*[a-z0-9])?\\.)+[a-z0-9-]{2,63}")
                    && u.getRawUserInfo() == null;
            return ok ? Optional.of(s) : Optional.empty();
        } catch (URISyntaxException e) {
            return Optional.empty();
        }
    }
}
