package com.yuanyuan.spi.trend;

/** 热度来源的能力。DISCOVER ↔ 发现端口、VERIFY ↔ 验证端口、TIME_SERIES ↔ 时间序列端口、INBOUND ↔ 导入端口；PRODUCT_HINTS 不对应端口（信号带商品提示）。 */
public enum SourceCapability {
    DISCOVER,
    VERIFY,
    TIME_SERIES,
    PRODUCT_HINTS,
    INBOUND
}
