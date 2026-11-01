package com.yuanyuan.channel.logistics.domain;

import com.yuanyuan.channel.logistics.api.ChannelLogisticsApi.CreateShipmentResult;
import java.util.Optional;

/**
 * 供应商不支持幂等键时的补偿查询（EasyPost 无 Idempotency-Key）：重试购买前先查上次登记的 Shipment 是否已买到面单，已买则直接返回，避免重复扣费。
 * 另提供服务端下载面单（合并打印）：供应商面单地址可能是浏览器地址，适配器按配置改写为内部可达地址。
 */
public interface PurchaseLookup {

    Optional<CreateShipmentResult> findPurchased(String providerShipmentId);

    byte[] downloadLabel(String labelUrl);
}
