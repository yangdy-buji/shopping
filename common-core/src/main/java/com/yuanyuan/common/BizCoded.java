package com.yuanyuan.common;

/**
 * 带业务身份编码的对象（平台 SPI 计划 A7，变更 platform-spi #62）：交易、支付、履约、售后、客服等事件实现本接口，
 * 公共的事件监听拦截器据此把业务身份放进日志 MDC（键 {@code biz_code}）。编码如 {@code self.vsmall.2c}，不是个人信息；
 * 与订单无关或 A3–A6 之前登记的旧事件为空串。
 */
public interface BizCoded {

    /**
     * 没有业务身份时发布方传的值（空串）：与订单无关的事件，或发布时没有单据身份的事件（平台 SPI A9，变更 platform-spi #73）。
     * 主代码用本常量而不是字面量空串，守护测试 {@code BizCodeConstructorGuardTest} 禁止以字面量空串或 null 构造。
     */
    String NONE = "";

    /** 业务身份编码；没有时为空串（不为 null）。 */
    String bizCode();
}
