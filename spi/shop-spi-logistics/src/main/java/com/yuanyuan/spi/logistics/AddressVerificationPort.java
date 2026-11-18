package com.yuanyuan.spi.logistics;

import com.yuanyuan.spi.CallContext;
import com.yuanyuan.spi.SpiOperation;

/**
 * 地址校验端口（非功能与安全基线 §4：3 秒、不重试，失败时调用方跳过校验）。单独一个熔断分组 {@code address}（熔断名 {@code <code>-address}）。
 * 请求本身有问题（400、404、422）抛 {@code INVALID_REQUEST}，不计入熔断；401 / 403 {@code AUTH_FAILED}、429 {@code RATE_LIMITED}、5xx 与空响应
 * {@code RETRYABLE}、超时 {@code UNKNOWN_OUTCOME} 计入。
 */
public interface AddressVerificationPort {

    @SpiOperation(breaker = true, breakerGroup = "address", timeoutMs = ShippingTimeouts.ADDRESS_MS)
    AddressVerification verify(CallContext ctx, AddressCheck address);
}
