package com.yuanyuan.trade.api;

import java.time.Instant;

/**
 * 可执行操作（订单、售后单、服务券、订阅共用的约定）：由 {@link OrderActionPolicy} 计算，接口层原样透传。
 *
 * @param code 动作编码，见 {@link OrderActionCodes}；挂在服务行上的动作后缀行号，如 BOOK_SERVICE:{itemId}
 * @param reason 不可用原因（面向用户的英文文案）
 * @param deadline 可执行截止时间，如待支付的 pay_deadline
 */
public record ActionView(String code, boolean enabled, String reason, Instant deadline) {}
