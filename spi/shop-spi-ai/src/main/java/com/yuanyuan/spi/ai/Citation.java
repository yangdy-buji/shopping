package com.yuanyuan.spi.ai;

import java.util.Objects;

/**
 * 输出正文里的一条引用（服务端网页搜索的来源）。{@code toString} 不输出被引原文。
 *
 * @param url 来源链接
 * @param title 来源标题，可为空串
 * @param citedText 被引原文片段，可为空串
 */
public record Citation(String url, String title, String citedText) {

    public Citation {
        Objects.requireNonNull(url, "url");
        title = title == null ? "" : title;
        citedText = citedText == null ? "" : citedText;
    }

    @Override
    public String toString() {
        return "Citation[url=" + url + ", citedLength=" + citedText.length() + "]";
    }
}
