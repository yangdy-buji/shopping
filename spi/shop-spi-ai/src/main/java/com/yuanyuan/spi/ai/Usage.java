package com.yuanyuan.spi.ai;

/**
 * 一次调用的 token 用量（平台按它与单价表算花费）。
 *
 * @param inputTokens 未命中缓存的输入 token
 * @param outputTokens 输出 token
 * @param cacheReadTokens 命中缓存读取的输入 token
 * @param cacheWriteTokens 写入缓存的输入 token
 */
public record Usage(long inputTokens, long outputTokens, long cacheReadTokens, long cacheWriteTokens) {

    public static final Usage ZERO = new Usage(0, 0, 0, 0);

    public Usage {
        if (inputTokens < 0 || outputTokens < 0 || cacheReadTokens < 0 || cacheWriteTokens < 0) {
            throw new IllegalArgumentException("token counts must not be negative");
        }
    }
}
