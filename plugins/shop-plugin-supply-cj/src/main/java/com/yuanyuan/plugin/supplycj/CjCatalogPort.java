package com.yuanyuan.plugin.supplycj;

import com.yuanyuan.common.Money;
import com.yuanyuan.spi.CallContext;
import com.yuanyuan.spi.supply.CatalogPage;
import com.yuanyuan.spi.supply.CatalogPort;
import com.yuanyuan.spi.supply.CatalogQuery;
import com.yuanyuan.spi.supply.SourceCategory;
import com.yuanyuan.spi.supply.SourceProduct;
import com.yuanyuan.spi.supply.SourceVariant;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.net.URI;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import tools.jackson.databind.JsonNode;

/**
 * 目录：类目 {@code product/getCategory}（三级展开成扁平列表）、搜索 {@code product/listV2}（固定 countryCode=US、verifiedWarehouse=1，size ≤ 100，
 * 50 积分；CJ 总记录上限 6,000，超出时每条结果带属性 {@code catalogTruncated=true}，大类目按三级类目拆分搜索）、详情 {@code product/query}（10 积分；
 * 没带变体时再调 {@code product/variant/query}）。重量（克）、尺寸（毫米，{@code dimsMm} = 长x宽x高）、{@code entryCode} → {@code hsCode} 进变体
 * attributes；{@code productProEnSet}（物流属性）与图片地址列表（{@code imageUrls}，逗号分隔，供 G1 素材登记）进商品 attributes。金额只认 USD。
 */
final class CjCatalogPort implements CatalogPort {

    static final int MAX_RECORDS = 6000;

    private final CjHttp http;

    CjCatalogPort(CjHttp http) {
        this.http = http;
    }

    @Override
    public List<SourceCategory> categories(CallContext ctx) {
        CjHttp.Session s = http.session(ctx);
        JsonNode d = s.require(s.get("getCategory", "product/getCategory", null, 10, false), "getCategory", false);
        List<SourceCategory> out = new ArrayList<>();
        for (JsonNode first : CjCodec.list(d)) {
            String firstId = CjCodec.text(first, "categoryFirstId");
            if (firstId != null) {
                out.add(new SourceCategory(firstId, CjCodec.text(first, "categoryFirstName", ""), ""));
            }
            for (JsonNode second : CjCodec.list(first.get("categoryFirstList"))) {
                String secondId = CjCodec.text(second, "categorySecondId");
                if (secondId != null) {
                    out.add(new SourceCategory(
                            secondId, CjCodec.text(second, "categorySecondName", ""), firstId == null ? "" : firstId));
                }
                for (JsonNode third : CjCodec.list(second.get("categorySecondList"))) {
                    String id = CjCodec.text(third, "categoryId");
                    if (id != null) {
                        out.add(new SourceCategory(
                                id, CjCodec.text(third, "categoryName", ""), secondId == null ? "" : secondId));
                    }
                }
            }
        }
        return out;
    }

    @Override
    public CatalogPage search(CallContext ctx, CatalogQuery query) {
        CjHttp.Session s = http.session(ctx);
        JsonNode d = s.require(
                s.get(
                        "listV2",
                        "product/listV2",
                        CjHttp.query(
                                "keyWord",
                                query.keyword().isBlank() ? null : query.keyword(),
                                "categoryId",
                                query.categoryId().isBlank() ? null : query.categoryId(),
                                "page",
                                String.valueOf(query.page()),
                                "size",
                                String.valueOf(query.pageSize()),
                                "countryCode",
                                "US",
                                "verifiedWarehouse",
                                "1"),
                        50,
                        false),
                "listV2",
                false);
        long total = CjCodec.longValue(d, "totalRecords", 0);
        boolean truncated = total > MAX_RECORDS;
        long reachable = Math.min(total, MAX_RECORDS);
        List<SourceProduct> items = new ArrayList<>();
        List<JsonNode> raw = new ArrayList<>();
        for (JsonNode c : CjCodec.list(d.get("content"))) {
            raw.addAll(CjCodec.list(c.get("productList")));
        }
        raw.addAll(CjCodec.list(d.get("list")));
        for (JsonNode p : raw) {
            String id = CjCodec.text(p, "id");
            if (id == null) {
                id = CjCodec.text(p, "pid");
            }
            if (id == null) {
                continue;
            }
            Map<String, String> attrs = new LinkedHashMap<>();
            putIf(attrs, "sku", CjCodec.text(p, "sku"));
            Money price = CjCodec.usd(p, "sellPrice");
            if (price != null) {
                attrs.put("sellPrice", price.amount().toPlainString());
            }
            if (truncated) {
                attrs.put("catalogTruncated", "true");
            }
            String image = CjCodec.text(p, "bigImage");
            items.add(new SourceProduct(
                    id,
                    CjCodec.text(p, "nameEn", ""),
                    "",
                    CjCodec.text(p, "categoryId", ""),
                    image == null ? List.of() : List.of(URI.create(image)),
                    List.of(),
                    attrs));
        }
        boolean hasMore = (long) query.page() * query.pageSize() < reachable;
        return new CatalogPage(items, query.page(), hasMore);
    }

    @Override
    public Optional<SourceProduct> getProduct(CallContext ctx, String sourceProductId) {
        CjHttp.Session s = http.session(ctx);
        CjHttp.CjResponse r = s.get("productQuery", "product/query", CjHttp.query("pid", sourceProductId), 10, false);
        if (!r.ok() && isNotFound(r)) {
            return Optional.empty();
        }
        JsonNode d = s.require(r, "productQuery", false);
        if (d == null || d.isNull() || CjCodec.text(d, "pid") == null) {
            return Optional.empty();
        }
        CjCodec.requireUsd(d);
        List<JsonNode> variants = CjCodec.list(d.get("variants"));
        if (variants.isEmpty()) {
            JsonNode vd = s.require(
                    s.get("variantQuery", "product/variant/query", CjHttp.query("pid", sourceProductId), 10, false),
                    "variantQuery",
                    false);
            variants = CjCodec.list(vd);
        }
        String pid = CjCodec.text(d, "pid");
        String hs = CjCodec.text(d, "entryCode");
        List<SourceVariant> out = new ArrayList<>();
        for (JsonNode v : variants) {
            String vid = CjCodec.text(v, "vid");
            Money cost = CjCodec.usd(v, "variantSellPrice");
            if (vid == null || cost == null) {
                continue;
            }
            Map<String, String> attrs = new LinkedHashMap<>();
            String dims = dims(v);
            putIf(attrs, CjCodec.DIMS_MM, dims);
            if (hs != null) {
                attrs.put(CjCodec.HS_CODE, hs.length() > 16 ? hs.substring(0, 16) : hs);
            }
            putIf(attrs, "variantKey", CjCodec.text(v, "variantKey"));
            Map<String, String> options = new LinkedHashMap<>();
            putIf(options, "variant", CjCodec.text(v, "variantKey"));
            BigDecimal weight = CjCodec.decimal(v, "variantWeight");
            out.add(new SourceVariant(
                    vid,
                    pid,
                    CjCodec.text(v, "variantSku", ""),
                    options,
                    cost,
                    weight == null
                            ? 0
                            : weight.setScale(0, RoundingMode.HALF_UP).intValue(),
                    attrs));
        }
        List<URI> images = images(d.get("productImageSet"));
        Map<String, String> attrs = new LinkedHashMap<>();
        putIf(attrs, "sku", CjCodec.text(d, "productSku"));
        if (hs != null) {
            attrs.put(CjCodec.HS_CODE, hs);
        }
        JsonNode pro = d.get("productProEnSet");
        if (pro != null && !pro.isNull()) {
            List<String> names = new ArrayList<>();
            CjCodec.list(pro).forEach(x -> names.add(x.isValueNode() ? x.asString() : x.toString()));
            attrs.put("productProEnSet", String.join(",", names));
        }
        if (!images.isEmpty()) {
            attrs.put(
                    "imageUrls",
                    String.join(",", images.stream().map(URI::toString).toList()));
        }
        return Optional.of(new SourceProduct(
                pid,
                CjCodec.text(d, "productNameEn", ""),
                CjCodec.text(d, "description", ""),
                CjCodec.text(d, "categoryId", ""),
                images,
                out,
                attrs));
    }

    private static boolean isNotFound(CjHttp.CjResponse r) {
        return r.http() == 404 || r.code() == 1600300 || r.code() == 1601003 || r.code() == 1605000;
    }

    /** 长x宽x高（毫米，整数）；任一缺失为 null。 */
    static String dims(JsonNode v) {
        BigDecimal l = CjCodec.decimal(v, "variantLength");
        BigDecimal w = CjCodec.decimal(v, "variantWidth");
        BigDecimal h = CjCodec.decimal(v, "variantHeight");
        if (l == null || w == null || h == null) {
            return null;
        }
        return l.setScale(0, RoundingMode.HALF_UP).toPlainString() + "x"
                + w.setScale(0, RoundingMode.HALF_UP).toPlainString() + "x"
                + h.setScale(0, RoundingMode.HALF_UP).toPlainString();
    }

    private static List<URI> images(JsonNode n) {
        List<URI> out = new ArrayList<>();
        if (n == null || n.isNull()) {
            return out;
        }
        JsonNode arr = n;
        if (n.isString()) {
            try {
                arr = CjCodec.parse(n.asString());
            } catch (RuntimeException e) {
                arr = null;
                out.add(URI.create(n.asString()));
            }
        }
        for (JsonNode i : CjCodec.list(arr)) {
            if (i.isValueNode() && !i.asString().isBlank()) {
                try {
                    out.add(URI.create(i.asString().trim()));
                } catch (IllegalArgumentException e) {
                    // 不是合法地址就跳过
                }
            }
        }
        return out;
    }

    private static void putIf(Map<String, String> m, String k, String v) {
        if (v != null) {
            m.put(k, v);
        }
    }
}
