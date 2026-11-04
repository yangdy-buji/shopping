package com.yuanyuan.product.api;

import com.yuanyuan.common.model.ServiceType;
import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 服务类产品的说明与适用范围（专题“增值服务”建模），如“窗式空调，BTU ≤ 12000”。
 *
 * @param requiredLicenses 所需资质（STATE_CONTRACTOR、EPA_608 …），派单按服务地州校验（迭代 6 切片 6A）
 * @param completedServiceRefund 主商品退货时已完工服务费的处理：SELLER_FAULT（默认，商家责任才退）/ ALWAYS / NEVER；为空按 SELLER_FAULT
 * @param includes 含的内容（商品页展示）
 * @param excludes 不含的内容（如不含改电路）
 */
public record ServiceSpec(
        ServiceType kind,
        Set<Long> applicableCategoryIds,
        List<AttrRange> attrRanges,
        boolean requiresAppointment,
        boolean sameVisitAsDelivery,
        Set<String> requiredLicenses,
        String completedServiceRefund,
        List<String> includes,
        List<String> excludes) {

    /** 迭代 6 之前的形态（旧 service_spec JSON 反序列化时新字段为空）。 */
    public ServiceSpec(
            ServiceType kind,
            Set<Long> applicableCategoryIds,
            List<AttrRange> attrRanges,
            boolean requiresAppointment,
            boolean sameVisitAsDelivery) {
        this(kind, applicableCategoryIds, attrRanges, requiresAppointment, sameVisitAsDelivery, null, null, null, null);
    }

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
