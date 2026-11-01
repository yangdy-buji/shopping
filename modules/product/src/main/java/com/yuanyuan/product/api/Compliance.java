package com.yuanyuan.product.api;

import java.math.BigDecimal;
import java.util.List;

/** 合规信息，与发品协议 compliance 一一映射；履约按 hazmat 与 batteries 过滤承运服务。ageRestricted 一期不启用。 */
public record Compliance(
        Prop65 prop65,
        Hazmat hazmat,
        Batteries batteries,
        Children children,
        AgeRestriction ageRestricted,
        String recallNo) {

    /** @param warningType CANCER / REPRO / BOTH */
    public record Prop65(boolean required, String warningType, List<String> chemicals) {}

    public record Hazmat(boolean hazmat, String hazmatClass, String unNumber) {}

    /**
     * @param type NONE / LITHIUM_ION / LITHIUM_METAL / ALKALINE
     * @param packing STANDALONE / IN_EQUIPMENT / WITH_EQUIPMENT
     */
    public record Batteries(String type, String packing, BigDecimal wattHours) {}

    public record Children(boolean childrenProduct, String cpsiaCertNo, Integer minAgeMonths) {}

    public record AgeRestriction(int minAge) {}
}
