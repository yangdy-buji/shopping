package com.yuanyuan.spi.ai;

/**
 * 服务端工具的实际调用次数（按次计费；平台按 sys_config 单价计花费）。
 *
 * @param webSearchRequests 网页搜索次数
 * @param webFetchRequests 网页抓取次数
 */
public record ServerToolUsage(long webSearchRequests, long webFetchRequests) {

    public static final ServerToolUsage NONE = new ServerToolUsage(0, 0);

    public ServerToolUsage {
        if (webSearchRequests < 0 || webFetchRequests < 0) {
            throw new IllegalArgumentException("server tool counts must not be negative");
        }
    }
}
