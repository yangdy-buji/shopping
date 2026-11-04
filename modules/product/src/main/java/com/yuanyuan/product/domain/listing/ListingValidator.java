package com.yuanyuan.product.domain.listing;

import com.yuanyuan.common.model.DeliveryBy;
import com.yuanyuan.common.model.FulfillmentType;
import com.yuanyuan.product.api.ListingProtocolApi.IssueSeverity;
import com.yuanyuan.product.domain.listing.ListingCatalog.Category;
import com.yuanyuan.product.domain.listing.ListingDocument.AttrValue;
import com.yuanyuan.product.domain.listing.ListingDocument.Offer;
import com.yuanyuan.product.domain.listing.ListingDocument.SpecRow;
import com.yuanyuan.product.domain.listing.ListingDocument.Variant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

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
    static final List<String> FULFILLMENT_TYPES = FulfillmentType.names();
    static final List<String> DELIVERY_MODES = DeliveryBy.names();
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
    private static final class Run extends ListingCheck {
        Run(ListingMarkdownParser.Parsed parsed, ValidationLookups lookups, Issues issues) {
            super(parsed, lookups, issues);
        }

        ListingDocument go() {
            header();
            boolean categoryUsable = category();
            // 以下各段沿用本上下文（含已解析的类目），按原顺序执行，Issue 顺序不变
            List<Variant> variants = new VariantChecks(this).variants(categoryUsable);
            Map<String, AttrValue> attrs = new LinkedHashMap<>(doc.attributes());
            List<SpecRow> specs = new ArrayList<>(doc.specifications());
            AttributeChecks attributeChecks = new AttributeChecks(this);
            if (categoryUsable) {
                attributeChecks.attributes(attrs);
                attributeChecks.mergeSpecifications(attrs, specs);
            }
            attributeChecks.netContent(categoryUsable);
            new ImageChecks(this).images(variants);
            ComplianceChecks complianceChecks = new ComplianceChecks(this);
            complianceChecks.compliance(categoryUsable);
            complianceChecks.shipRestriction();
            OfferChecks offerChecks = new OfferChecks(this);
            Offer offer = offerChecks.offer();
            offerChecks.serviceOptions();
            new BodyChecks(this).body();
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
                    doc.serviceOptionsDeclared() ? doc.serviceOptions() : null,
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
    }
}
