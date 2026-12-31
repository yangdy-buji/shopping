package com.yuanyuan.product.domain.listing;

import static com.yuanyuan.product.domain.listing.ListingSpecGenerator.ID_NOTE;
import static com.yuanyuan.product.domain.listing.ListingSpecGenerator.ID_TYPE;
import static com.yuanyuan.product.domain.listing.ListingSpecGenerator.PACKAGE_SOURCES;

import com.yuanyuan.common.site.SiteContext;
import com.yuanyuan.product.api.ListingProtocolApi;
import com.yuanyuan.product.api.ListingProtocolApi.FieldDoc;
import com.yuanyuan.product.domain.listing.ListingCatalog.Attribute;
import com.yuanyuan.product.domain.listing.ListingCatalog.Category;
import java.util.List;
import java.util.function.Function;
import java.util.function.Predicate;

/**
 * 发品协议的字段说明表（数据表驱动）：每行是一个字段路径的类型、必填、单位、可选值与说明；必填、可选值与说明可以依赖类目
 * （类目属性、合规标记、净含量）。类目属性逐个展开的行用 {@link #expand} 插入在其父字段之后。
 *
 * <p>从 {@link ListingSpecGenerator#fields} 拆出（2026-11-02 review 跟进 D），输出顺序与内容不变；技能包 reference/fields.md、
 * spec.fields 与 specMarkdown 都来自这里。
 */
final class ListingFieldDocs {

    private ListingFieldDocs() {}

    /** 一行或多行字段说明的生成器。 */
    private interface Rows extends Function<Category, List<FieldDoc>> {}

    private static Rows row(
            String path, String type, boolean required, String unit, List<String> allowed, String desc) {
        FieldDoc f = new FieldDoc(path, type, required, unit, allowed, desc);
        return c -> List.of(f);
    }

    /** 必填 / 可选值 / 说明依赖类目的行。 */
    private static Rows row(
            String path,
            String type,
            Predicate<Category> required,
            String unit,
            Function<Category, List<String>> allowed,
            Function<Category, String> desc) {
        return c -> List.of(new FieldDoc(path, type, required.test(c), unit, allowed.apply(c), desc.apply(c)));
    }

    /** 类目要求某合规标记时必填。 */
    private static Predicate<Category> flag(String complianceFlag) {
        return c -> c.complianceFlags().contains(complianceFlag);
    }

    /** 按类目属性逐个展开。 */
    private static Rows expand(Function<Category, List<Attribute>> attrs, Function<Attribute, FieldDoc> toDoc) {
        return c -> attrs.apply(c).stream().map(toDoc).toList();
    }

    private static String type(Attribute a) {
        return switch (a.inputType()) {
            case "SINGLE" -> "enum";
            case "MULTI" -> "enum[]";
            case "NUMBER" -> "number";
            default -> "string";
        };
    }

    private static final List<Rows> TABLE = List.of(
            row("specVersion", "string", true, null, List.of(ListingProtocolApi.SPEC_VERSION), "Protocol version."),
            row(
                    "categorySpecEtag",
                    "string",
                    true,
                    null,
                    List.of(),
                    "The ETag of this spec. Fetch the spec again when it changes."),
            row(
                    "externalRef",
                    "string",
                    true,
                    null,
                    List.of(),
                    "Your own ID for this product family; unique per merchant, reuse it for updates. 1-64 of [A-Za-z0-9._-]."),
            row(
                    "revision",
                    "integer",
                    true,
                    null,
                    List.of(),
                    "1 for the first submission, then the latest revision + 1. Reuse the same revision when retrying."),
            row(
                    "categoryId",
                    ID_TYPE,
                    c -> true,
                    null,
                    c -> List.of(String.valueOf(c.id())),
                    c -> "Leaf category: " + c.path() + ". " + ID_NOTE),
            row(
                    "brand",
                    "string",
                    true,
                    null,
                    List.of(),
                    "Brand name as printed on the product; use Generic when there is no brand."),
            row("modelNumber", "string", false, null, List.of(), "Manufacturer part number (MPN)."),
            row(
                    "variants[]",
                    "list",
                    true,
                    null,
                    List.of(),
                    "One entry per variant (at most " + ListingValidator.MAX_VARIANTS + ")."),
            row(
                    "variants[].offerId",
                    ID_TYPE,
                    false,
                    null,
                    List.of(),
                    "Only when updating an existing offer. " + ID_NOTE),
            row(
                    "variants[].sellerSku",
                    "string",
                    true,
                    null,
                    List.of(),
                    "Your SKU for the variant; unique. 1-64 of [A-Za-z0-9._-]."),
            row(
                    "variants[].gtin",
                    "string",
                    false,
                    null,
                    List.of(),
                    "UPC/EAN/GTIN as a quoted string of 12, 13 or 14 digits, read from the package barcode or the"
                            + " manufacturer. Never guess digits. If a branded item's GTIN can't be verified, leave it out and"
                            + " tell the merchant (the catalog is then matched by brand + model + variant attributes)."),
            row(
                    "variants[].variantAttrs",
                    "object",
                    c -> false,
                    null,
                    c -> c.variantAttributes().stream().map(Attribute::code).toList(),
                    c ->
                            "Variant dimensions keyed by attribute code (allowed keys listed). Required when the document has"
                                    + " more than one variant; every variant uses the same keys and a distinct combination of values."),
            expand(
                    Category::variantAttributes,
                    a -> new FieldDoc(
                            "variants[].variantAttrs." + a.code(),
                            type(a),
                            false,
                            a.unit(),
                            a.allowedValues(),
                            "Variant dimension: " + a.name() + ". All variants use the same dimensions.")),
            row(
                    "variants[].weightLb",
                    "number",
                    true,
                    "lb",
                    List.of(),
                    "Shipping weight of the packaged item in pounds (physical items). " + PACKAGE_SOURCES),
            row(
                    "variants[].packageDimsIn",
                    "number[3]",
                    true,
                    "in",
                    List.of(),
                    "Package [length, width, height] in inches (physical items). " + PACKAGE_SOURCES),
            row(
                    "variants[].handlingDays",
                    "integer",
                    false,
                    "business days",
                    List.of(),
                    "Handling time 0-30; defaults to the warehouse setting."),
            row(
                    "attributes",
                    "object",
                    c -> c.nonVariantAttributes().stream().anyMatch(Attribute::required),
                    null,
                    c -> List.of(),
                    c ->
                            "Category attributes keyed by attribute code (the attributes.<code> rows). Enumerated values must"
                                    + " come from allowedValues; numbers use the listed unit."),
            expand(
                    Category::nonVariantAttributes,
                    a -> new FieldDoc(
                            "attributes." + a.code(),
                            type(a),
                            a.required(),
                            a.unit(),
                            a.allowedValues(),
                            a.name() + ".")),
            row(
                    "netContent",
                    "object",
                    Category::netContentRequired,
                    null,
                    c -> List.of(),
                    c -> "{value, unit, unitCount} for unit pricing."),
            row(
                    "netContent.unit",
                    "enum",
                    Category::netContentRequired,
                    null,
                    c -> ListingValidator.NET_UNITS,
                    c -> "Unit of the net content."),
            row(
                    "images[]",
                    "list",
                    true,
                    null,
                    List.of(),
                    "At least one MAIN image; longer side >= 1000 px; MAIN on pure white."),
            row("images[].url", "string", false, null, List.of(), "Public http(s) JPEG or PNG URL (or uploadId)."),
            row("images[].role", "enum", true, null, ListingValidator.IMAGE_ROLES, "MAIN or GALLERY."),
            row(
                    "images[].source",
                    "enum",
                    true,
                    null,
                    ListingValidator.IMAGE_SOURCES,
                    "Who holds the rights to the image: MANUFACTURER (the manufacturer's own product images, also when"
                            + " a retailer's CDN hosts them), BRAND_PROVIDED (supplied to the merchant by the brand owner),"
                            + " SUPPLIER_LICENSED (licensed from a supplier), OWN_PHOTO (taken by the merchant). Don't use a"
                            + " retailer's own photos; list the page you took the image from in Sources."),
            row("images[].variantSkus", "string[]", false, null, List.of(), "Variants the image shows; empty = all."),
            row("images[].altText", "string", false, null, List.of(), "Accessible description, up to 255 characters."),
            row(
                    "compliance.prop65",
                    "object",
                    flag("PROP65"),
                    null,
                    c -> List.of(),
                    c -> "{required, warningType: CANCER | REPRO | BOTH, chemicals[]}."),
            row(
                    "compliance.hazmat",
                    "NONE or object",
                    flag("HAZMAT"),
                    null,
                    c -> ListingValidator.HAZMAT_CLASSES,
                    c -> "NONE, or {hazmatClass, unNumber}."),
            row(
                    "compliance.batteries",
                    "object",
                    flag("BATTERIES"),
                    null,
                    c -> ListingValidator.BATTERY_TYPES,
                    c -> "{type, packing: STANDALONE | IN_EQUIPMENT | WITH_EQUIPMENT, wattHours}."),
            row(
                    "compliance.children",
                    "object",
                    flag("CHILDREN"),
                    null,
                    c -> List.of(),
                    c ->
                            "{isChildrenProduct, cpsiaCertNo, minAgeMonths}; children's products need a CPSIA certificate."),
            row(
                    "shipRestriction",
                    "object",
                    false,
                    null,
                    List.of(),
                    "{blockedStates: [two-letter codes], noPoBox, noApoFpo}."),
            row("offer.itemCondition", "enum", false, null, ListingValidator.CONDITIONS, "Defaults to NEW."),
            row(
                    "offer.fulfillmentType",
                    "enum",
                    true,
                    null,
                    ListingValidator.FULFILLMENT_TYPES,
                    "PHYSICAL for shipped goods."),
            row(
                    "offer.deliveryModes",
                    "enum[]",
                    false,
                    null,
                    ListingValidator.DELIVERY_MODES,
                    "Who delivers; empty = merchant default."),
            row(
                    "offer.freightTemplateId",
                    ID_TYPE,
                    false,
                    null,
                    List.of(),
                    "Shipping template; empty = default. " + ID_NOTE),
            row("offer.warrantyTermsId", ID_TYPE, false, null, List.of(), "Warranty terms of the shop. " + ID_NOTE),
            row(
                    "offer.returnPolicy",
                    "object",
                    c -> !c.hasDefaultReturnPolicy(),
                    null,
                    c -> List.of(),
                    c -> SiteContext.chinaSite() && !c.hasDefaultReturnPolicy()
                            ? "{returnable, returnDays, buyerPaysReturnShipping, exemptReason}; required. returnDays is"
                                    + " at least 7. returnable: false is only for items exempt by law and needs"
                                    + " exemptReason: CUSTOM_MADE, PERISHABLE, DIGITAL or PERIODICAL. Ask the merchant;"
                                    + " don't guess."
                            : c.hasDefaultReturnPolicy()
                                    ? "{returnable, returnDays, buyerPaysReturnShipping}; empty = category default."
                                    : "{returnable, returnDays, buyerPaysReturnShipping}; required: this category has no"
                                            + " default return policy."),
            row(
                    "offer.titleSuffix",
                    "string",
                    false,
                    null,
                    List.of(),
                    "Short merchant note shown after the title, up to 128 characters."),
            row(
                    "offer.fulfillmentConfig",
                    "object",
                    false,
                    null,
                    List.of(),
                    "Required for VOUCHER {totalUses, validDays | validTo, allStores | storeIds, maxUsesPerRedemption,"
                            + " refundPolicy} and CREDENTIAL {source: POOL, lowStockThreshold, autoCompleteDays};"
                            + " omit for PHYSICAL."),
            row(
                    "serviceOptions[]",
                    "list",
                    false,
                    null,
                    ListingValidator.SERVICE_MODES,
                    "{serviceOfferId, mode: INCLUDED | OPTIONAL}; serviceOfferId is an id (quoted string) of one of your service"
                            + " offers. Physical items delivered by the platform only. Present = replaces the services"
                            + " of every offer in this document, [] removes them; omitted = no change."),
            row(
                    "publish",
                    "boolean",
                    false,
                    null,
                    List.of(),
                    "true = publish automatically after approval once price and stock are set (needs listing:publish)."));

    static List<FieldDoc> forCategory(Category c) {
        return TABLE.stream().flatMap(r -> r.apply(c).stream()).toList();
    }
}
