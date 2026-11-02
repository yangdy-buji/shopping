package com.yuanyuan.product.domain.listing;

import static com.yuanyuan.product.domain.listing.ListingValidator.CODE_PATTERN;
import static com.yuanyuan.product.domain.listing.ListingValidator.MAX_VARIANTS;

import com.yuanyuan.product.domain.listing.ListingCatalog.Attribute;
import com.yuanyuan.product.domain.listing.ListingCatalog.GtinMapping;
import com.yuanyuan.product.domain.listing.ListingDocument.Variant;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;

/** listing-md/v1 变体校验：GTIN、SKU 归属、变体属性与重复检查（自 ListingValidator 拆分）。 */
final class VariantChecks extends ListingCheck {

    VariantChecks(ListingCheck context) {
        super(context);
    }

    List<Variant> variants(boolean categoryUsable) {
        if (doc.variants().isEmpty()) {
            if (!issues.has(IssueCode.FIELD_TYPE, "variants")) {
                issues.field(
                        IssueCode.FIELD_REQUIRED, "variants", "At least one variant is required.", "variants: [ ... ]");
            }
            return List.of();
        }
        if (doc.variants().size() > MAX_VARIANTS) {
            issues.field(
                    IssueCode.FIELD_TYPE,
                    "variants",
                    "At most " + MAX_VARIANTS + " variants per document.",
                    "<= " + MAX_VARIANTS);
        }
        boolean physical = doc.offer() == null
                || doc.offer().fulfillmentType() == null
                || "PHYSICAL".equals(doc.offer().fulfillmentType());
        Map<String, Attribute> dims = new LinkedHashMap<>();
        if (categoryUsable) {
            category.variantAttributes().forEach(a -> dims.put(a.code(), a));
        }
        Set<String> firstKeys = doc.variants().getFirst().variantAttrs().keySet();
        Map<String, Integer> skus = new HashMap<>();
        Map<String, Integer> gtins = new HashMap<>();
        Map<String, Integer> combos = new HashMap<>();
        Long familyOfFirstGtin = null;
        List<Variant> out = new ArrayList<>();
        for (int i = 0; i < doc.variants().size(); i++) {
            Variant v = doc.variants().get(i);
            String p = "variants[" + i + "]";
            // sellerSku
            if (!missing(p + ".sellerSku", v.sellerSku())) {
                if (!v.sellerSku().matches(CODE_PATTERN)) {
                    issues.field(
                            IssueCode.FIELD_TYPE,
                            p + ".sellerSku",
                            "sellerSku must be 1-64 letters, digits, '.', '_' or '-'.",
                            CODE_PATTERN);
                } else if (skus.containsKey(v.sellerSku())) {
                    issues.field(
                            IssueCode.SKU_CONFLICT,
                            p + ".sellerSku",
                            "sellerSku " + v.sellerSku() + " is repeated (also variants[" + skus.get(v.sellerSku())
                                    + "]).",
                            "a unique sellerSku per variant");
                } else {
                    skus.put(v.sellerSku(), i);
                    skuOwnership(v, p);
                }
            }
            // GTIN
            String gtin = v.gtin();
            if (gtin != null) {
                if (!Gtin.isWellFormed(gtin)) {
                    issues.field(
                            IssueCode.GTIN_CHECKSUM_INVALID,
                            p + ".gtin",
                            "GTIN must be 12, 13 or 14 digits.",
                            "12, 13 or 14 digits with a valid GS1 check digit");
                } else if (!Gtin.hasValidCheckDigit(gtin)) {
                    issues.field(
                            IssueCode.GTIN_CHECKSUM_INVALID,
                            p + ".gtin",
                            "The GTIN check digit is wrong.",
                            "12, 13 or 14 digits with a valid GS1 check digit");
                } else {
                    gtin = Gtin.normalize(gtin);
                    if (gtins.containsKey(gtin)) {
                        issues.field(
                                IssueCode.GTIN_IN_USE,
                                p + ".gtin",
                                "GTIN is repeated (also variants[" + gtins.get(gtin) + "]).",
                                "a distinct GTIN per variant");
                    } else {
                        gtins.put(gtin, i);
                        Optional<GtinMapping> m = lookups.productByGtin(gtin);
                        if (m.isPresent()) {
                            GtinMapping mapping = m.get();
                            String conflict = gtinConflict(mapping, v, familyOfFirstGtin);
                            if (conflict != null) {
                                issues.field(
                                        IssueCode.GTIN_IN_USE,
                                        p + ".gtin",
                                        conflict,
                                        "a GTIN that identifies this variant");
                            } else if (familyOfFirstGtin == null) {
                                familyOfFirstGtin = mapping.familyId();
                            }
                        }
                    }
                }
            }
            // 变体维度
            if (categoryUsable) {
                for (String key : v.variantAttrs().keySet()) {
                    String vp = p + ".variantAttrs." + key;
                    Attribute a = dims.get(key);
                    if (a == null) {
                        issues.field(
                                IssueCode.ENUM_NOT_ALLOWED,
                                vp,
                                "\"" + key + "\" is not a variant attribute of this category.",
                                String.join(", ", dims.keySet()));
                    } else if (a.isEnum()
                            && !a.allowedValues().isEmpty()
                            && !a.allowedValues().contains(v.variantAttrs().get(key))) {
                        enumError(vp, v.variantAttrs().get(key), a.allowedValues());
                    }
                }
                if (doc.variants().size() > 1 || !v.variantAttrs().isEmpty()) {
                    Set<String> expected = doc.variants().size() > 1
                            ? firstKeys
                            : v.variantAttrs().keySet();
                    if (doc.variants().size() > 1 && expected.isEmpty() && !dims.isEmpty() && i == 0) {
                        issues.field(
                                IssueCode.FIELD_REQUIRED,
                                p + ".variantAttrs",
                                "Variants must differ by variant attributes.",
                                String.join(", ", dims.keySet()));
                    }
                    for (String k : expected) {
                        if (!v.variantAttrs().containsKey(k) && dims.containsKey(k)) {
                            issues.field(
                                    IssueCode.FIELD_REQUIRED,
                                    p + ".variantAttrs." + k,
                                    "Variant attribute \"" + k + "\" is missing; all variants use the same dimensions.",
                                    k);
                        }
                    }
                }
            }
            String combo = new TreeMap<>(v.variantAttrs()).toString();
            if (combos.containsKey(combo)) {
                issues.field(
                        IssueCode.VARIANT_DUPLICATE,
                        p + ".variantAttrs",
                        "Same variant attributes as variants[" + combos.get(combo) + "].",
                        "a distinct combination");
            } else {
                combos.put(combo, i);
            }
            // 物流参数
            if (physical) {
                if (!missing(p + ".weightLb", v.weightLb()) && !positive(v.weightLb(), new BigDecimal("2000"))) {
                    issues.field(
                            IssueCode.FIELD_TYPE,
                            p + ".weightLb",
                            "weightLb must be greater than 0 and at most 2000.",
                            "number in lb, (0, 2000]");
                }
                if (!missing(p + ".packageDimsIn", v.packageDimsIn())
                        && v.packageDimsIn().stream().anyMatch(d -> !positive(d, new BigDecimal("300")))) {
                    issues.field(
                            IssueCode.FIELD_TYPE,
                            p + ".packageDimsIn",
                            "Each dimension must be greater than 0 and at most 300 inches.",
                            "[length, width, height] in inches");
                }
            }
            if (v.handlingDays() != null && (v.handlingDays() < 0 || v.handlingDays() > 30)) {
                issues.field(
                        IssueCode.FIELD_TYPE, p + ".handlingDays", "handlingDays must be between 0 and 30.", "0-30");
            }
            out.add(new Variant(
                    v.offerId(),
                    v.sellerSku(),
                    gtin,
                    v.variantAttrs(),
                    v.weightLb(),
                    v.packageDimsIn(),
                    v.handlingDays()));
        }
        return out;
    }

    String gtinConflict(GtinMapping mapping, Variant v, Long familyOfFirstGtin) {
        for (Map.Entry<String, String> e : mapping.variantAttrs().entrySet()) {
            String mine = v.variantAttrs().get(e.getKey());
            if (mine != null && !mine.equalsIgnoreCase(e.getValue())) {
                return "This GTIN belongs to another variant in the catalog (" + e.getKey() + " = " + e.getValue()
                        + ").";
            }
        }
        if (familyOfFirstGtin != null && familyOfFirstGtin != mapping.familyId()) {
            return "This GTIN belongs to a different product family than the other variants.";
        }
        return null;
    }

    void skuOwnership(Variant v, String p) {
        Optional<String> ref = lookups.externalRefOfSku(v.sellerSku());
        if (ref.isPresent()) {
            if (doc.externalRef() != null && !ref.get().equals(doc.externalRef())) {
                issues.field(
                        IssueCode.SKU_CONFLICT,
                        p + ".sellerSku",
                        "sellerSku " + v.sellerSku() + " belongs to externalRef " + ref.get() + ".",
                        "a sellerSku not used by another product family");
            }
            return;
        }
        lookups.offerBySellerSku(v.sellerSku()).ifPresent(owner -> {
            if (v.offerId() == null || v.offerId() != owner.offerId()) {
                issues.field(
                        IssueCode.SKU_CONFLICT,
                        p + ".sellerSku",
                        "sellerSku " + v.sellerSku() + " already belongs to offer " + owner.offerId() + ".",
                        "the offerId of that offer, or a new sellerSku");
            }
        });
    }
}
