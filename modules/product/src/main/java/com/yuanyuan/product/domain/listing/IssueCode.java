package com.yuanyuan.product.domain.listing;

import com.yuanyuan.product.api.ListingProtocolApi.IssueSeverity;

/**
 * Issue 代码表（设计“校验与打回”）。同步层由本模块校验器产生，异步层（REVIEW_*）由审核产生。
 * 默认的修改建议同时用于技能包 reference/issue-codes.md（英文，面向 Agent）。
 */
public enum IssueCode {
    MD_PARSE_ERROR(
            Layer.SYNC,
            "The document can't be parsed.",
            "Use YAML front matter between --- lines, then the fixed ## sections."),
    SECTION_MISSING(Layer.SYNC, "A required section is missing.", "Add the section with its exact heading."),
    SECTION_ORDER(
            Layer.SYNC,
            "Sections are out of order, duplicated or unknown.",
            "Use only these headings, in this order: Title, Key Features, Description, Specifications, In the Box, Sources."),
    FIELD_REQUIRED(Layer.SYNC, "A required field is missing.", "Add the field at the reported path."),
    FIELD_TYPE(
            Layer.SYNC,
            "The field has the wrong type or format. Also used for: Title longer than 150 characters, Key Features outside 3-7 bullet points, a malformed Specifications table.",
            "Use the type, format or count shown in expected."),
    ENUM_NOT_ALLOWED(
            Layer.SYNC,
            "The value is not one of the allowed values.",
            "Use a value from allowedValues in the category spec."),
    UNIT_INVALID(
            Layer.SYNC,
            "The unit is not allowed.",
            "Use the spec's units: weight in lb, dimensions in inches, attribute units as listed."),
    CATEGORY_NOT_LEAF(
            Layer.SYNC, "The category is not a leaf category.", "Search categories and use a leaf categoryId."),
    SPEC_VERSION_STALE(
            Layer.SYNC,
            "The category spec has changed since you fetched it.",
            "Fetch the spec again, update the document and categorySpecEtag."),
    REVISION_CONFLICT(
            Layer.SYNC,
            "revision must be the latest revision + 1.",
            "Use the expected revision in the message (latest + 1). Re-sending the same revision with the same content is a"
                    + " retry and returns the first result; changing the content needs a new revision."),
    PHASE1_CATEGORY_NOT_ALLOWED(
            Layer.SYNC,
            "Products in this category can't be listed yet (age-restricted, food or perishable).",
            "Do not list this product."),
    GTIN_CHECKSUM_INVALID(
            Layer.SYNC,
            "The GTIN check digit is wrong.",
            "Re-read the barcode. Never guess digits. Remove the field for private-label items without a GTIN."),
    GTIN_IN_USE(
            Layer.SYNC,
            "The GTIN already belongs to another product family or variant.",
            "Check the barcode and the variant attributes; each GTIN identifies exactly one variant."),
    VARIANT_DUPLICATE(
            Layer.SYNC,
            "Two variants have the same variant attribute combination.",
            "Give every variant a distinct combination of variantAttrs."),
    SKU_CONFLICT(
            Layer.SYNC,
            "The sellerSku already belongs to another product family or is repeated.",
            "Use a unique sellerSku per variant; reuse it only for the same externalRef."),
    IMAGE_FETCH_FAILED(
            Layer.SYNC,
            "The image can't be fetched or decoded.",
            "Use a public http(s) JPEG or PNG URL, or a valid uploadId."),
    IMAGE_TOO_SMALL(Layer.SYNC, "The image is too small.", "Use an image whose longer side is at least 1000 pixels."),
    IMAGE_MAIN_BACKGROUND(
            Layer.SYNC,
            "The MAIN image doesn't have a pure white background (ERROR), or the product touches the edge of the frame (WARNING).",
            "ERROR \"background is not pure white\": use a packshot on a pure white (RGB 255,255,255) background. WARNING"
                    + " \"product touches the edge\": the background is fine; add a white margin of at least 3% on every side"
                    + " (pad the canvas with white), or use another manufacturer image with margins."),
    IMAGE_SOURCE_MISSING(
            Layer.SYNC,
            "The image source is not declared.",
            "Add source: MANUFACTURER, OWN_PHOTO, SUPPLIER_LICENSED or BRAND_PROVIDED (who holds the rights, not who hosts the file)."),
    CONTENT_PROHIBITED_WORD(
            Layer.SYNC,
            "The text contains a prohibited word (ERROR: superlatives such as best / #1 / number one, guarantees) or an all-caps word in Title or Key Features (WARNING).",
            "Remove superlatives, rankings and guarantees; write words in Title Case or sentence case (acronyms such as USB are fine). Every occurrence is reported with its line."),
    CONTENT_HEALTH_CLAIM(
            Layer.SYNC,
            "The text contains a health claim or an unverified certification.",
            "Remove claims that the product treats, cures or prevents disease, and certifications such as \"FDA approved\"."),
    CONTENT_PRICE_OR_PROMO(
            Layer.SYNC,
            "The text contains a price, a money amount or promotion information.",
            "Remove prices and money amounts (including running costs such as \"2 cents per hour\"), discounts, coupons, shipping offers and time-limited deals."),
    CONTENT_HTML(
            Layer.SYNC, "The text contains HTML, scripts or links.", "Use plain Markdown only; put links in Sources."),
    COMPLIANCE_REQUIRED(
            Layer.SYNC,
            "A compliance field required by this category is missing.",
            "Fill the compliance field from the product label or manufacturer documents."),
    SHIP_RESTRICTION_CONFLICT(
            Layer.SYNC,
            "Shipping restrictions contradict the product's attributes.",
            "Declare the hazmat class for lithium batteries shipped on their own, and don't allow APO/FPO for hazmat."),
    /** 设计未列出的补充代码：Specifications 与头部冲突时以头部为准（设计正文要求报 WARNING）。 */
    SPECIFICATION_CONFLICT(
            Layer.SYNC,
            "A Specifications row matches an attribute but disagrees with the front matter; the front matter wins.",
            "Make the row agree (same number and unit, same choice) or remove it. Row names match attribute codes or names"
                    + " ignoring case, punctuation, text in parentheses and a trailing unit word; numbers compare the first"
                    + " number and its unit (\"Up to 30 hours\" = 30 hours, \"40 fl oz\" = 40 oz)."),
    REVIEW_DUPLICATE_PRODUCT(
            Layer.REVIEW,
            "The product duplicates an existing catalog product.",
            "Use the existing product (matching GTIN or model) instead of creating a new one."),
    REVIEW_BRAND_AUTH_REQUIRED(
            Layer.REVIEW,
            "Brand authorization is required.",
            "Ask the merchant to upload brand authorization in the seller workbench."),
    REVIEW_IP_RISK(
            Layer.REVIEW,
            "The listing may infringe intellectual property.",
            "Use your own photos and wording, and remove third-party trademarks you are not authorized to use."),
    REVIEW_CONTENT_MISMATCH(
            Layer.REVIEW,
            "The content doesn't match the declared sources.",
            "Make every fact match a source listed in Sources."),
    REVIEW_OTHER(Layer.REVIEW, "The reviewer rejected the listing.", "Read the message and fix the reported location.");

    public enum Layer {
        SYNC,
        REVIEW
    }

    private final Layer layer;
    private final String message;
    private final String suggestion;

    IssueCode(Layer layer, String message, String suggestion) {
        this.layer = layer;
        this.message = message;
        this.suggestion = suggestion;
    }

    public Layer layer() {
        return layer;
    }

    public String defaultMessage() {
        return message;
    }

    public String suggestion() {
        return suggestion;
    }

    public IssueSeverity defaultSeverity() {
        return this == SPEC_VERSION_STALE || this == SPECIFICATION_CONFLICT
                ? IssueSeverity.WARNING
                : IssueSeverity.ERROR;
    }
}
