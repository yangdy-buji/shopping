package com.yuanyuan.product.domain.listing;

import static com.yuanyuan.product.domain.listing.ListingValidator.BATTERY_PACKING;
import static com.yuanyuan.product.domain.listing.ListingValidator.BATTERY_TYPES;
import static com.yuanyuan.product.domain.listing.ListingValidator.HAZMAT_CLASSES;
import static com.yuanyuan.product.domain.listing.ListingValidator.PROP65_TYPES;
import static com.yuanyuan.product.domain.listing.ListingValidator.US_STATES;

import com.yuanyuan.product.domain.listing.ListingDocument.Compliance;
import java.util.List;
import java.util.Set;

/** listing-md/v1 合规与配送限制校验：Prop 65、电池、危险品、限运州（自 ListingValidator 拆分）。 */
final class ComplianceChecks extends ListingCheck {

    ComplianceChecks(ListingCheck context) {
        super(context);
    }

    /**
     * 类目合规标记（compliance_flags）要求的项缺失报 COMPLIANCE_REQUIRED；已填写的项逐段检查取值。整个 compliance 缺失时等同于
     * 各段都缺失，问题顺序固定为 prop65 → hazmat → batteries → children。
     */
    void compliance(boolean categoryUsable) {
        Compliance c = doc.compliance();
        Set<String> flags = categoryUsable ? category.complianceFlags() : Set.of();
        prop65(c == null ? null : c.prop65(), flags.contains("PROP65"));
        hazmat(c == null ? null : c.hazmat(), flags.contains("HAZMAT"));
        batteries(c == null ? null : c.batteries(), flags.contains("BATTERIES"));
        children(c == null ? null : c.children(), flags.contains("CHILDREN"));
    }

    private void require(String path) {
        issues.field(
                IssueCode.COMPLIANCE_REQUIRED, path, "\"%s\" is required for this category.".formatted(path), path);
    }

    /** Prop 65：required = true 时须给警示类型与化学物质清单。 */
    private void prop65(Compliance.Prop65 p, boolean requiredByCategory) {
        if (p == null) {
            if (requiredByCategory) require("compliance.prop65");
            return;
        }
        if (p.required() == null) {
            require("compliance.prop65.required");
        } else if (p.required()) {
            if (p.warningType() == null) {
                require("compliance.prop65.warningType");
            } else if (!PROP65_TYPES.contains(p.warningType())) {
                enumError("compliance.prop65.warningType", p.warningType(), PROP65_TYPES);
            }
            if (p.chemicals() == null || p.chemicals().isEmpty()) {
                require("compliance.prop65.chemicals");
            }
        }
    }

    /** 危险品：类别须在清单内（只写了 hazmat 标量时定位到 compliance.hazmat），UN 编号格式 UN + 4 位数字。 */
    private void hazmat(Compliance.Hazmat h, boolean requiredByCategory) {
        if (h == null) {
            if (requiredByCategory) require("compliance.hazmat");
            return;
        }
        if (!h.hazmat()) {
            return;
        }
        if (h.hazmatClass() == null || !HAZMAT_CLASSES.contains(h.hazmatClass())) {
            enumError(
                    h.unNumber() == null
                                    && present.contains("compliance.hazmat")
                                    && !present.contains("compliance.hazmat.hazmatClass")
                            ? "compliance.hazmat"
                            : "compliance.hazmat.hazmatClass",
                    String.valueOf(h.hazmatClass()),
                    concat(List.of("NONE"), HAZMAT_CLASSES));
        }
        if (h.unNumber() != null && !h.unNumber().matches("UN\\d{4}")) {
            issues.field(
                    IssueCode.FIELD_TYPE,
                    "compliance.hazmat.unNumber",
                    "unNumber must look like UN3481.",
                    "UN + 4 digits");
        }
    }

    /** 电池：类型必填；非 NONE 时须给包装方式，瓦时数（若填）必须为正。 */
    private void batteries(Compliance.Batteries b, boolean requiredByCategory) {
        if (b == null) {
            if (requiredByCategory) require("compliance.batteries");
            return;
        }
        String type = b.type();
        if (type == null) {
            require("compliance.batteries.type");
        } else if (!BATTERY_TYPES.contains(type)) {
            enumError("compliance.batteries.type", type, BATTERY_TYPES);
        } else if (!"NONE".equals(type)) {
            if (b.packing() == null) {
                require("compliance.batteries.packing");
            } else if (!BATTERY_PACKING.contains(b.packing())) {
                enumError("compliance.batteries.packing", b.packing(), BATTERY_PACKING);
            }
            if (b.wattHours() != null && b.wattHours().signum() <= 0) {
                issues.field(
                        IssueCode.FIELD_TYPE,
                        "compliance.batteries.wattHours",
                        "wattHours must be greater than 0.",
                        "> 0");
            }
        }
    }

    /** 儿童产品（CPSIA）：须给证书号与适用最小月龄（0–216）。 */
    private void children(Compliance.Children ch, boolean requiredByCategory) {
        if (ch == null) {
            if (requiredByCategory) require("compliance.children");
            return;
        }
        if (ch.childrenProduct() == null) {
            require("compliance.children.isChildrenProduct");
            return;
        }
        if (!ch.childrenProduct()) {
            return;
        }
        if (ch.cpsiaCertNo() == null) require("compliance.children.cpsiaCertNo");
        if (ch.minAgeMonths() == null) {
            require("compliance.children.minAgeMonths");
        } else if (ch.minAgeMonths() < 0 || ch.minAgeMonths() > 216) {
            issues.field(
                    IssueCode.FIELD_TYPE, "compliance.children.minAgeMonths", "minAgeMonths must be 0-216.", "0-216");
        }
    }

    void shipRestriction() {
        Compliance c = doc.compliance();
        boolean hazmat = c != null && c.hazmat() != null && c.hazmat().hazmat();
        if (c != null && c.batteries() != null && !hazmat) {
            String type = c.batteries().type();
            boolean standaloneLithium = "LITHIUM_ION".equals(type)
                    && "STANDALONE".equals(c.batteries().packing());
            if ("LITHIUM_METAL".equals(type) || standaloneLithium) {
                issues.field(
                        IssueCode.SHIP_RESTRICTION_CONFLICT,
                        "compliance.hazmat",
                        "Lithium batteries " + (standaloneLithium ? "shipped on their own" : "(lithium metal)")
                                + " need a hazmat class.",
                        "compliance.hazmat.hazmatClass, e.g. CLASS_9");
            }
        }
        var sr = doc.shipRestriction();
        if (sr == null) {
            return;
        }
        for (String s : sr.blockedStates()) {
            if (!US_STATES.contains(s)) {
                enumError("shipRestriction.blockedStates", s, List.of("two-letter US state codes"));
            }
        }
        if (hazmat && Boolean.FALSE.equals(sr.noApoFpo())) {
            issues.field(
                    IssueCode.SHIP_RESTRICTION_CONFLICT,
                    "shipRestriction.noApoFpo",
                    "Hazmat items can't ship to APO/FPO addresses.",
                    "noApoFpo: true");
        }
    }
}
