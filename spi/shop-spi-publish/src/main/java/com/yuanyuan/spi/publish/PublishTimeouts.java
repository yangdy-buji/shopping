package com.yuanyuan.spi.publish;

/** 发布契约方法的运行时超时兜底（毫秒；包自己的 HTTP 超时应更短）。 */
public final class PublishTimeouts {

    /** 发布（先查后发两次请求）。 */
    public static final long PUBLISH_MS = 60_000;

    /** 查状态、指标、账号列表、连接链接。 */
    public static final long READ_MS = 30_000;

    private PublishTimeouts() {}
}
