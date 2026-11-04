package com.yuanyuan.product.api;

import com.yuanyuan.common.model.ServiceType;
import java.util.List;
import java.util.Set;

/**
 * offer 搭配的服务（offer_service，迭代 6 切片 6A）。
 *
 * @param mode INCLUDED 含在售价中、默认勾选不可去掉 / OPTIONAL 可选加购
 * @param exclusiveGroup 互斥组（安装与送装一体二选一），可空
 * @param requiresOnSite 依赖上门类服务（旧机回收）
 * @param completedServiceRefund SELLER_FAULT / ALWAYS / NEVER
 */
public record OfferServiceView(
        long serviceOfferId,
        long serviceProductId,
        ServiceType kind,
        String mode,
        boolean defaultSelected,
        String title,
        String exclusiveGroup,
        boolean requiresOnSite,
        Set<String> requiredLicenses,
        String completedServiceRefund,
        List<String> includes,
        List<String> excludes) {

    /** 只有类型与方式的构造。 */
    public OfferServiceView(
            long serviceOfferId,
            long serviceProductId,
            ServiceType kind,
            String mode,
            boolean defaultSelected,
            String title) {
        this(
                serviceOfferId,
                serviceProductId,
                kind,
                mode,
                defaultSelected,
                title,
                null,
                false,
                Set.of(),
                null,
                List.of(),
                List.of());
    }
}
