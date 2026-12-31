package com.yuanyuan.product.application.transfer;

import com.yuanyuan.common.site.SiteContext;
import com.yuanyuan.product.api.ListingProtocolApi;
import com.yuanyuan.product.api.ListingProtocolApi.ListingSpec;
import com.yuanyuan.product.api.ProductTransferApi.TransferDocument;
import com.yuanyuan.product.api.ProductTransferApi.TransferImage;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 导出文件 → 发品协议文档（listing-md/v1）：按目标类目规格只带它有的属性（编码对应），没有价格与库存，publish: false。
 * 标量一律写成 JSON 字符串（YAML 双引号标量的子集），中文与特殊字符不会破坏 frontmatter。
 */
final class ListingMarkdown {

    static final String GENERIC_BRAND = "Generic";

    private ListingMarkdown() {}

    record Result(String markdown, List<String> droppedAttributes) {}

    /**
     * 生成一份发品协议文档：frontmatter 写类目与规格 etag、外部引用与修订号、品牌（缺省 Generic）、单个变体（销售属性、重量、包装尺寸）、
     * 目标类目有的属性（类型不对或类目没有的记入 droppedAttributes）、图片（第一张为主图）、固定的实物平台配送报价，publish: false；
     * 正文写标题、卖点、描述（去掉二级标题）、包装清单与来源说明。
     */
    static Result render(TransferDocument d, ListingSpec spec, String ref, int revision, List<BigDecimal> dims) {
        Map<String, String> attrTypes = ProductTransferService.fieldTypes(spec, "attributes.");
        Map<String, String> variantTypes = ProductTransferService.fieldTypes(spec, "variants[].variantAttrs.");
        List<String> dropped = new ArrayList<>();
        StringBuilder y = new StringBuilder("---\n");
        appendHeader(y, d, spec, ref, revision);
        appendVariant(y, d, ref, dims, variantTypes, dropped);
        appendAttributes(y, d, attrTypes, dropped);
        appendImages(y, d);
        y.append("offer:\n");
        y.append("  itemCondition: NEW\n");
        y.append("  fulfillmentType: PHYSICAL\n");
        y.append("  deliveryModes: [PLATFORM]\n");
        if (SiteContext.chinaSite() && returnPolicyRequired(spec)) {
            // 导出文件没有退货政策：先按法定的七天无理由导入，发品人在商品里再改（cn-#167）
            y.append("  returnPolicy: { returnable: true, returnDays: 7, buyerPaysReturnShipping: true }\n");
        }
        y.append("publish: false\n");
        y.append("---\n");
        appendBody(y, d);
        return new Result(y.toString(), List.copyOf(dropped));
    }

    private static boolean returnPolicyRequired(ListingSpec spec) {
        return spec.fields() != null
                && spec.fields().stream().anyMatch(f -> f.required() && "offer.returnPolicy".equals(f.path()));
    }

    /** frontmatter 头部：规格版本、类目规格 etag、外部引用与修订号、类目、品牌（缺省 Generic）与型号。 */
    private static void appendHeader(StringBuilder y, TransferDocument d, ListingSpec spec, String ref, int revision) {
        y.append("specVersion: ").append(ListingProtocolApi.SPEC_VERSION).append('\n');
        y.append("categorySpecEtag: ").append(q(spec.etag())).append('\n');
        y.append("externalRef: ").append(ref).append('\n');
        y.append("revision: ").append(revision).append('\n');
        y.append("categoryId: ").append(q(String.valueOf(spec.categoryId()))).append('\n');
        y.append("brand: ")
                .append(q(blank(d.brand()) ? GENERIC_BRAND : oneLine(d.brand())))
                .append('\n');
        if (!blank(d.modelNumber())) {
            y.append("modelNumber: ").append(q(oneLine(d.modelNumber()))).append('\n');
        }
    }

    /** 单个变体：sellerSku、GTIN、目标类目有的销售属性（其余记入 dropped）、重量与包装尺寸。 */
    private static void appendVariant(
            StringBuilder y,
            TransferDocument d,
            String ref,
            List<BigDecimal> dims,
            Map<String, String> variantTypes,
            List<String> dropped) {
        y.append("variants:\n");
        y.append("  - sellerSku: ").append(ref).append('\n');
        if (!blank(d.gtin())) {
            y.append("    gtin: ").append(q(d.gtin().strip())).append('\n');
        }
        Map<String, String> va = d.variantAttrs() == null ? Map.of() : d.variantAttrs();
        List<String> keptVariant = new ArrayList<>();
        va.forEach((code, value) -> {
            if (variantTypes.containsKey(code) && !blank(value)) {
                keptVariant.add(code);
            } else {
                dropped.add(code);
            }
        });
        if (!keptVariant.isEmpty()) {
            y.append("    variantAttrs:\n");
            for (String code : keptVariant) {
                y.append("      ")
                        .append(code)
                        .append(": ")
                        .append(q(va.get(code).strip()))
                        .append('\n');
            }
        }
        if (d.weightLb() != null && d.weightLb().signum() > 0) {
            y.append("    weightLb: ")
                    .append(d.weightLb().stripTrailingZeros().toPlainString())
                    .append('\n');
        }
        if (dims != null && dims.size() == 3) {
            y.append("    packageDimsIn: [")
                    .append(String.join(
                            ", ",
                            dims.stream()
                                    .map(x -> x.stripTrailingZeros().toPlainString())
                                    .toList()))
                    .append("]\n");
        }
    }

    /** 目标类目有的属性（按字段类型写数组、数字或字符串；类型不对或类目没有的记入 dropped）。 */
    private static void appendAttributes(
            StringBuilder y, TransferDocument d, Map<String, String> attrTypes, List<String> dropped) {
        Map<String, List<String>> attrs = d.attributes() == null ? Map.of() : d.attributes();
        StringBuilder a = new StringBuilder();
        attrs.forEach((code, values) -> {
            String type = attrTypes.get(code);
            List<String> vs = values == null
                    ? List.of()
                    : values.stream().filter(v -> !blank(v)).toList();
            if (type == null || vs.isEmpty()) {
                dropped.add(code);
                return;
            }
            a.append("  ").append(code).append(": ");
            if (type.endsWith("[]")) {
                a.append('[')
                        .append(String.join(
                                ", ", vs.stream().map(ListingMarkdown::q).toList()))
                        .append(']');
            } else if (type.equals("number") && vs.getFirst().strip().matches("-?\\d+(\\.\\d+)?")) {
                a.append(vs.getFirst().strip());
            } else {
                a.append(q(vs.getFirst().strip()));
            }
            a.append('\n');
        });
        if (!a.isEmpty()) {
            y.append("attributes:\n").append(a);
        }
    }

    /** 图片：第一张为主图，altText 缺省用标题，来源一律 OWN_PHOTO。 */
    private static void appendImages(StringBuilder y, TransferDocument d) {
        List<TransferImage> images = d.images() == null ? List.of() : d.images();
        if (!images.isEmpty()) {
            y.append("images:\n");
            for (int i = 0; i < images.size(); i++) {
                TransferImage img = images.get(i);
                y.append("  - url: ").append(q(img.url())).append('\n');
                y.append("    role: ").append(i == 0 ? "MAIN" : "GALLERY").append('\n');
                String alt = blank(img.altText()) ? d.title() : img.altText();
                y.append("    altText: ").append(q(truncate(oneLine(alt), 120))).append('\n');
                y.append("    source: OWN_PHOTO\n");
            }
        }
    }

    /** 正文：标题、卖点（缺省用标题）、描述（去掉二级标题）、包装清单与来源说明。 */
    private static void appendBody(StringBuilder y, TransferDocument d) {
        y.append("## Title\n").append(oneLine(d.title())).append("\n\n");
        y.append("## Key Features\n");
        List<String> features = d.keyFeatures() == null
                ? List.of()
                : d.keyFeatures().stream().filter(f -> !blank(f)).toList();
        for (String f : features.isEmpty() ? List.of(d.title()) : features) {
            y.append("- ").append(oneLine(f)).append('\n');
        }
        y.append("\n## Description\n");
        String desc = blank(d.description()) ? d.title() : d.description();
        for (String line : desc.strip().split("\\R")) {
            // 正文里不允许出现二级标题（会被当成新章节）
            y.append(line.startsWith("#") ? line.replaceFirst("^#+\\s*", "") : line)
                    .append('\n');
        }
        List<String> box = d.inTheBox() == null
                ? List.of()
                : d.inTheBox().stream().filter(x -> !blank(x)).toList();
        if (!box.isEmpty()) {
            y.append("\n## In the Box\n");
            box.forEach(x -> y.append("- ").append(oneLine(x)).append('\n'));
        }
        y.append("\n## Sources\n");
        y.append("- exported from ")
                .append(blank(d.sourceSite()) ? "another site" : oneLine(d.sourceSite()))
                .append(" product ")
                .append(d.sourceProductId())
                .append(" (title, attributes, images)\n");
    }

    static boolean blank(String s) {
        return s == null || s.isBlank();
    }

    static String oneLine(String s) {
        return s == null ? "" : s.replaceAll("\\s+", " ").strip();
    }

    static String truncate(String s, int max) {
        return s.length() <= max ? s : s.substring(0, max);
    }

    /** JSON 字符串（YAML 双引号标量）。 */
    static String q(String s) {
        String v = s == null ? "" : s;
        StringBuilder b = new StringBuilder("\"");
        for (int i = 0; i < v.length(); i++) {
            char c = v.charAt(i);
            switch (c) {
                case '"' -> b.append("\\\"");
                case '\\' -> b.append("\\\\");
                case '\n' -> b.append("\\n");
                case '\r' -> b.append("\\r");
                case '\t' -> b.append("\\t");
                default -> {
                    if (c < 0x20) {
                        b.append(String.format("\\u%04x", (int) c));
                    } else {
                        b.append(c);
                    }
                }
            }
        }
        return b.append('"').toString();
    }
}
