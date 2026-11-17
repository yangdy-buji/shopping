package com.yuanyuan.common;

/**
 * 带业务身份编码的对象（平台 SPI 计划 A7，变更 platform-spi #62）：交易、支付、履约、售后、客服等事件实现本接口，
 * 公共的事件监听拦截器据此把业务身份放进日志 MDC（键 {@code biz_code}）。编码如 {@code self.vsmall.2c}，不是个人信息；
 * 与订单无关或 A3–A6 之前登记的旧事件为空串。
 */
public interface BizCoded {

    /** 业务身份编码；没有时为空串（不为 null）。 */
    String bizCode();
}
