package com.yuanyuan.spi.logistics;

/**
 * @param idempotencyKey 平台生成的幂等键（包裹的 idempotency_key）；供应商不支持幂等键时由平台登记与查已购保证不重复购买
 * @param draft 包裹与收发件人；带了 {@code rateId} 时供应商可能不再使用
 * @param rateId 比价返回的报价引用；为空时包先比价、取最低价
 * @param labelFormat PDF / ZPL
 * @param reference 发货单号或售后单号
 */
public record CreateShipmentRequest(
        String idempotencyKey, ShipmentDraft draft, String rateId, String labelFormat, String reference) {}
