package com.yuanyuan.spi.ai;

/**
 * 契约方法的运行时超时（{@code @SpiOperation#timeoutMs}）。包内 HTTP 自己有超时（连接参数 {@code timeout-ms}，缺省 240 秒，不重试），运行时的超时
 * 只作兜底，取大于包内最坏耗时的值，免得包内请求还在进行时平台先判成结果未知。
 */
public final class AiTimeouts {

    /** 单次补全（重任务大模型可能要几分钟）。 */
    public static final long COMPLETE_MS = 300_000;

    /** 批量的提交、查询与取结果。 */
    public static final long BATCH_MS = 120_000;

    private AiTimeouts() {}
}
