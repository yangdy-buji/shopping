package com.yuanyuan.agent.api;

import java.util.List;
import java.util.Objects;

/**
 * 一次 AI 调用要用的服务端工具（平台 SPI 计划 X1-1）：网页搜索 / 抓取由模型服务端执行，按次计费（sys_config
 * {@code agent.ai.price.web-search}、{@code agent.ai.price.web-fetch}，美元 / 千次）。
 *
 * @param type {@code WEB_SEARCH} / {@code WEB_FETCH}
 * @param maxUses 最多调用几次（1–20；预算预检按它预估）
 * @param allowedDomains 只允许的域名（空不限）
 */
public record AiServerTool(String type, int maxUses, List<String> allowedDomains) {

    public static final String WEB_SEARCH = "WEB_SEARCH";
    public static final String WEB_FETCH = "WEB_FETCH";

    public AiServerTool {
        Objects.requireNonNull(type, "type");
        type = type.strip().toUpperCase();
        if (!type.equals(WEB_SEARCH) && !type.equals(WEB_FETCH)) {
            throw new IllegalArgumentException("server tool type must be WEB_SEARCH or WEB_FETCH");
        }
        if (maxUses < 1 || maxUses > 20) {
            throw new IllegalArgumentException("maxUses must be in 1..20");
        }
        allowedDomains = allowedDomains == null ? List.of() : List.copyOf(allowedDomains);
    }

    public static AiServerTool webSearch(int maxUses) {
        return new AiServerTool(WEB_SEARCH, maxUses, List.of());
    }
}
