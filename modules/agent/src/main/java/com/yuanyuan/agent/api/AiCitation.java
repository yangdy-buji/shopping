package com.yuanyuan.agent.api;

/**
 * 输出正文里的一条引用（服务端网页搜索的来源）。{@code toString} 不输出被引原文。
 *
 * @param url 来源链接
 * @param title 标题
 * @param citedText 被引原文片段
 */
public record AiCitation(String url, String title, String citedText) {

    @Override
    public String toString() {
        return "AiCitation[url=" + url + "]";
    }
}
