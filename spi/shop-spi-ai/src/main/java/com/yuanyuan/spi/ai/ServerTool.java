package com.yuanyuan.spi.ai;

import java.util.List;
import java.util.Objects;

/**
 * 服务端工具声明（契约 1.1）：由模型服务端执行，平台不处理工具调用循环。
 *
 * @param type 工具类型
 * @param maxUses 本次请求里最多调用几次（1–20；按次计费，平台据此预估花费）
 * @param allowedDomains 只允许的域名（空表示不限）
 */
public record ServerTool(Type type, int maxUses, List<String> allowedDomains) {

    /** 工具类型。 */
    public enum Type {
        /** 网页搜索（结果带引用）。 */
        WEB_SEARCH,
        /** 网页抓取（只抓对话里已出现的链接）。 */
        WEB_FETCH
    }

    public static final int MAX_USES = 20;

    public ServerTool {
        Objects.requireNonNull(type, "type");
        if (maxUses < 1 || maxUses > MAX_USES) {
            throw new IllegalArgumentException("maxUses must be in 1.." + MAX_USES);
        }
        allowedDomains = allowedDomains == null
                ? List.of()
                : allowedDomains.stream()
                        .filter(d -> d != null && !d.isBlank())
                        .map(String::strip)
                        .toList();
    }

    public static ServerTool webSearch(int maxUses) {
        return new ServerTool(Type.WEB_SEARCH, maxUses, List.of());
    }
}
