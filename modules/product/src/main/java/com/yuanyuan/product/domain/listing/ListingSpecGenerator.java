package com.yuanyuan.product.domain.listing;

import com.yuanyuan.common.crypto.Hashes;
import com.yuanyuan.common.model.DeliveryBy;
import com.yuanyuan.common.model.FulfillmentType;
import com.yuanyuan.common.site.SiteContext;
import com.yuanyuan.product.api.ListingProtocolApi;
import com.yuanyuan.product.api.ListingProtocolApi.FieldDoc;
import com.yuanyuan.product.domain.listing.ListingCatalog.Attribute;
import com.yuanyuan.product.domain.listing.ListingCatalog.Category;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 按类目实时生成发品规范：Markdown 模板、字段说明（属性编码、可选值、单位、必填）、头部 JSON Schema、示例与完整规范文档。
 * ETag 由类目内容与规则版本计算，类目属性变更后自动变化。
 */
public final class ListingSpecGenerator {

    /** 规则版本：校验规则或规范格式变化时递增，使所有类目的 ETag 失效。 */
    public static final String RULES_VERSION = "2026-11-01.2";

    /** 雪花 id（19 位，超过 JS 安全整数）一律写成带引号的字符串。 */
    public static final String ID_TYPE = "id (string)";

    static final String ID_NOTE = "Write ids as quoted strings (\"2116892519894749186\"); unquoted numbers are accepted"
            + " but lose precision in JavaScript and other JSON-number clients.";

    static final String PACKAGE_SOURCES = "Acceptable sources: a photo of the package label, the structured product"
            + " data on a retailer's page (shipping weight / package dimensions), or the manufacturer's spec sheet;"
            + " name the source in Sources. Never estimate.";

    public String etag(Category c) {
        StringBuilder sb = new StringBuilder(RULES_VERSION)
                .append('|')
                .append(c.id())
                .append('|')
                .append(c.path())
                .append('|')
                .append(c.leaf())
                .append('|')
                .append(c.restrictedType())
                .append('|')
                .append(new java.util.TreeSet<>(c.complianceFlags()))
                .append('|')
                .append(c.netContentRequired());
        if (!c.hasDefaultReturnPolicy()) {
            // 只在没有默认时追加：有默认的类目 ETag 不变（变更 iteration-5 #793）
            sb.append("|noDefaultReturnPolicy");
        }
        if (SiteContext.chinaSite()) {
            sb.append("|cnReturnPolicy"); // 中国站的退货政策字段多了法定理由（cn-#167）
        }
        for (Attribute a : c.attributes()) {
            sb.append('|')
                    .append(a.code())
                    .append(',')
                    .append(a.name())
                    .append(',')
                    .append(a.type())
                    .append(',')
                    .append(a.inputType())
                    .append(',')
                    .append(a.unit())
                    .append(',')
                    .append(a.required())
                    .append(',')
                    .append(a.allowedValues());
        }
        return "c" + c.id() + "-" + Hashes.sha256Hex(sb.toString()).substring(0, 12);
    }

    public ListingProtocolApi.ListingSpec spec(Category c) {
        String etag = etag(c);
        String template = template(c, etag);
        String example = example(c, etag);
        List<FieldDoc> fields = fields(c);
        String schema = jsonSchema(c);
        return new ListingProtocolApi.ListingSpec(
                false,
                ListingProtocolApi.SPEC_VERSION,
                etag,
                c.id(),
                c.path(),
                template,
                schema,
                fields,
                example,
                specMarkdown(c, etag, fields, template, example));
    }

    // ------------------------------------------------------------------ 字段说明

    /** 字段说明（数据表在 {@link ListingFieldDocs}）。 */
    public List<FieldDoc> fields(Category c) {
        return ListingFieldDocs.forCategory(c);
    }

    // ------------------------------------------------------------------ 模板与示例

    /** 合规字段的结构说明（模板注释与字段说明共用）。 */
    private static final Map<String, String> COMPLIANCE_SHAPES = new java.util.LinkedHashMap<>();

    static {
        COMPLIANCE_SHAPES.put(
                "PROP65",
                "prop65|{ required: <true or false>, warningType: <CANCER | REPRO | BOTH>, chemicals: [<name>] }");
        COMPLIANCE_SHAPES.put(
                "HAZMAT",
                "hazmat|<NONE> or { hazmatClass: <LIMITED_QUANTITY | CLASS_1 .. CLASS_9>, unNumber: <UN####> }");
        COMPLIANCE_SHAPES.put(
                "BATTERIES",
                "batteries|{ type: <NONE | LITHIUM_ION | LITHIUM_METAL | ALKALINE>, packing: <IN_EQUIPMENT | WITH_EQUIPMENT | STANDALONE>, wattHours: <number> }");
        COMPLIANCE_SHAPES.put(
                "CHILDREN",
                "children|{ isChildrenProduct: <true or false>, cpsiaCertNo: <text>, minAgeMonths: <number> }");
    }

    /**
     * 类目模板。只给占位与注释，不预填任何事实性取值（合规、属性、GTIN 都必须由 Agent 依据来源填写）：类目要求的合规字段写成空值
     * 并标 REQUIRED（不填即 COMPLIANCE_REQUIRED），其余合规字段注释掉。
     */
    public String template(Category c, String etag) {
        StringBuilder y = new StringBuilder();
        y.append("---\n");
        y.append("# Template for ").append(c.path()).append(". Replace every <...> with facts from your sources;\n");
        y.append("# never keep a placeholder or guess. Ids are quoted strings.\n");
        y.append("specVersion: ").append(ListingProtocolApi.SPEC_VERSION).append('\n');
        y.append("categorySpecEtag: \"").append(etag).append("\"\n");
        y.append("externalRef: <your-family-id>\n");
        y.append("revision: 1\n");
        y.append("categoryId: \"").append(c.id()).append("\"\n");
        y.append("brand: <brand>\n");
        y.append("modelNumber: <mpn>\n");
        y.append("variants:\n");
        y.append("  - sellerSku: <sku>\n");
        y.append("    gtin: \"<12-14 digits from the barcode>\"   # leave out only when it can't be verified\n");
        if (!c.variantAttributes().isEmpty()) {
            y.append("    variantAttrs: { ");
            y.append(c.variantAttributes().stream()
                    .map(a -> a.code() + ": " + placeholder(a))
                    .collect(Collectors.joining(", ")));
            y.append(" }\n");
        }
        y.append("    weightLb: <lb>   # packaged weight: package label, retailer product data or spec sheet\n");
        y.append("    packageDimsIn: [<l>, <w>, <h>]   # package size in inches, same sources\n");
        if (!c.nonVariantAttributes().isEmpty()) {
            y.append("attributes:\n");
            for (Attribute a : c.nonVariantAttributes()) {
                y.append("  ").append(a.code()).append(": ").append(placeholder(a));
                y.append(a.required() ? "   # required" : "   # optional").append('\n');
            }
        }
        if (c.netContentRequired()) {
            y.append("netContent: { value: <number>, unit: <OZ | FL_OZ | LB | CT>, unitCount: <number> }\n");
        }
        y.append("images:\n");
        y.append("  - url: https://<public-image-url>.jpg\n");
        y.append("    role: MAIN\n");
        y.append("    altText: <what the image shows>\n");
        y.append("    source: <MANUFACTURER | OWN_PHOTO | SUPPLIER_LICENSED | BRAND_PROVIDED>\n");
        y.append("compliance:   # fill only from the label, the manufacturer or the SDS (reference/compliance.md)\n");
        for (Map.Entry<String, String> e : COMPLIANCE_SHAPES.entrySet()) {
            String[] keyShape = e.getValue().split("\\|", 2);
            if (c.complianceFlags().contains(e.getKey())) {
                y.append("  ")
                        .append(keyShape[0])
                        .append(":   # REQUIRED for this category: fill from source, ")
                        .append(keyShape[1])
                        .append('\n');
            } else {
                y.append("  # ")
                        .append(keyShape[0])
                        .append(":   # optional here; only when your source states it: ")
                        .append(keyShape[1])
                        .append('\n');
            }
        }
        y.append("offer:\n");
        y.append("  itemCondition: NEW\n");
        y.append("  fulfillmentType: PHYSICAL\n");
        y.append("  deliveryModes: [PLATFORM]\n");
        if (!c.hasDefaultReturnPolicy()) {
            y.append(
                    SiteContext.chinaSite()
                            ? "  returnPolicy: { returnable: <true | false>, returnDays: <7-365>, buyerPaysReturnShipping:"
                                    + " <true | false> }   # REQUIRED: ask the merchant. If returnable is false, write"
                                    + " exemptReason: <CUSTOM_MADE | PERISHABLE | DIGITAL | PERIODICAL>, no returnDays\n"
                            : "  returnPolicy: { returnable: <true | false>, returnDays: <1-365>, buyerPaysReturnShipping:"
                                    + " <true | false> }   # REQUIRED: this category has no default return policy\n");
        }
        y.append("publish: false\n");
        y.append("---\n");
        y.append("## Title\n<Brand Model Product Type, Key Attribute, Key Attribute>\n\n");
        y.append("## Key Features\n- <feature>\n- <feature>\n- <feature>\n\n");
        y.append("## Description\n<Plain Markdown paragraphs. No HTML, no links, no prices.>\n\n");
        y.append("## Specifications\n| Name | Value |\n| --- | --- |\n| <name> | <value> |\n\n");
        y.append("## In the Box\n- <item>\n\n");
        y.append("## Sources\n- <URL or uploadId> (<which fields it supports>)\n");
        return y.toString();
    }

    private static String placeholder(Attribute a) {
        return switch (a.inputType()) {
            case "SINGLE" ->
                a.allowedValues().isEmpty() ? "<value>" : "<" + String.join(" | ", a.allowedValues()) + ">";
            case "MULTI" ->
                a.allowedValues().isEmpty() ? "[<value>]" : "[<" + String.join(" | ", a.allowedValues()) + ">]";
            case "NUMBER" -> "<number" + (a.unit() == null ? "" : " " + a.unit()) + ">";
            default -> "<text>";
        };
    }

    /**
     * 示例：虚构产品，用可选值的第一项填满，按当前类目实时生成，必须能通过本校验器（图片地址除外）。合规只写类目要求的项，
     * 每个取值都注明“示例值，以标签为准”，且与示例属性自洽（有电池类属性时不写无电池）。
     */
    public String example(Category c, String etag) {
        StringBuilder y = new StringBuilder();
        y.append("---\n");
        y.append("# EXAMPLE ONLY: a fictional product that shows the format for ")
                .append(c.path())
                .append(".\n");
        y.append("# Every value here is made up. Take each value from your own sources; the spec is authoritative.\n");
        y.append("specVersion: ").append(ListingProtocolApi.SPEC_VERSION).append('\n');
        y.append("categorySpecEtag: \"").append(etag).append("\"\n");
        y.append("externalRef: EXAMPLE-1\n");
        y.append("revision: 1\n");
        y.append("categoryId: \"").append(c.id()).append("\"\n");
        y.append("brand: Generic\n");
        y.append("variants:\n");
        y.append("  - sellerSku: EXAMPLE-1-A\n");
        if (!c.variantAttributes().isEmpty()) {
            y.append("    variantAttrs: { ");
            y.append(c.variantAttributes().stream()
                    .map(a -> a.code() + ": " + sample(a))
                    .collect(Collectors.joining(", ")));
            y.append(" }\n");
        }
        y.append("    weightLb: 1.2\n");
        y.append("    packageDimsIn: [10, 6, 3]\n");
        List<Attribute> attrs = c.nonVariantAttributes();
        if (!attrs.isEmpty()) {
            y.append("attributes:\n");
            for (Attribute a : attrs) {
                y.append("  ").append(a.code()).append(": ").append(sample(a)).append('\n');
            }
        }
        if (c.netContentRequired()) {
            y.append("netContent: { value: 12, unit: OZ, unitCount: 1 }\n");
        }
        y.append("images:\n  - url: https://example.com/images/example-1-front.jpg\n    role: MAIN\n");
        y.append("    altText: Front view on a white background\n    source: OWN_PHOTO\n");
        boolean batteryAttr = c.attributes().stream()
                .anyMatch(a -> a.code().toLowerCase(java.util.Locale.ROOT).contains("batter"));
        Set<String> flags = c.complianceFlags();
        boolean batteries = flags.contains("BATTERIES") || batteryAttr;
        if (flags.contains("PROP65") || flags.contains("HAZMAT") || batteries || flags.contains("CHILDREN")) {
            String note = "   # example value: take it from the label or the manufacturer";
            y.append("compliance:\n");
            if (flags.contains("PROP65")) {
                y.append("  prop65: { required: false }").append(note).append('\n');
            }
            if (flags.contains("HAZMAT")) {
                y.append("  hazmat: NONE").append(note).append('\n');
            }
            if (batteries) {
                y.append("  batteries: { type: LITHIUM_ION, packing: IN_EQUIPMENT, wattHours: 3.7 }")
                        .append(note)
                        .append('\n');
            }
            if (flags.contains("CHILDREN")) {
                y.append("  children: { isChildrenProduct: false }")
                        .append(note)
                        .append('\n');
            }
        }
        y.append("offer:\n  itemCondition: NEW\n  fulfillmentType: PHYSICAL\n  deliveryModes: [PLATFORM]\n");
        if (!c.hasDefaultReturnPolicy()) {
            y.append("  returnPolicy: { returnable: true, returnDays: 30, buyerPaysReturnShipping: false }"
                    + "   # example values; this category has no default, use the merchant's own policy\n");
        }
        y.append("publish: false\n---\n");
        y.append("## Title\nGeneric Example Product for ").append(c.name()).append("\n\n");
        y.append(
                "## Key Features\n- First factual feature from the manufacturer page\n- Second factual feature\n- Third factual feature\n\n");
        y.append(
                "## Description\nOne or two short paragraphs that describe the product using only facts from the sources.\n\n");
        y.append("## In the Box\n- Product\n\n");
        y.append("## Sources\n- https://example.com/products/example-1 (attributes, features)\n");
        return y.toString();
    }

    private static String sample(Attribute a) {
        return switch (a.inputType()) {
            case "SINGLE" ->
                a.allowedValues().isEmpty()
                        ? "Example"
                        : quote(a.allowedValues().getFirst());
            case "MULTI" ->
                "["
                        + (a.allowedValues().isEmpty()
                                ? "Example"
                                : quote(a.allowedValues().getFirst())) + "]";
            case "NUMBER" -> "10";
            default -> "Example";
        };
    }

    private static String quote(String v) {
        return v.matches("[A-Za-z][A-Za-z0-9 ._-]*") && !v.matches("(?i)yes|no|on|off|true|false|null")
                ? v
                : "\"" + v.replace("\"", "\\\"") + "\"";
    }

    // ------------------------------------------------------------------ JSON Schema 与完整规范

    private static final String ID_SCHEMA = "{\"type\":\"string\",\"pattern\":\"^[0-9]{1,19}$\"}";

    /** offer 的 required 片段（缺省与类目没有默认退货政策时；放在常量里，字符串里的花括号不算进方法长度）。 */
    private static final String OFFER_REQUIRED = "\"offer\":{\"type\":\"object\",\"required\":[\"fulfillmentType\"]";

    private static final String RETURN_POLICY_LAST_FIELD = "\"buyerPaysReturnShipping\":{\"type\":\"boolean\"}";

    private static final String EXEMPT_REASON =
            "\"exemptReason\":{\"enum\":[\"CUSTOM_MADE\",\"PERISHABLE\",\"DIGITAL\",\"PERIODICAL\"]}";

    private static final String OFFER_REQUIRED_WITH_RETURN_POLICY =
            "\"offer\":{\"type\":\"object\",\"required\":[\"fulfillmentType\",\"returnPolicy\"]";

    /**
     * 类目 JSON Schema：与校验器同口径——类目属性的可选值与必填、类目要求的合规字段（compliance.required）与净含量都体现在
     * required 中，scripts/check_listing.py 能在本地查出。
     */
    public String jsonSchema(Category c) {
        AttributesSection attributes = attributesSection(c);
        String variantAttrs = variantAttrsProperties(c);
        List<String> complianceRequired = complianceRequired(c);
        String rootRequired = rootRequired(c, attributes.required(), complianceRequired);
        String schema = offerRequiredFor(c, genericSchema());
        return schema.replace("$ROOT_REQUIRED$", rootRequired)
                .replace(
                        "\"$ATTRIBUTES$\"",
                        "{\"type\":\"object\",\"additionalProperties\":false,\"properties\":{" + attributes.properties()
                                + "}"
                                + (attributes.required().isEmpty()
                                        ? ""
                                        : ",\"required\":[" + String.join(",", attributes.required()) + "]")
                                + "}")
                .replace(
                        "\"$VARIANT_ATTRS$\"",
                        "{\"type\":\"object\",\"additionalProperties\":false,\"properties\":{" + variantAttrs + "}}")
                .replace(
                        "\"$CATEGORY$\"",
                        "{\"type\":\"string\",\"pattern\":\"^[0-9]{1,19}$\",\"const\":\"" + c.id() + "\"}")
                .replace(
                        "\"$COMPLIANCE_REQUIRED$\"",
                        complianceRequired.isEmpty() ? "[]" : "[" + String.join(",", complianceRequired) + "]");
    }

    /** 普通属性一节：properties 内容与必填属性名（已加引号）。 */
    private record AttributesSection(String properties, List<String> required) {}

    /** 普通属性（非销售属性）的 properties 内容与必填列表。 */
    private static AttributesSection attributesSection(Category c) {
        StringBuilder attrs = new StringBuilder();
        List<String> required = new ArrayList<>();
        for (Attribute a : c.nonVariantAttributes()) {
            if (!attrs.isEmpty()) {
                attrs.append(",");
            }
            attrs.append("\"").append(a.code()).append("\":").append(attrSchema(a));
            if (a.required()) {
                required.add("\"" + a.code() + "\"");
            }
        }
        return new AttributesSection(attrs.toString(), required);
    }

    /** 销售属性（variantAttrs）的 properties 内容。 */
    private static String variantAttrsProperties(Category c) {
        StringBuilder variantAttrs = new StringBuilder();
        for (Attribute a : c.variantAttributes()) {
            if (!variantAttrs.isEmpty()) {
                variantAttrs.append(",");
            }
            variantAttrs.append("\"").append(a.code()).append("\":").append(attrSchema(a));
        }
        return variantAttrs.toString();
    }

    /** 类目要求的合规字段（compliance.required，已加引号）。 */
    private static List<String> complianceRequired(Category c) {
        return COMPLIANCE_SHAPES.entrySet().stream()
                .filter(e -> c.complianceFlags().contains(e.getKey()))
                .map(e -> "\"" + e.getValue().split("\\|", 2)[0] + "\"")
                .toList();
    }

    /** 根对象 required 的追加部分：有必填属性时 attributes、要求净含量时 netContent、有合规要求时 compliance。 */
    private static String rootRequired(Category c, List<String> required, List<String> complianceRequired) {
        StringBuilder rootRequired = new StringBuilder();
        if (!required.isEmpty()) {
            rootRequired.append(",\"attributes\"");
        }
        if (c.netContentRequired()) {
            rootRequired.append(",\"netContent\"");
        }
        if (!complianceRequired.isEmpty()) {
            rootRequired.append(",\"compliance\"");
        }
        return rootRequired.toString();
    }

    /** 类目没有默认退货政策时，offer 的 required 加上 returnPolicy。 */
    private static String offerRequiredFor(Category c, String schema) {
        if (!c.hasDefaultReturnPolicy()) {
            schema = schema.replace(OFFER_REQUIRED, OFFER_REQUIRED_WITH_RETURN_POLICY);
        }
        if (SiteContext.chinaSite()) {
            schema = schema.replace(
                    RETURN_POLICY_LAST_FIELD + "}}", RETURN_POLICY_LAST_FIELD + "," + EXEMPT_REASON + "}}");
        }
        return schema;
    }

    private static String attrSchema(Attribute a) {
        String values = a.allowedValues().stream()
                .map(v -> "\"" + v.replace("\\", "\\\\").replace("\"", "\\\"") + "\"")
                .collect(Collectors.joining(","));
        return switch (a.inputType()) {
            case "SINGLE" -> a.allowedValues().isEmpty() ? "{\"type\":\"string\"}" : "{\"enum\":[" + values + "]}";
            case "MULTI" ->
                "{\"type\":\"array\",\"minItems\":1,\"items\":"
                        + (a.allowedValues().isEmpty() ? "{\"type\":\"string\"}" : "{\"enum\":[" + values + "]}") + "}";
            case "NUMBER" -> "{\"type\":[\"number\",\"string\"]}";
            default -> "{\"type\":\"string\",\"maxLength\":255}";
        };
    }

    /**
     * 头部 JSON Schema 骨架（类目相关部分为占位：$CATEGORY$、$ATTRIBUTES$、$VARIANT_ATTRS$、$COMPLIANCE_REQUIRED$、$ROOT_REQUIRED$）。
     * id 一律为 19 位以内的数字字符串（校验器也接受不带引号的数字）。
     */
    String genericSchema() {
        return """
                {"$schema":"https://json-schema.org/draft/2020-12/schema","$id":"listing-md-v1.schema.json","title":"listing-md/v1 front matter","type":"object",\
                "required":["specVersion","categorySpecEtag","externalRef","revision","categoryId","brand","variants","images","offer"$ROOT_REQUIRED$],\
                "properties":{\
                "specVersion":{"const":"listing-md/v1"},\
                "categorySpecEtag":{"type":"string"},\
                "externalRef":{"type":"string","pattern":"^[A-Za-z0-9][A-Za-z0-9._-]{0,63}$"},\
                "revision":{"type":"integer","minimum":1},\
                "categoryId":"$CATEGORY$",\
                "brand":{"type":"string","minLength":1,"maxLength":128},\
                "modelNumber":{"type":"string","maxLength":128},\
                "variants":{"type":"array","minItems":1,"maxItems":100,"items":{"type":"object","required":["sellerSku"],"properties":{\
                "offerId":$ID$,\
                "sellerSku":{"type":"string","pattern":"^[A-Za-z0-9][A-Za-z0-9._-]{0,63}$"},\
                "gtin":{"type":"string","pattern":"^([0-9]{12}|[0-9]{13}|[0-9]{14})$"},\
                "variantAttrs":"$VARIANT_ATTRS$",\
                "weightLb":{"type":["number","string"]},\
                "packageDimsIn":{"type":"array","minItems":3,"maxItems":3,"items":{"type":["number","string"]}},\
                "handlingDays":{"type":"integer","minimum":0,"maximum":30}}}},\
                "attributes":"$ATTRIBUTES$",\
                "netContent":{"type":"object","required":["value","unit"],"properties":{"value":{"type":"number","exclusiveMinimum":0},"unit":{"enum":["OZ","FL_OZ","LB","CT"]},"unitCount":{"type":"integer","minimum":1}}},\
                "images":{"type":"array","minItems":1,"maxItems":30,"items":{"type":"object","required":["role","source"],"properties":{\
                "url":{"type":"string","pattern":"^https?://"},"uploadId":{"type":"string"},"role":{"enum":["MAIN","GALLERY"]},\
                "variantSkus":{"type":"array","items":{"type":"string"}},"altText":{"type":"string","maxLength":255},\
                "source":{"enum":["MANUFACTURER","OWN_PHOTO","SUPPLIER_LICENSED","BRAND_PROVIDED"]}}}},\
                "compliance":{"type":"object","required":"$COMPLIANCE_REQUIRED$","properties":{\
                "prop65":{"type":"object","required":["required"],"properties":{"required":{"type":"boolean"},"warningType":{"enum":["CANCER","REPRO","BOTH"]},"chemicals":{"type":"array","items":{"type":"string"}}}},\
                "hazmat":{"oneOf":[{"const":"NONE"},{"type":"object","required":["hazmatClass"],"properties":{"hazmatClass":{"type":"string"},"unNumber":{"type":"string","pattern":"^UN[0-9]{4}$"}}}]},\
                "batteries":{"type":"object","required":["type"],"properties":{"type":{"enum":["NONE","LITHIUM_ION","LITHIUM_METAL","ALKALINE"]},"packing":{"enum":["STANDALONE","IN_EQUIPMENT","WITH_EQUIPMENT"]},"contained":{"type":"boolean"},"wattHours":{"type":"number"}}},\
                "children":{"type":"object","required":["isChildrenProduct"],"properties":{"isChildrenProduct":{"type":"boolean"},"cpsiaCertNo":{"type":"string"},"minAgeMonths":{"type":"integer","minimum":0}}}}},\
                "shipRestriction":{"type":"object","properties":{"blockedStates":{"type":"array","items":{"type":"string","pattern":"^[A-Z]{2}$"}},"noPoBox":{"type":"boolean"},"noApoFpo":{"type":"boolean"}}},\
                "offer":{"type":"object","required":["fulfillmentType"],"properties":{"itemCondition":{"enum":["NEW"]},"fulfillmentType":{"enum":$FULFILLMENT_TYPES$},\
                "deliveryModes":{"type":"array","items":{"enum":$DELIVERY_MODES$}},"freightTemplateId":$ID$,"warrantyTermsId":$ID$,\
                "returnPolicy":{"type":"object","properties":{"returnable":{"type":"boolean"},"returnDays":{"type":"integer","minimum":1,"maximum":365},"buyerPaysReturnShipping":{"type":"boolean"}}},\
                "titleSuffix":{"type":"string","maxLength":128},"fulfillmentConfig":{"type":"object"}}},\
                "serviceOptions":{"type":"array","items":{"type":"object","required":["serviceOfferId","mode"],"properties":{"serviceOfferId":$ID$,"mode":{"enum":["INCLUDED","OPTIONAL"]}}}},\
                "publish":{"type":"boolean"}}}""".replace("$ID$", ID_SCHEMA)
                .replace("$FULFILLMENT_TYPES$", jsonArray(FulfillmentType.names()))
                .replace("$DELIVERY_MODES$", jsonArray(DeliveryBy.names()));
    }

    private static String jsonArray(List<String> values) {
        return values.stream().map(v -> "\"" + v + "\"").collect(Collectors.joining(",", "[", "]"));
    }

    /** 通用 Schema（技能包 reference/listing-md-v1.schema.json；类目相关部分放宽为任意对象，必填合规取决于类目）。 */
    public String genericSchemaResolved() {
        return genericSchema()
                .replace("$ROOT_REQUIRED$", "")
                .replace("\"$ATTRIBUTES$\"", "{\"type\":\"object\"}")
                .replace("\"$VARIANT_ATTRS$\"", "{\"type\":\"object\"}")
                .replace("\"$CATEGORY$\"", ID_SCHEMA)
                .replace("\"$COMPLIANCE_REQUIRED$\"", "[]");
    }

    /** 字段表（spec 的 specMarkdown 与技能包 reference/fields.md 共用；每列都转义竖线）。 */
    public static String fieldTable(List<FieldDoc> fields, boolean showCategoryValue) {
        StringBuilder md = new StringBuilder(
                "| Path | Type | Required | Unit | Allowed values | Description |\n| --- | --- | --- | --- | --- | --- |\n");
        for (FieldDoc f : fields) {
            List<String> allowed = !showCategoryValue && f.path().equals("categoryId") ? List.of() : f.allowedValues();
            md.append("| `")
                    .append(cell(f.path()))
                    .append("` | ")
                    .append(cell(f.type()))
                    .append(" | ")
                    .append(f.required() ? "yes" : "no")
                    .append(" | ")
                    .append(f.unit() == null ? "" : cell(f.unit()))
                    .append(" | ")
                    .append(cell(String.join(", ", allowed)))
                    .append(" | ")
                    .append(cell(f.description()))
                    .append(" |\n");
        }
        return md.toString();
    }

    public static String cell(String s) {
        return s.replace("\n", " ").replace("|", "\\|");
    }

    public String specMarkdown(Category c, String etag, List<FieldDoc> fields, String template, String example) {
        StringBuilder md = new StringBuilder();
        md.append("# Listing spec: ").append(c.path()).append("\n\n");
        md.append("- specVersion: `").append(ListingProtocolApi.SPEC_VERSION).append("`\n");
        md.append("- categoryId: `\"").append(c.id()).append("\"` (write ids as quoted strings)\n");
        md.append("- categorySpecEtag: `").append(etag).append("`\n");
        if (!c.complianceFlags().isEmpty()) {
            md.append("- Compliance required: ")
                    .append(String.join(", ", new java.util.TreeSet<>(c.complianceFlags())))
                    .append('\n');
        }
        md.append("\n## Fields\n\n").append(fieldTable(fields, true));
        md.append("\n## Body rules\n\n");
        for (Map.Entry<String, String> e : BODY_RULES.entrySet()) {
            md.append("- **## ")
                    .append(e.getKey())
                    .append("**: ")
                    .append(e.getValue())
                    .append('\n');
        }
        md.append("\n## Template\n\n```markdown\n").append(template).append("```\n");
        md.append("\n## Example (fictional values; take every value from your own sources)\n\n```markdown\n")
                .append(example)
                .append("```\n");
        return md.toString();
    }

    public static final Map<String, String> BODY_RULES = new java.util.LinkedHashMap<>();

    static {
        BODY_RULES.put(
                "Title",
                "Required. One line of plain text, at most 150 characters; no price, promotion, superlatives or all-caps words.");
        BODY_RULES.put(
                "Key Features", "Required. 3 to 7 bullet points; no price, promotion, superlatives or all-caps words.");
        BODY_RULES.put(
                "Description",
                "Required. Paragraphs, lists and bold text; no raw HTML, scripts or links; no prices or money amounts.");
        BODY_RULES.put("Specifications", SpecificationMatching.RULE);
        BODY_RULES.put("In the Box", "Optional. A bulleted list.");
        BODY_RULES.put(
                "Sources",
                "Required. Where each fact comes from (URLs, uploadIds of label photos). Only reviewers see it.");
    }
}
