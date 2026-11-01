package com.yuanyuan.product.domain.listing;

import com.yuanyuan.product.api.ListingProtocolApi.IssueSeverity;
import com.yuanyuan.product.domain.listing.ListingCatalog.Attribute;
import com.yuanyuan.product.domain.listing.ListingCatalog.Category;
import com.yuanyuan.product.domain.listing.ListingCatalog.GtinMapping;
import com.yuanyuan.product.domain.listing.ListingDocument.AttrValue;
import com.yuanyuan.product.domain.listing.ListingDocument.Compliance;
import com.yuanyuan.product.domain.listing.ListingDocument.Image;
import com.yuanyuan.product.domain.listing.ListingDocument.Offer;
import com.yuanyuan.product.domain.listing.ListingDocument.SpecRow;
import com.yuanyuan.product.domain.listing.ListingDocument.Variant;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.Function;

/**
 * listing-md/v1 同步校验器（只有一个校验器：开放接口、MCP、站内发品助手与管理后台表单共用）。
 * 输入解析结果与外部事实，输出全部 Issue 与规范化后的文档（GTIN 规范为 14 位、Specifications 中能对应属性编码的行并入 attributes、
 * 成色缺省 NEW）。revision 连续性由应用层按提交记录检查。
 */
public final class ListingValidator {

    public static final int TITLE_MAX = 150;
    public static final int MIN_FEATURES = 3;
    public static final int MAX_FEATURES = 7;
    public static final int MAX_VARIANTS = 100;
    public static final int MAX_IMAGES = 30;
    public static final int MIN_IMAGE_SIDE = 1000;
    public static final int MIN_WHITE_PERMILLE = 900;

    static final List<String> IMAGE_ROLES = List.of("MAIN", "GALLERY");
    static final List<String> IMAGE_SOURCES =
            List.of("MANUFACTURER", "OWN_PHOTO", "SUPPLIER_LICENSED", "BRAND_PROVIDED");
    static final List<String> CONDITIONS = List.of("NEW");
    static final List<String> FULFILLMENT_TYPES = List.of("PHYSICAL", "VOUCHER", "CREDENTIAL");
    static final List<String> DELIVERY_MODES = List.of("PLATFORM", "SELLER");
    static final List<String> SERVICE_MODES = List.of("INCLUDED", "OPTIONAL");
    static final List<String> NET_UNITS = List.of("OZ", "FL_OZ", "LB", "CT");
    static final List<String> PROP65_TYPES = List.of("CANCER", "REPRO", "BOTH");
    static final List<String> BATTERY_TYPES = List.of("NONE", "LITHIUM_ION", "LITHIUM_METAL", "ALKALINE");
    static final List<String> BATTERY_PACKING = List.of("STANDALONE", "IN_EQUIPMENT", "WITH_EQUIPMENT");
    static final List<String> HAZMAT_CLASSES = List.of(
            "LIMITED_QUANTITY",
            "CLASS_1",
            "CLASS_2",
            "CLASS_3",
            "CLASS_4",
            "CLASS_5",
            "CLASS_6",
            "CLASS_7",
            "CLASS_8",
            "CLASS_9");
    static final Set<String> US_STATES = Set.of(
            "AL", "AK", "AZ", "AR", "CA", "CO", "CT", "DE", "FL", "GA", "HI", "ID", "IL", "IN", "IA", "KS", "KY", "LA",
            "ME", "MD", "MA", "MI", "MN", "MS", "MO", "MT", "NE", "NV", "NH", "NJ", "NM", "NY", "NC", "ND", "OH", "OK",
            "OR", "PA", "RI", "SC", "SD", "TN", "TX", "UT", "VT", "VA", "WA", "WV", "WI", "WY", "DC", "PR", "GU", "VI",
            "AS", "MP", "AA", "AE", "AP");
    static final String CODE_PATTERN = "[A-Za-z0-9][A-Za-z0-9._\\-]{0,63}";

    public record Validated(ListingDocument doc, List<com.yuanyuan.product.api.ListingProtocolApi.Issue> issues) {

        public boolean passed() {
            return issues.stream().noneMatch(i -> i.severity() == IssueSeverity.ERROR);
        }
    }

    public Validated validate(ListingMarkdownParser.Parsed parsed, ValidationLookups lookups) {
        Issues issues = new Issues(parsed.fieldLines(), parsed.sectionLines());
        issues.addAll(parsed.issues());
        if (parsed.fatal()) {
            return new Validated(null, issues.list());
        }
        Run run = new Run(parsed, lookups, issues);
        ListingDocument normalized = run.go();
        return new Validated(normalized, issues.list());
    }

    /** 一次校验的上下文。 */
    private static final class Run {
        final ListingDocument doc;
        final Set<String> present;
        final ValidationLookups lookups;
        final Issues issues;
        Category category;

        Run(ListingMarkdownParser.Parsed parsed, ValidationLookups lookups, Issues issues) {
            this.doc = parsed.doc();
            this.present = parsed.presentFields();
            this.lookups = lookups;
            this.issues = issues;
            this.sectionLines = parsed.sectionLines();
            this.rawLines = parsed.rawLines();
        }

        ListingDocument go() {
            header();
            boolean categoryUsable = category();
            List<Variant> variants = variants(categoryUsable);
            Map<String, AttrValue> attrs = new LinkedHashMap<>(doc.attributes());
            List<SpecRow> specs = new ArrayList<>(doc.specifications());
            if (categoryUsable) {
                attributes(attrs);
                mergeSpecifications(attrs, specs);
            }
            netContent(categoryUsable);
            images(variants);
            compliance(categoryUsable);
            shipRestriction();
            Offer offer = offer();
            serviceOptions();
            body();
            return new ListingDocument(
                    doc.specVersion(),
                    doc.categorySpecEtag(),
                    doc.externalRef(),
                    doc.revision(),
                    doc.categoryId(),
                    doc.brand(),
                    doc.modelNumber(),
                    variants,
                    attrs,
                    doc.netContent(),
                    doc.images(),
                    doc.compliance(),
                    doc.shipRestriction(),
                    offer,
                    doc.serviceOptions(),
                    doc.publish(),
                    doc.title(),
                    doc.keyFeatures(),
                    doc.description(),
                    specs,
                    doc.inTheBox(),
                    doc.sources());
        }

        // -------------------------------------------------------------- 头部基础字段

        void header() {
            if (missing("specVersion", doc.specVersion())) {
                // 已报
            } else if (!doc.specVersion().equals(com.yuanyuan.product.api.ListingProtocolApi.SPEC_VERSION)) {
                enumError(
                        "specVersion",
                        doc.specVersion(),
                        List.of(com.yuanyuan.product.api.ListingProtocolApi.SPEC_VERSION));
            }
            missing("categorySpecEtag", doc.categorySpecEtag());
            if (!missing("externalRef", doc.externalRef()) && !doc.externalRef().matches(CODE_PATTERN)) {
                issues.field(
                        IssueCode.FIELD_TYPE,
                        "externalRef",
                        "externalRef must be 1-64 letters, digits, '.', '_' or '-'.",
                        CODE_PATTERN);
            }
            if (!missing("revision", doc.revision()) && doc.revision() < 1) {
                issues.field(IssueCode.FIELD_TYPE, "revision", "revision must be 1 or greater.", "integer >= 1");
            }
            missing("brand", doc.brand());
            if (doc.brand() != null && doc.brand().length() > 128) {
                tooLong("brand", 128);
            }
            if (doc.modelNumber() != null && doc.modelNumber().length() > 128) {
                tooLong("modelNumber", 128);
            }
        }

        boolean category() {
            if (missing("categoryId", doc.categoryId())) {
                return false;
            }
            Optional<Category> c = lookups.category(doc.categoryId());
            if (c.isEmpty() || !c.get().enabled()) {
                issues.field(
                        IssueCode.ENUM_NOT_ALLOWED,
                        "categoryId",
                        "Category " + doc.categoryId() + " doesn't exist or is disabled.",
                        "a leaf categoryId from category search");
                return false;
            }
            category = c.get();
            if (!category.leaf()) {
                issues.field(
                        IssueCode.CATEGORY_NOT_LEAF,
                        "categoryId",
                        "Category \"" + category.path() + "\" is not a leaf category.",
                        "a leaf categoryId");
                return false;
            }
            if (category.restrictedType() != null
                    && ListingCatalog.PHASE1_RESTRICTED.contains(category.restrictedType())) {
                issues.field(
                        IssueCode.PHASE1_CATEGORY_NOT_ALLOWED,
                        "categoryId",
                        "Category \"" + category.path() + "\" (" + category.restrictedType()
                                + ") can't be listed in phase 1.",
                        "a category that is not age-restricted, food or perishable");
                return false;
            }
            if (doc.categorySpecEtag() != null) {
                String current = lookups.currentSpecEtag(category);
                if (!doc.categorySpecEtag().equals(current)) {
                    issues.field(
                            IssueCode.SPEC_VERSION_STALE,
                            "categorySpecEtag",
                            "The category spec has changed (current ETag " + current + ").",
                            current);
                }
            }
            return true;
        }

        // -------------------------------------------------------------- 变体

        List<Variant> variants(boolean categoryUsable) {
            if (doc.variants().isEmpty()) {
                if (!issues.has(IssueCode.FIELD_TYPE, "variants")) {
                    issues.field(
                            IssueCode.FIELD_REQUIRED,
                            "variants",
                            "At least one variant is required.",
                            "variants: [ ... ]");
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
                                        "Variant attribute \"" + k
                                                + "\" is missing; all variants use the same dimensions.",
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
                            IssueCode.FIELD_TYPE,
                            p + ".handlingDays",
                            "handlingDays must be between 0 and 30.",
                            "0-30");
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

        // -------------------------------------------------------------- 类目属性

        void attributes(Map<String, AttrValue> attrs) {
            for (Map.Entry<String, AttrValue> e : new ArrayList<>(attrs.entrySet())) {
                String code = e.getKey();
                String p = "attributes." + code;
                Optional<Attribute> a = category.attribute(code);
                if (a.isEmpty()) {
                    issues.field(
                            IssueCode.ENUM_NOT_ALLOWED,
                            p,
                            "\"" + code + "\" is not an attribute of this category.",
                            String.join(
                                    ", ",
                                    category.nonVariantAttributes().stream()
                                            .map(Attribute::code)
                                            .toList()));
                    attrs.remove(code);
                    continue;
                }
                if (a.get().isVariant()) {
                    issues.field(
                            IssueCode.FIELD_TYPE,
                            p,
                            "\"" + code + "\" is a variant attribute; put it in variants[].variantAttrs.",
                            "variants[].variantAttrs." + code);
                    attrs.remove(code);
                    continue;
                }
                if (!attributeValue(a.get(), e.getValue(), p)) {
                    attrs.remove(code);
                }
            }
            for (Attribute a : category.nonVariantAttributes()) {
                if (a.required() && !attrs.containsKey(a.code())) {
                    issues.field(
                            IssueCode.FIELD_REQUIRED,
                            "attributes." + a.code(),
                            "Attribute \"" + a.code() + "\" (" + a.name() + ") is required for this category.",
                            describe(a));
                }
            }
        }

        /** 按输入类型检查属性值；不合法返回 false（已报错）。 */
        boolean attributeValue(Attribute a, AttrValue v, String p) {
            switch (a.inputType()) {
                case "SINGLE" -> {
                    if (v.values().size() != 1) {
                        issues.field(
                                IssueCode.FIELD_TYPE, p, "\"" + a.code() + "\" takes a single value.", describe(a));
                        return false;
                    }
                    if (!a.allowedValues().isEmpty()
                            && !a.allowedValues().contains(v.values().getFirst())) {
                        enumError(p, v.values().getFirst(), a.allowedValues());
                        return false;
                    }
                }
                case "MULTI" -> {
                    if (v.values().isEmpty()) {
                        issues.field(
                                IssueCode.FIELD_TYPE, p, "\"" + a.code() + "\" needs at least one value.", describe(a));
                        return false;
                    }
                    for (String s : v.values()) {
                        if (!a.allowedValues().isEmpty() && !a.allowedValues().contains(s)) {
                            enumError(p, s, a.allowedValues());
                            return false;
                        }
                    }
                }
                case "NUMBER" -> {
                    if (v.number() == null) {
                        issues.field(
                                IssueCode.FIELD_TYPE,
                                p,
                                "\"" + a.code() + "\" must be a number"
                                        + (a.unit() == null ? "." : " in " + a.unit() + "."),
                                describe(a));
                        return false;
                    }
                    if (v.unit() != null && (a.unit() == null || !a.unit().equalsIgnoreCase(v.unit()))) {
                        issues.field(
                                IssueCode.UNIT_INVALID,
                                p,
                                "Unit \"" + v.unit() + "\" is not allowed for \"" + a.code() + "\".",
                                a.unit() == null ? "a plain number" : a.unit());
                        return false;
                    }
                }
                default -> {
                    if (v.values().size() != 1 || v.values().getFirst().length() > 255) {
                        issues.field(
                                IssueCode.FIELD_TYPE,
                                p,
                                "\"" + a.code() + "\" takes one text value of up to 255 characters.",
                                describe(a));
                        return false;
                    }
                }
            }
            return true;
        }

        /** Specifications 中名称等于属性编码或属性名的行：头部没写则并入属性，写了且不同则 WARNING（以头部为准）。 */
        void mergeSpecifications(Map<String, AttrValue> attrs, List<SpecRow> specs) {
            Map<String, Attribute> byName = new HashMap<>();
            for (Attribute a : category.nonVariantAttributes()) {
                byName.put(a.code().toLowerCase(), a);
                byName.put(a.name().toLowerCase(), a);
            }
            for (SpecRow row : new ArrayList<>(specs)) {
                Attribute a = byName.get(row.name().toLowerCase());
                if (a == null) {
                    continue;
                }
                AttrValue header = attrs.get(a.code());
                if (header != null) {
                    String headerText = header.number() != null && header.unit() == null
                            ? header.number().stripTrailingZeros().toPlainString()
                            : String.join(", ", header.values());
                    if (!headerText.equalsIgnoreCase(row.value())) {
                        issues.section(
                                IssueCode.SPECIFICATION_CONFLICT,
                                "Specifications",
                                row.line(),
                                "Row \"" + row.name() + "\" (" + row.value() + ") conflicts with attributes." + a.code()
                                        + " (" + headerText + "); the front matter wins.",
                                headerText);
                    }
                    specs.remove(row);
                    continue;
                }
                AttrValue candidate = "MULTI".equals(a.inputType())
                        ? new AttrValue(List.of(row.value().split("\\s*,\\s*")), null, null)
                        : AttrValue.text(row.value());
                if ("NUMBER".equals(a.inputType())) {
                    try {
                        candidate = new AttrValue(
                                List.of(row.value()), new BigDecimal(row.value().trim()), null);
                    } catch (NumberFormatException e) {
                        continue;
                    }
                }
                if (fits(a, candidate)) {
                    attrs.put(a.code(), candidate);
                    specs.remove(row);
                }
            }
        }

        boolean fits(Attribute a, AttrValue v) {
            if (!a.isEnum() || a.allowedValues().isEmpty()) {
                return "MULTI".equals(a.inputType()) || v.values().size() == 1;
            }
            return v.values().stream().allMatch(a.allowedValues()::contains)
                    && ("MULTI".equals(a.inputType()) || v.values().size() == 1);
        }

        void netContent(boolean categoryUsable) {
            var nc = doc.netContent();
            if (nc == null) {
                if (categoryUsable
                        && category.netContentRequired()
                        && !issues.has(IssueCode.FIELD_TYPE, "netContent")) {
                    issues.field(
                            IssueCode.FIELD_REQUIRED,
                            "netContent",
                            "netContent is required for this category.",
                            "{value, unit: OZ | FL_OZ | LB | CT, unitCount}");
                }
                return;
            }
            if (!missing("netContent.value", nc.value()) && nc.value().signum() <= 0) {
                issues.field(
                        IssueCode.FIELD_TYPE, "netContent.value", "netContent.value must be greater than 0.", "> 0");
            }
            if (!missing("netContent.unit", nc.unit()) && !NET_UNITS.contains(nc.unit())) {
                issues.field(
                        IssueCode.UNIT_INVALID,
                        "netContent.unit",
                        "Unit \"" + nc.unit() + "\" is not allowed.",
                        String.join(" / ", NET_UNITS));
            }
            if (nc.unitCount() != null && nc.unitCount() < 1) {
                issues.field(IssueCode.FIELD_TYPE, "netContent.unitCount", "unitCount must be 1 or greater.", ">= 1");
            }
        }

        // -------------------------------------------------------------- 图片

        void images(List<Variant> variants) {
            if (doc.images().isEmpty()) {
                if (!issues.has(IssueCode.FIELD_TYPE, "images")) {
                    issues.field(
                            IssueCode.FIELD_REQUIRED,
                            "images",
                            "At least one image with role MAIN is required.",
                            "images: [{url, role: MAIN, source}]");
                }
                return;
            }
            if (doc.images().size() > MAX_IMAGES) {
                issues.field(IssueCode.FIELD_TYPE, "images", "At most " + MAX_IMAGES + " images.", "<= " + MAX_IMAGES);
            }
            Set<String> skus = new HashSet<>();
            variants.forEach(v -> {
                if (v.sellerSku() != null) {
                    skus.add(v.sellerSku());
                }
            });
            boolean hasMain = false;
            for (int i = 0; i < doc.images().size(); i++) {
                Image img = doc.images().get(i);
                String p = "images[" + i + "]";
                if (img.url() == null && img.uploadId() == null) {
                    issues.field(
                            IssueCode.FIELD_REQUIRED,
                            p + ".url",
                            "Each image needs url or uploadId.",
                            "url or uploadId");
                    continue;
                }
                if (img.url() != null && img.uploadId() != null) {
                    issues.field(IssueCode.FIELD_TYPE, p, "Use either url or uploadId, not both.", "url or uploadId");
                }
                if (!missing(p + ".role", img.role())) {
                    if (!IMAGE_ROLES.contains(img.role())) {
                        enumError(p + ".role", img.role(), IMAGE_ROLES);
                    } else if ("MAIN".equals(img.role())) {
                        hasMain = true;
                    }
                }
                if (img.source() == null) {
                    issues.field(
                            IssueCode.IMAGE_SOURCE_MISSING,
                            p + ".source",
                            "The image source is not declared.",
                            String.join(" / ", IMAGE_SOURCES));
                } else if (!IMAGE_SOURCES.contains(img.source())) {
                    enumError(p + ".source", img.source(), IMAGE_SOURCES);
                }
                for (String s : img.variantSkus()) {
                    if (!skus.contains(s)) {
                        enumError(p + ".variantSkus", s, List.copyOf(skus));
                    }
                }
                if (img.altText() != null && img.altText().length() > 255) {
                    tooLong(p + ".altText", 255);
                }
                if (img.url() != null && !img.url().matches("(?i)https?://\\S+")) {
                    issues.field(IssueCode.FIELD_TYPE, p + ".url", "Image url must be an http(s) URL.", "https://…");
                    continue;
                }
                ValidationLookups.ImageCheck check = lookups.inspectImage(img);
                if (!check.fetched()) {
                    issues.field(
                            IssueCode.IMAGE_FETCH_FAILED,
                            p + (img.url() != null ? ".url" : ".uploadId"),
                            "The image can't be used: " + check.reason() + ".",
                            "a public JPEG or PNG");
                    continue;
                }
                if (Math.max(check.width(), check.height()) < MIN_IMAGE_SIDE) {
                    issues.field(
                            IssueCode.IMAGE_TOO_SMALL,
                            p + (img.url() != null ? ".url" : ".uploadId"),
                            "The image is " + check.width() + "x" + check.height() + " pixels.",
                            "longer side >= " + MIN_IMAGE_SIDE + " pixels");
                }
                if ("MAIN".equals(img.role()) && check.whiteBorderPermille() < MIN_WHITE_PERMILLE) {
                    issues.field(
                            IssueCode.IMAGE_MAIN_BACKGROUND,
                            p + (img.url() != null ? ".url" : ".uploadId"),
                            "The MAIN image background is not pure white.",
                            "pure white background (RGB 255,255,255)");
                }
            }
            if (!hasMain) {
                issues.field(
                        IssueCode.FIELD_REQUIRED, "images", "At least one image must have role MAIN.", "role: MAIN");
            }
        }

        // -------------------------------------------------------------- 合规与配送限制

        void compliance(boolean categoryUsable) {
            Compliance c = doc.compliance();
            Set<String> flags = categoryUsable ? category.complianceFlags() : Set.of();
            Function<String, Void> require = path -> {
                issues.field(
                        IssueCode.COMPLIANCE_REQUIRED, path, "\"" + path + "\" is required for this category.", path);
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

        // -------------------------------------------------------------- offer 与服务

        Offer offer() {
            Offer o = doc.offer();
            if (o == null) {
                if (!issues.has(IssueCode.FIELD_TYPE, "offer")) {
                    issues.field(
                            IssueCode.FIELD_REQUIRED,
                            "offer",
                            "The offer section is required.",
                            "offer: {itemCondition, fulfillmentType, deliveryModes, ...}");
                }
                return null;
            }
            String condition = o.itemCondition() == null ? "NEW" : o.itemCondition();
            if (!CONDITIONS.contains(condition)) {
                enumError("offer.itemCondition", condition, CONDITIONS);
            }
            if (!missing("offer.fulfillmentType", o.fulfillmentType())
                    && !FULFILLMENT_TYPES.contains(o.fulfillmentType())) {
                enumError("offer.fulfillmentType", o.fulfillmentType(), FULFILLMENT_TYPES);
            }
            for (String m : o.deliveryModes()) {
                if (!DELIVERY_MODES.contains(m)) {
                    enumError("offer.deliveryModes", m, DELIVERY_MODES);
                }
            }
            if (o.warrantyTermsId() != null && !lookups.warrantyTermsUsable(o.warrantyTermsId())) {
                issues.field(
                        IssueCode.ENUM_NOT_ALLOWED,
                        "offer.warrantyTermsId",
                        "Warranty terms " + o.warrantyTermsId() + " don't exist for this merchant.",
                        "an active warrantyTermsId of the shop");
            }
            var rp = o.returnPolicy();
            if (rp != null) {
                if (rp.returnable() == null) {
                    issues.field(IssueCode.FIELD_REQUIRED, "offer.returnPolicy.returnable", null, "true or false");
                } else if (rp.returnable()) {
                    if (rp.returnDays() == null) {
                        issues.field(IssueCode.FIELD_REQUIRED, "offer.returnPolicy.returnDays", null, "integer 1-365");
                    } else if (rp.returnDays() < 1 || rp.returnDays() > 365) {
                        issues.field(
                                IssueCode.FIELD_TYPE,
                                "offer.returnPolicy.returnDays",
                                "returnDays must be 1-365.",
                                "1-365");
                    }
                }
            }
            if (o.titleSuffix() != null) {
                if (o.titleSuffix().length() > 128) {
                    tooLong("offer.titleSuffix", 128);
                }
                ContentRules.priceOrPromo(o.titleSuffix())
                        .ifPresent(h -> issues.field(
                                h.code(),
                                "offer.titleSuffix",
                                "titleSuffix contains \"" + h.matched() + "\".",
                                "no price or promotion"));
            }
            return new Offer(
                    condition,
                    o.fulfillmentType(),
                    o.deliveryModes(),
                    o.freightTemplateId(),
                    o.warrantyTermsId(),
                    o.returnPolicy(),
                    o.titleSuffix());
        }

        void serviceOptions() {
            for (int i = 0; i < doc.serviceOptions().size(); i++) {
                var s = doc.serviceOptions().get(i);
                String p = "serviceOptions[" + i + "]";
                missing(p + ".serviceOfferId", s.serviceOfferId());
                if (!missing(p + ".mode", s.mode()) && !SERVICE_MODES.contains(s.mode())) {
                    enumError(p + ".mode", s.mode(), SERVICE_MODES);
                }
            }
        }

        // -------------------------------------------------------------- 正文

        void body() {
            String title = doc.title();
            if (title != null) {
                if (title.isBlank()) {
                    issues.section(
                            IssueCode.FIELD_REQUIRED, "Title", null, "Title is empty.", "one line of plain text");
                } else {
                    if (title.length() > TITLE_MAX) {
                        issues.section(
                                IssueCode.FIELD_TYPE,
                                "Title",
                                null,
                                "Title is " + title.length() + " characters.",
                                "<= " + TITLE_MAX + " characters");
                    }
                    content("Title", sectionLine("Title", 1), title, true);
                    ContentRules.allCaps(title)
                            .ifPresent(h -> issues.section(
                                    h.code(),
                                    IssueSeverity.WARNING,
                                    "Title",
                                    sectionLine("Title", 1),
                                    "Avoid all-caps words such as \"" + h.matched() + "\".",
                                    "Title Case"));
                }
            }
            if (doc.keyFeatures().isEmpty() && sectionPresent("Key Features")) {
                issues.section(
                        IssueCode.FIELD_REQUIRED, "Key Features", null, "Key Features is empty.", "3-7 bullet points");
            } else if (sectionPresent("Key Features")
                    && (doc.keyFeatures().size() < MIN_FEATURES
                            || doc.keyFeatures().size() > MAX_FEATURES)) {
                issues.section(
                        IssueCode.FIELD_TYPE,
                        "Key Features",
                        null,
                        "Key Features has " + doc.keyFeatures().size() + " bullet points.",
                        MIN_FEATURES + "-" + MAX_FEATURES + " bullet points");
            }
            for (String f : doc.keyFeatures()) {
                content("Key Features", findLine("Key Features", f), f, true);
            }
            if (doc.description() != null) {
                if (doc.description().isBlank()) {
                    issues.section(
                            IssueCode.FIELD_REQUIRED,
                            "Description",
                            null,
                            "Description is empty.",
                            "paragraphs or lists");
                } else {
                    contentByLine("Description", doc.description());
                }
            }
            for (SpecRow row : doc.specifications()) {
                content("Specifications", row.line(), row.name() + " " + row.value(), true);
            }
            for (String item : doc.inTheBox()) {
                content("In the Box", findLine("In the Box", item), item, true);
            }
            if (sectionPresent("Sources") && doc.sources().isEmpty()) {
                issues.section(
                        IssueCode.FIELD_REQUIRED,
                        "Sources",
                        null,
                        "List the sources of the information.",
                        "URLs or uploadIds, one per line");
            }
        }

        /** 逐行检查（按内容在原文中找回行号）。 */
        void contentByLine(String section, String text) {
            for (String l : text.split("\n", -1)) {
                if (!l.isBlank()) {
                    content(section, findLine(section, l.trim()), l, true);
                }
            }
        }

        void content(String section, Integer line, String text, boolean checkLinks) {
            Optional<ContentRules.Hit> hit = ContentRules.html(text);
            if (hit.isEmpty() && checkLinks) {
                hit = ContentRules.link(text);
            }
            hit.ifPresent(h -> issues.section(
                    h.code(),
                    section,
                    line,
                    "Contains \"" + abbreviate(h.matched()) + "\".",
                    "plain Markdown without HTML or links"));
            ContentRules.priceOrPromo(text)
                    .ifPresent(h -> issues.section(
                            h.code(),
                            section,
                            line,
                            "Contains \"" + abbreviate(h.matched()) + "\".",
                            "no price, discount or promotion"));
            ContentRules.healthClaim(text)
                    .ifPresent(h -> issues.section(
                            h.code(),
                            section,
                            line,
                            "Contains \"" + abbreviate(h.matched()) + "\".",
                            "no disease or medical claims, no unverified certifications"));
            ContentRules.prohibited(text)
                    .ifPresent(h -> issues.section(
                            h.code(),
                            section,
                            line,
                            "Contains \"" + abbreviate(h.matched()) + "\".",
                            "factual wording without rankings or guarantees"));
        }

        // -------------------------------------------------------------- 工具

        boolean sectionPresent(String section) {
            return parsedSectionLine(section) != null;
        }

        Integer parsedSectionLine(String section) {
            return sectionLines.get(section);
        }

        final Map<String, Integer> sectionLines;
        final List<String> rawLines;

        Integer sectionLine(String section, int offset) {
            Integer h = parsedSectionLine(section);
            return h == null ? null : findLineFrom(h, doc.title(), h + offset);
        }

        Integer findLine(String section, String text) {
            Integer h = parsedSectionLine(section);
            if (h == null) {
                return null;
            }
            return findLineFrom(h, text, h);
        }

        Integer findLineFrom(int heading, String text, Integer fallback) {
            if (text == null) {
                return fallback;
            }
            for (int i = heading; i < rawLines.size(); i++) {
                if (rawLines.get(i).contains(text)) {
                    return i + 1;
                }
            }
            return fallback;
        }

        boolean missing(String path, Object value) {
            if (value == null || value instanceof String s && s.isBlank()) {
                if (!issues.has(IssueCode.FIELD_TYPE, path)
                        && !issues.has(IssueCode.UNIT_INVALID, path)
                        && !issues.has(IssueCode.FIELD_REQUIRED, path)) {
                    issues.field(IssueCode.FIELD_REQUIRED, path, "Field \"" + path + "\" is required.", path);
                }
                return true;
            }
            return false;
        }

        void enumError(String path, String value, List<String> allowed) {
            issues.field(
                    IssueCode.ENUM_NOT_ALLOWED,
                    path,
                    "\"" + value + "\" is not allowed for \"" + path + "\".",
                    String.join(" | ", allowed.size() > 40 ? allowed.subList(0, 40) : allowed));
        }

        void tooLong(String path, int max) {
            issues.field(
                    IssueCode.FIELD_TYPE,
                    path,
                    "\"" + path + "\" is longer than " + max + " characters.",
                    "<= " + max + " characters");
        }

        static boolean positive(BigDecimal v, BigDecimal max) {
            return v.signum() > 0 && v.compareTo(max) <= 0;
        }

        static String describe(Attribute a) {
            return switch (a.inputType()) {
                case "SINGLE" -> "one of: " + String.join(" | ", a.allowedValues());
                case "MULTI" -> "a list of: " + String.join(" | ", a.allowedValues());
                case "NUMBER" -> "a number" + (a.unit() == null ? "" : " in " + a.unit());
                default -> "text up to 255 characters";
            };
        }

        static List<String> concat(List<String> a, List<String> b) {
            List<String> out = new ArrayList<>(a);
            out.addAll(b);
            return out;
        }

        static String abbreviate(String s) {
            return s.length() > 60 ? s.substring(0, 57) + "..." : s;
        }
    }
}
