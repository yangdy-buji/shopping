package com.yuanyuan.product.api;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** 服务类产品的适用范围，如“窗式空调，BTU ≤ 12000”。offer 搭配服务（迭代 6）据此判定。 */
public record ServiceSpec(
        ServiceType kind,
        Set<Long> applicableCategoryIds,
        List<AttrRange> attrRanges,
        boolean requiresAppointment,
        boolean sameVisitAsDelivery) {

    public record AttrRange(long attrId, BigDecimal min, BigDecimal max) {}

    /** 类目命中且每个属性区间都满足（缺少该数值属性视为不满足）。 */
    public boolean appliesTo(long categoryId, Map<Long, BigDecimal> numericAttrs) {
        if (applicableCategoryIds != null
                && !applicableCategoryIds.isEmpty()
                && !applicableCategoryIds.contains(categoryId)) {
            return false;
        }
        if (attrRanges == null) {
            return true;
        }
        for (AttrRange r : attrRanges) {
            BigDecimal v = numericAttrs.get(r.attrId());
            if (v == null
                    || (r.min() != null && v.compareTo(r.min()) < 0)
                    || (r.max() != null && v.compareTo(r.max()) > 0)) {
                return false;
            }
        }
        return true;
    }
}
