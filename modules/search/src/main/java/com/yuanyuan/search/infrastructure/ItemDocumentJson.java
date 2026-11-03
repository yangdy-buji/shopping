package com.yuanyuan.search.infrastructure;

import com.yuanyuan.search.domain.ItemDocument;
import java.math.BigDecimal;
import java.util.List;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/** 文档 → 索引 JSON（字段名与 item-index.json 映射一致，id 一律写成字符串）。 */
final class ItemDocumentJson {

    private ItemDocumentJson() {}

    static ObjectNode toJson(ItemDocument d, JsonMapper json) {
        ObjectNode o = json.createObjectNode();
        o.put("product_id", String.valueOf(d.productId()));
        o.put("family_id", String.valueOf(d.familyId()));
        o.put("title", d.title());
        o.put("gtin", d.gtin());
        o.put("model_number", d.modelNumber());
        o.put("brand_id", d.brandId() == null ? null : String.valueOf(d.brandId()));
        o.put("brand_name", d.brandName());
        ids(o.putArray("category_ids"), d.categoryIds());
        ids(o.putArray("frontend_category_ids"), d.frontendCategoryIds());
        ArrayNode attrs = o.putArray("attrs");
        for (ItemDocument.Attr a : d.attrs()) {
            ObjectNode n = attrs.addObject();
            n.put("attr_id", String.valueOf(a.attrId()));
            n.put("attr_name", a.attrName());
            n.put("value_id", a.valueId() == null ? null : String.valueOf(a.valueId()));
            n.put("value", a.value());
            n.put("num_value", a.numValue());
        }
        o.put("min_price", d.minPrice());
        o.put("max_price", d.maxPrice());
        o.put("min_strike_price", d.minStrikePrice());
        o.put("offer_count", d.offerCount());
        ids(o.putArray("seller_ids"), d.sellerIds());
        o.put("lowest_offer_id", String.valueOf(d.lowestOfferId()));
        o.put("in_stock", d.inStock());
        names(o.putArray("fulfillment_types"), d.fulfillmentTypes());
        o.put("has_install_service", d.hasInstallService());
        names(o.putArray("delivery_modes"), d.deliveryModes());
        o.put("sales", d.sales());
        o.put("rating_avg", d.ratingAvg());
        o.put("review_count", d.reviewCount());
        o.put("rating_sort", d.ratingSort() == null ? BigDecimal.ZERO : d.ratingSort());
        strings(o.putArray("tags"), d.tags());
        strings(o.putArray("ext_tags"), d.extTags());
        o.put("price_hidden", d.priceHidden());
        o.put("slug", d.slug());
        strings(o.putArray("bullet_points"), d.bulletPoints());
        o.put("main_image", d.mainImage());
        o.put(
                "first_on_shelf_time",
                d.firstOnShelfTime() == null ? null : d.firstOnShelfTime().toString());
        if (!d.suggestInputs().isEmpty()) {
            ObjectNode s = o.putObject("suggest");
            strings(s.putArray("input"), d.suggestInputs());
            s.put("weight", 1);
        }
        return o;
    }

    private static void ids(ArrayNode arr, List<Long> ids) {
        if (ids != null) {
            ids.forEach(id -> arr.add(String.valueOf(id)));
        }
    }

    private static void names(ArrayNode arr, List<? extends Enum<?>> values) {
        if (values != null) {
            values.forEach(v -> arr.add(v.name()));
        }
    }

    private static void strings(ArrayNode arr, List<String> values) {
        if (values != null) {
            values.forEach(arr::add);
        }
    }
}
