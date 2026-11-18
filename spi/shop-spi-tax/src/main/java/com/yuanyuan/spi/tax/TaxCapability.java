package com.yuanyuan.spi.tax;

/** 税务能力（名称写进 {@code ProviderDescriptor.capabilities}；与端口的对应由 TCK 的 {@code TaxEngineProviderTck} 校验）。 */
public enum TaxCapability {
    /** 计税（计算端口）。 */
    CALCULATE,
    /** 把计算提交为税务交易（交易端口）。 */
    COMMIT,
    /** 整笔冲回（交易端口）。 */
    REVERSE_FULL,
    /** 按行部分冲回（交易端口）。 */
    REVERSE_PARTIAL
}
