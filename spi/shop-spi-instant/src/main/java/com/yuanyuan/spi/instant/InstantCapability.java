package com.yuanyuan.spi.instant;

/** 即时配送能力（名称写进 {@code ProviderDescriptor.capabilities}；与端口的对应由 TCK 的 {@code InstantProviderTck} 校验）。 */
public enum InstantCapability {
    /** 询价（配送端口）。 */
    QUOTE,
    /** 下单叫骑手与查单（配送端口）。 */
    ORDER,
    /** 取消与取消前试算违约金（配送端口）。 */
    CANCEL,
    /** 骑手状态与实际运费推送（回调端口）。 */
    CALLBACK
}
