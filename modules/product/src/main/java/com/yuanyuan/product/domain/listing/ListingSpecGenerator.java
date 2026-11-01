package com.yuanyuan.product.domain.listing;

import com.yuanyuan.common.crypto.Hashes;
import com.yuanyuan.product.api.ListingProtocolApi;
import com.yuanyuan.product.api.ListingProtocolApi.FieldDoc;
import com.yuanyuan.product.domain.listing.ListingCatalog.Attribute;
import com.yuanyuan.product.domain.listing.ListingCatalog.Category;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * 按类目实时生成发品规范：Markdown 模板、字段说明（属性编码、可选值、单位、必填）、头部 JSON Schema、示例与完整规范文档。
 * ETag 由类目内容与规则版本计算，类目属性变更后自动变化。
 */
public final class ListingSpecGenerator {

    /** 规则版本：校验规则或规范格式变化时递增，使所有类目的 ETag 失效。 */
    public static final String RULES_VERSION = "2026-11-13.1";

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

    public List<FieldDoc> fields(Category c) {
        List<FieldDoc> f = new ArrayList<>();
        f.add(new FieldDoc(
                "specVersion", "string", true, null, List.of(ListingProtocolApi.SPEC_VERSION), "Protocol version."));
        f.add(new FieldDoc(
                "categorySpecEtag",
                "string",
                true,
                null,
                List.of(),
                "The ETag of this spec. Fetch the spec again when it changes."));
        f.add(
                new FieldDoc(
                        "externalRef",
                        "string",
                        true,
                        null,
                        List.of(),
                        "Your own ID for this product family; unique per merchant, reuse it for updates. 1-64 of [A-Za-z0-9._-]."));
        f.add(new FieldDoc(
                "revision",
                "integer",
                true,
                null,
                List.of(),
                "1 for the first submission, then the latest revision + 1. Reuse the same revision when retrying."));
        f.add(new FieldDoc(
                "categoryId",
                "integer",
                true,
                null,
                List.of(String.valueOf(c.id())),
                "Leaf category: " + c.path() + "."));
        f.add(new FieldDoc(
                "brand",
                "string",
                true,
                null,
                List.of(),
                "Brand name as printed on the product; use Generic when there is no brand."));
        f.add(new FieldDoc("modelNumber", "string", false, null, List.of(), "Manufacturer part number (MPN)."));
        f.add(new FieldDoc(
                "variants[]",
                "list",
                true,
                null,
                List.of(),
                "One entry per variant (at most " + ListingValidator.MAX_VARIANTS + ")."));
        f.add(new FieldDoc(
                "variants[].offerId", "integer", false, null, List.of(), "Only when updating an existing offer."));
        f.add(new FieldDoc(
                "variants[].sellerSku",
                "string",
                true,
                null,
                List.of(),
                "Your SKU for the variant; unique. 1-64 of [A-Za-z0-9._-]."));
        f.add(
                new FieldDoc(
                        "variants[].gtin",
                        "string",
                        false,
                        null,
                        List.of(),
                        "UPC/EAN/GTIN as a quoted string of 12, 13 or 14 digits. Omit only for private-label items without one."));
        for (Attribute a : c.variantAttributes()) {
            f.add(new FieldDoc(
                    "variants[].variantAttrs." + a.code(),
                    type(a),
                    false,
                    a.unit(),
                    a.allowedValues(),
                    "Variant dimension: " + a.name() + ". All variants use the same dimensions."));
        }
        f.add(new FieldDoc(
                "variants[].weightLb", "number", true, "lb", List.of(), "Shipping weight in pounds (physical items)."));
        f.add(new FieldDoc(
                "variants[].packageDimsIn",
                "number[3]",
                true,
                "in",
                List.of(),
                "Package [length, width, height] in inches (physical items)."));
        f.add(new FieldDoc(
                "variants[].handlingDays",
                "integer",
                false,
                "business days",
                List.of(),
                "Handling time 0-30; defaults to the warehouse setting."));
        for (Attribute a : c.nonVariantAttributes()) {
            f.add(new FieldDoc(
                    "attributes." + a.code(), type(a), a.required(), a.unit(), a.allowedValues(), a.name() + "."));
        }
        f.add(new FieldDoc(
                "netContent",
                "object",
                c.netContentRequired(),
                null,
                List.of(),
                "{value, unit, unitCount} for unit pricing."));
        f.add(new FieldDoc(
                "netContent.unit",
                "enum",
                c.netContentRequired(),
                null,
                ListingValidator.NET_UNITS,
                "Unit of the net content."));
        f.add(new FieldDoc(
                "images[]",
                "list",
                true,
                null,
                List.of(),
                "At least one MAIN image; longer side >= 1000 px; MAIN on pure white."));
        f.add(new FieldDoc(
                "images[].url", "string", false, null, List.of(), "Public http(s) JPEG or PNG URL (or uploadId)."));
        f.add(new FieldDoc("images[].role", "enum", true, null, ListingValidator.IMAGE_ROLES, "MAIN or GALLERY."));
        f.add(new FieldDoc(
                "images[].source", "enum", true, null, ListingValidator.IMAGE_SOURCES, "Where the image comes from."));
        f.add(new FieldDoc(
                "images[].variantSkus", "string[]", false, null, List.of(), "Variants the image shows; empty = all."));
        f.add(new FieldDoc(
                "images[].altText", "string", false, null, List.of(), "Accessible description, up to 255 characters."));
        f.add(new FieldDoc(
                "compliance.prop65",
                "object",
                c.complianceFlags().contains("PROP65"),
                null,
                List.of(),
                "{required, warningType: CANCER | REPRO | BOTH, chemicals[]}."));
        f.add(new FieldDoc(
                "compliance.hazmat",
                "NONE | object",
                c.complianceFlags().contains("HAZMAT"),
                null,
                ListingValidator.HAZMAT_CLASSES,
                "NONE, or {hazmatClass, unNumber}."));
        f.add(new FieldDoc(
                "compliance.batteries",
                "object",
                c.complianceFlags().contains("BATTERIES"),
                null,
                ListingValidator.BATTERY_TYPES,
                "{type, packing: STANDALONE | IN_EQUIPMENT | WITH_EQUIPMENT, wattHours}."));
        f.add(new FieldDoc(
                "compliance.children",
                "object",
                c.complianceFlags().contains("CHILDREN"),
                null,
                List.of(),
                "{isChildrenProduct, cpsiaCertNo, minAgeMonths}; children's products need a CPSIA certificate."));
        f.add(new FieldDoc(
                "shipRestriction",
                "object",
                false,
                null,
                List.of(),
                "{blockedStates: [two-letter codes], noPoBox, noApoFpo}."));
        f.add(new FieldDoc(
                "offer.itemCondition", "enum", false, null, ListingValidator.CONDITIONS, "Defaults to NEW."));
        f.add(new FieldDoc(
                "offer.fulfillmentType",
                "enum",
                true,
                null,
                ListingValidator.FULFILLMENT_TYPES,
                "PHYSICAL for shipped goods."));
        f.add(new FieldDoc(
                "offer.deliveryModes",
                "enum[]",
                false,
                null,
                ListingValidator.DELIVERY_MODES,
                "Who delivers; empty = merchant default."));
        f.add(new FieldDoc(
                "offer.freightTemplateId", "integer", false, null, List.of(), "Shipping template; empty = default."));
        f.add(new FieldDoc("offer.warrantyTermsId", "integer", false, null, List.of(), "Warranty terms of the shop."));
        f.add(new FieldDoc(
                "offer.returnPolicy",
                "object",
                false,
                null,
                List.of(),
                "{returnable, returnDays, buyerPaysReturnShipping}; empty = category default."));
        f.add(new FieldDoc(
                "offer.titleSuffix",
                "string",
                false,
                null,
                List.of(),
                "Short merchant note shown after the title, up to 128 characters."));
        f.add(new FieldDoc(
                "serviceOptions[]",
                "list",
                false,
                null,
                ListingValidator.SERVICE_MODES,
                "{serviceOfferId, mode: INCLUDED | OPTIONAL}."));
        f.add(new FieldDoc(
                "publish",
                "boolean",
                false,
                null,
                List.of(),
                "true = publish automatically after approval once price and stock are set (needs listing:publish)."));
        return f;
    }

    private static String type(Attribute a) {
        return switch (a.inputType()) {
            case "SINGLE" -> "enum";
            case "MULTI" -> "enum[]";
            case "NUMBER" -> "number";
            default -> "string";
        };
    }

    // ------------------------------------------------------------------ 模板与示例

    public String template(Category c, String etag) {
        StringBuilder y = new StringBuilder();
        y.append("---\n");
        y.append("specVersion: ").append(ListingProtocolApi.SPEC_VERSION).append('\n');
        y.append("categorySpecEtag: \"").append(etag).append("\"\n");
        y.append("externalRef: <your-family-id>\n");
        y.append("revision: 1\n");
        y.append("categoryId: ").append(c.id()).append('\n');
        y.append("brand: <brand>\n");
        y.append("modelNumber: <mpn>\n");
        y.append("variants:\n");
        y.append("  - sellerSku: <sku>\n");
        y.append("    gtin: \"<12-14 digits>\"\n");
        if (!c.variantAttributes().isEmpty()) {
            y.append("    variantAttrs: { ");
            y.append(c.variantAttributes().stream()
                    .map(a -> a.code() + ": " + placeholder(a))
                    .collect(Collectors.joining(", ")));
            y.append(" }\n");
        }
        y.append("    weightLb: <lb>\n");
        y.append("    packageDimsIn: [<l>, <w>, <h>]\n");
        if (!c.nonVariantAttributes().isEmpty()) {
            y.append("attributes:\n");
            for (Attribute a : c.nonVariantAttributes()) {
                y.append("  ").append(a.code()).append(": ").append(placeholder(a));
                y.append(a.required() ? "   # required" : "   # optional").append('\n');
            }
        }
        if (c.netContentRequired()) {
            y.append("netContent: { value: <number>, unit: <OZ | FL_OZ | LB | CT>, unitCount: 1 }\n");
        }
        y.append("images:\n");
        y.append("  - url: https://<public-image-url>.jpg\n");
        y.append("    role: MAIN\n");
        y.append("    altText: <what the image shows>\n");
        y.append("    source: <MANUFACTURER | OWN_PHOTO | SUPPLIER_LICENSED | BRAND_PROVIDED>\n");
        y.append("compliance:\n");
        y.append("  prop65: { required: false }\n");
        y.append("  hazmat: NONE\n");
        y.append("  batteries: { type: NONE }\n");
        y.append("  children: { isChildrenProduct: false }\n");
        y.append("offer:\n");
        y.append("  itemCondition: NEW\n");
        y.append("  fulfillmentType: PHYSICAL\n");
        y.append("  deliveryModes: [PLATFORM]\n");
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

    /** 用可选值的第一项填满的示例（数据为虚构，便于 Agent 理解格式）。 */
    public String example(Category c, String etag) {
        StringBuilder y = new StringBuilder();
        y.append("---\n");
        y.append("specVersion: ").append(ListingProtocolApi.SPEC_VERSION).append('\n');
        y.append("categorySpecEtag: \"").append(etag).append("\"\n");
        y.append("externalRef: EXAMPLE-1\n");
        y.append("revision: 1\n");
        y.append("categoryId: ").append(c.id()).append('\n');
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
        y.append("compliance:\n  prop65: { required: false }\n  hazmat: NONE\n  batteries: { type: NONE }\n");
        y.append("  children: { isChildrenProduct: false }\n");
        y.append("offer:\n  itemCondition: NEW\n  fulfillmentType: PHYSICAL\n  deliveryModes: [PLATFORM]\n");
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

    public String jsonSchema(Category c) {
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
        StringBuilder variantAttrs = new StringBuilder();
        for (Attribute a : c.variantAttributes()) {
            if (!variantAttrs.isEmpty()) {
                variantAttrs.append(",");
            }
            variantAttrs.append("\"").append(a.code()).append("\":").append(attrSchema(a));
        }
        String base = genericSchema();
        return base.replace(
                        "\"$ATTRIBUTES$\"",
                        "{\"type\":\"object\",\"additionalProperties\":false,\"properties\":{" + attrs + "}"
                                + (required.isEmpty() ? "" : ",\"required\":[" + String.join(",", required) + "]")
                                + "}")
                .replace(
                        "\"$VARIANT_ATTRS$\"",
                        "{\"type\":\"object\",\"additionalProperties\":false,\"properties\":{" + variantAttrs + "}}")
                .replace("\"$CATEGORY$\"", "{\"const\":" + c.id() + "}");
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

    /** 头部通用 JSON Schema（技能包 reference/listing-md-v1.schema.json，类目相关部分为占位）。 */
    public String genericSchema() {
        return """
                {"$schema":"https://json-schema.org/draft/2020-12/schema","$id":"listing-md-v1.schema.json","title":"listing-md/v1 front matter","type":"object",\
                "required":["specVersion","categorySpecEtag","externalRef","revision","categoryId","brand","variants","images","offer"],\
                "properties":{\
                "specVersion":{"const":"listing-md/v1"},\
                "categorySpecEtag":{"type":"string"},\
                "externalRef":{"type":"string","pattern":"^[A-Za-z0-9][A-Za-z0-9._-]{0,63}$"},\
                "revision":{"type":"integer","minimum":1},\
                "categoryId":"$CATEGORY$",\
                "brand":{"type":"string","minLength":1,"maxLength":128},\
                "modelNumber":{"type":"string","maxLength":128},\
                "variants":{"type":"array","minItems":1,"maxItems":100,"items":{"type":"object","required":["sellerSku"],"properties":{\
                "offerId":{"type":"integer"},\
                "sellerSku":{"type":"string","pattern":"^[A-Za-z0-9][A-Za-z0-9._-]{0,63}$"},\
                "gtin":{"type":"string","pattern":"^(\\\\d{12}|\\\\d{13}|\\\\d{14})$"},\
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
                "compliance":{"type":"object","properties":{\
                "prop65":{"type":"object","required":["required"],"properties":{"required":{"type":"boolean"},"warningType":{"enum":["CANCER","REPRO","BOTH"]},"chemicals":{"type":"array","items":{"type":"string"}}}},\
                "hazmat":{"oneOf":[{"const":"NONE"},{"type":"object","required":["hazmatClass"],"properties":{"hazmatClass":{"type":"string"},"unNumber":{"type":"string","pattern":"^UN\\\\d{4}$"}}}]},\
                "batteries":{"type":"object","required":["type"],"properties":{"type":{"enum":["NONE","LITHIUM_ION","LITHIUM_METAL","ALKALINE"]},"packing":{"enum":["STANDALONE","IN_EQUIPMENT","WITH_EQUIPMENT"]},"contained":{"type":"boolean"},"wattHours":{"type":"number"}}},\
                "children":{"type":"object","required":["isChildrenProduct"],"properties":{"isChildrenProduct":{"type":"boolean"},"cpsiaCertNo":{"type":"string"},"minAgeMonths":{"type":"integer","minimum":0}}}}},\
                "shipRestriction":{"type":"object","properties":{"blockedStates":{"type":"array","items":{"type":"string","pattern":"^[A-Z]{2}$"}},"noPoBox":{"type":"boolean"},"noApoFpo":{"type":"boolean"}}},\
                "offer":{"type":"object","required":["fulfillmentType"],"properties":{"itemCondition":{"enum":["NEW"]},"fulfillmentType":{"enum":["PHYSICAL","VOUCHER","CREDENTIAL"]},\
                "deliveryModes":{"type":"array","items":{"enum":["PLATFORM","SELLER"]}},"freightTemplateId":{"type":"integer"},"warrantyTermsId":{"type":"integer"},\
                "returnPolicy":{"type":"object","properties":{"returnable":{"type":"boolean"},"returnDays":{"type":"integer","minimum":1,"maximum":365},"buyerPaysReturnShipping":{"type":"boolean"}}},\
                "titleSuffix":{"type":"string","maxLength":128}}},\
                "serviceOptions":{"type":"array","items":{"type":"object","required":["serviceOfferId","mode"],"properties":{"serviceOfferId":{"type":"integer"},"mode":{"enum":["INCLUDED","OPTIONAL"]}}}},\
                "publish":{"type":"boolean"}}}""";
    }

    /** 通用 Schema（类目相关部分放宽为任意对象）。 */
    public String genericSchemaResolved() {
        return genericSchema()
                .replace("\"$ATTRIBUTES$\"", "{\"type\":\"object\"}")
                .replace("\"$VARIANT_ATTRS$\"", "{\"type\":\"object\"}")
                .replace("\"$CATEGORY$\"", "{\"type\":\"integer\"}");
    }

    public String specMarkdown(Category c, String etag, List<FieldDoc> fields, String template, String example) {
        StringBuilder md = new StringBuilder();
        md.append("# Listing spec: ").append(c.path()).append("\n\n");
        md.append("- specVersion: `").append(ListingProtocolApi.SPEC_VERSION).append("`\n");
        md.append("- categoryId: `").append(c.id()).append("`\n");
        md.append("- categorySpecEtag: `").append(etag).append("`\n");
        if (!c.complianceFlags().isEmpty()) {
            md.append("- Compliance required: ")
                    .append(String.join(", ", new java.util.TreeSet<>(c.complianceFlags())))
                    .append('\n');
        }
        md.append(
                "\n## Fields\n\n| Path | Type | Required | Unit | Allowed values | Description |\n| --- | --- | --- | --- | --- | --- |\n");
        for (FieldDoc f : fields) {
            md.append("| `")
                    .append(f.path())
                    .append("` | ")
                    .append(f.type())
                    .append(" | ")
                    .append(f.required() ? "yes" : "no")
                    .append(" | ")
                    .append(f.unit() == null ? "" : f.unit())
                    .append(" | ")
                    .append(String.join(", ", f.allowedValues()).replace("|", "\\|"))
                    .append(" | ")
                    .append(f.description().replace("|", "\\|"))
                    .append(" |\n");
        }
        md.append("\n## Body rules\n\n");
        for (Map.Entry<String, String> e : BODY_RULES.entrySet()) {
            md.append("- **## ")
                    .append(e.getKey())
                    .append("**: ")
                    .append(e.getValue())
                    .append('\n');
        }
        md.append("\n## Template\n\n```markdown\n").append(template).append("```\n");
        md.append("\n## Example\n\n```markdown\n").append(example).append("```\n");
        return md.toString();
    }

    public static final Map<String, String> BODY_RULES = new java.util.LinkedHashMap<>();

    static {
        BODY_RULES.put(
                "Title",
                "Required. One line of plain text, at most 150 characters; no price, promotion or all-caps words.");
        BODY_RULES.put("Key Features", "Required. 3 to 7 bullet points.");
        BODY_RULES.put("Description", "Required. Paragraphs, lists and bold text; no raw HTML, scripts or links.");
        BODY_RULES.put(
                "Specifications",
                "Optional. A two-column table (Name | Value). Rows named like an attribute code fill that attribute; the front matter wins on conflict.");
        BODY_RULES.put("In the Box", "Optional. A bulleted list.");
        BODY_RULES.put(
                "Sources",
                "Required. Where each fact comes from (URLs, uploadIds of label photos). Only reviewers see it.");
    }
}
