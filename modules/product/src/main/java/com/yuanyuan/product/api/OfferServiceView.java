package com.yuanyuan.product.api;

/** offer 搭配的服务（迭代 6 送装实现；本迭代恒为空列表）。mode：INCLUDED / OPTIONAL。 */
public record OfferServiceView(
        long serviceOfferId,
        long serviceProductId,
        ServiceType kind,
        String mode,
        boolean defaultSelected,
        String title) {}
