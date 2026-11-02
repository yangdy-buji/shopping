package com.yuanyuan.product.domain.listing;

import static com.yuanyuan.product.domain.listing.ListingValidator.BATTERY_PACKING;
import static com.yuanyuan.product.domain.listing.ListingValidator.BATTERY_TYPES;
import static com.yuanyuan.product.domain.listing.ListingValidator.HAZMAT_CLASSES;
import static com.yuanyuan.product.domain.listing.ListingValidator.PROP65_TYPES;
import static com.yuanyuan.product.domain.listing.ListingValidator.US_STATES;

import com.yuanyuan.product.domain.listing.ListingDocument.Compliance;
import java.util.List;
import java.util.Set;
import java.util.function.Function;

/** listing-md/v1 合规与配送限制校验：Prop 65、电池、危险品、限运州（自 ListingValidator 拆分）。 */
final class ComplianceChecks extends ListingCheck {

    ComplianceChecks(ListingCheck context) {
        super(context);
    }

    void compliance(boolean categoryUsable) {
        Compliance c = doc.compliance();
        Set<String> flags = categoryUsable ? category.complianceFlags() : Set.of();
        Function<String, Void> require = path -> {
            issues.field(IssueCode.COMPLIANCE_REQUIRED, path, "\"" + path + "\" is required for this category.", path);
            return null;
        };
        if (c == null) {
            if (flags.contains("PROP65")) require.apply("compliance.prop65");
            if (flags.contains("HAZMAT")) require.apply("compliance.hazmat");
            if (flags.contains("BATTERIES")) require.apply("compliance.batteries");
            if (flags.contains("CHILDREN")) require.apply("compliance.children");
            return;
        }
        if (c.prop65() == null) {
            if (flags.contains("PROP65")) require.apply("compliance.prop65");
        } else {
            if (c.prop65().required() == null) {
                require.apply("compliance.prop65.required");
            } else if (c.prop65().required()) {
                if (c.prop65().warningType() == null) {
                    require.apply("compliance.prop65.warningType");
                } else if (!PROP65_TYPES.contains(c.prop65().warningType())) {
                    enumError("compliance.prop65.warningType", c.prop65().warningType(), PROP65_TYPES);
                }
                if (c.prop65().chemicals() == null || c.prop65().chemicals().isEmpty()) {
                    require.apply("compliance.prop65.chemicals");
                }
            }
        }
        if (c.hazmat() == null) {
            if (flags.contains("HAZMAT")) require.apply("compliance.hazmat");
        } else if (c.hazmat().hazmat()) {
            if (c.hazmat().hazmatClass() == null
                    || !HAZMAT_CLASSES.contains(c.hazmat().hazmatClass())) {
                enumError(
                        c.hazmat().unNumber() == null
                                        && present.contains("compliance.hazmat")
                                        && !present.contains("compliance.hazmat.hazmatClass")
                                ? "compliance.hazmat"
                                : "compliance.hazmat.hazmatClass",
                        String.valueOf(c.hazmat().hazmatClass()),
                        concat(List.of("NONE"), HAZMAT_CLASSES));
            }
            if (c.hazmat().unNumber() != null && !c.hazmat().unNumber().matches("UN\\d{4}")) {
                issues.field(
                        IssueCode.FIELD_TYPE,
                        "compliance.hazmat.unNumber",
                        "unNumber must look like UN3481.",
                        "UN + 4 digits");
            }
        }
        if (c.batteries() == null) {
            if (flags.contains("BATTERIES")) require.apply("compliance.batteries");
        } else {
            String type = c.batteries().type();
            if (type == null) {
                require.apply("compliance.batteries.type");
            } else if (!BATTERY_TYPES.contains(type)) {
                enumError("compliance.batteries.type", type, BATTERY_TYPES);
            } else if (!"NONE".equals(type)) {
                if (c.batteries().packing() == null) {
                    require.apply("compliance.batteries.packing");
                } else if (!BATTERY_PACKING.contains(c.batteries().packing())) {
                    enumError("compliance.batteries.packing", c.batteries().packing(), BATTERY_PACKING);
                }
                if (c.batteries().wattHours() != null
                        && c.batteries().wattHours().signum() <= 0) {
                    issues.field(
                            IssueCode.FIELD_TYPE,
                            "compliance.batteries.wattHours",
                            "wattHours must be greater than 0.",
                            "> 0");
                }
            }
        }
        if (c.children() == null) {
            if (flags.contains("CHILDREN")) require.apply("compliance.children");
        } else if (c.children().childrenProduct() == null) {
            require.apply("compliance.children.isChildrenProduct");
        } else if (c.children().childrenProduct()) {
            if (c.children().cpsiaCertNo() == null) require.apply("compliance.children.cpsiaCertNo");
            if (c.children().minAgeMonths() == null) {
                require.apply("compliance.children.minAgeMonths");
            } else if (c.children().minAgeMonths() < 0 || c.children().minAgeMonths() > 216) {
                issues.field(
                        IssueCode.FIELD_TYPE,
                        "compliance.children.minAgeMonths",
                        "minAgeMonths must be 0-216.",
                        "0-216");
            }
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
