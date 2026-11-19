package com.yuanyuan.spi.trend;

import java.net.URI;
import java.util.Objects;

/**
 * 证据：来源链接与短摘录（选品页「原样落库并保留来源链接」）。{@code toString} 不输出摘录。
 *
 * @param url 来源链接（https）
 * @param title 标题，可为空串
 * @param publisher 发布方（媒体、频道名），可为空串
 * @param excerpt 短摘录（≤ {@value #MAX_EXCERPT} 字符，超出截断），不得含个人信息，可为空串
 */
public record Evidence(String url, String title, String publisher, String excerpt) {

    public static final int MAX_EXCERPT = 300;

    public Evidence {
        Objects.requireNonNull(url, "url");
        URI uri;
        try {
            uri = URI.create(url);
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("evidence url is not a valid URI");
        }
        if (!"https".equalsIgnoreCase(uri.getScheme()) || uri.getHost() == null) {
            throw new IllegalArgumentException("evidence url must be an absolute https URI");
        }
        title = title == null ? "" : title;
        publisher = publisher == null ? "" : publisher;
        excerpt = excerpt == null ? "" : excerpt;
        if (excerpt.length() > MAX_EXCERPT) {
            excerpt = excerpt.substring(0, MAX_EXCERPT);
        }
    }

    @Override
    public String toString() {
        return "Evidence[url=" + url + ", publisher=" + publisher + ", excerptLength=" + excerpt.length() + "]";
    }
}
