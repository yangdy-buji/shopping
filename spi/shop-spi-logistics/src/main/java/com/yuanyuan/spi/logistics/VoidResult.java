package com.yuanyuan.spi.logistics;

/** @param message 供应商说明或错误码，没有为空 */
public record VoidResult(VoidStatus status, String message) {}
