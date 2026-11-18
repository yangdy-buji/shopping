package com.yuanyuan.spi.logistics;

/** 交接单；供应商不支持时两项都为空。 */
public record HandoverResult(String providerHandoverId, String documentUrl) {}
