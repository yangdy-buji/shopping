package com.yuanyuan.product.application.transfer;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.PageQuery;
import com.yuanyuan.common.site.SiteIdentity;
import com.yuanyuan.product.api.AttrValue;
import com.yuanyuan.product.api.CatalogAdminApi;
import com.yuanyuan.product.api.CatalogAdminApi.AttributeView;
import com.yuanyuan.product.api.CatalogAdminApi.CategoryNode;
import com.yuanyuan.product.api.CatalogAdminApi.ProductAdminView;
import com.yuanyuan.product.api.ListingProtocolApi;
import com.yuanyuan.product.api.ListingProtocolApi.FieldDoc;
import com.yuanyuan.product.api.ListingProtocolApi.ListingCaller;
import com.yuanyuan.product.api.ListingProtocolApi.ListingSpec;
import com.yuanyuan.product.api.ListingProtocolApi.SubmissionView;
import com.yuanyuan.product.api.MediaView;
import com.yuanyuan.product.api.ProductError;
import com.yuanyuan.product.api.ProductTransferApi;
import com.yuanyuan.product.api.ProductType;
import com.yuanyuan.product.api.VariantAttr;
import java.math.BigDecimal;
import java.time.Clock;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import org.springframework.stereotype.Service;

/** 商品导出导入（C4-1c，cn-#42），见 {@link ProductTransferApi}。 */
@Service
class ProductTransferService implements ProductTransferApi {

    /** 一期自营：导入到平台自营商家。 */
    static final long SELF_SELLER_ID = 1L;

    private final CatalogAdminApi catalog;
    private final ListingProtocolApi listing;
    private final Clock clock;

    ProductTransferService(CatalogAdminApi catalog, ListingProtocolApi listing, Clock clock) {
        this.catalog = catalog;
        this.listing = listing;
        this.clock = clock;
    }

    @Override
    public TransferDocument export(long productId) {
        ProductAdminView p = catalog.getProduct(productId);
        if (p == null) {
            throw new BizException(ProductError.PRODUCT_NOT_FOUND);
        }
        if (p.type() != ProductType.GOODS) {
            throw new BizException(ProductError.PRODUCT_TRANSFER_UNSUPPORTED);
        }
        Map<Long, AttributeView> attrs = new HashMap<>();
        catalog.listAttributes().forEach(a -> attrs.put(a.attributeId(), a));
        Map<String, List<String>> attributes = new TreeMap<>();
        for (AttrValue v : p.attrs() == null ? List.<AttrValue>of() : p.attrs()) {
            AttributeView a = attrs.get(v.attrId());
            if (a == null) {
                continue;
            }
            List<String> values = values(a, v);
            if (!values.isEmpty()) {
                attributes.put(a.code(), values);
            }
        }
        Map<String, String> variantAttrs = new TreeMap<>();
        for (VariantAttr v : p.variantAttrs() == null ? List.<VariantAttr>of() : p.variantAttrs()) {
            AttributeView a = attrs.get(v.attrId());
            if (a != null && v.value() != null && !v.value().isBlank()) {
                variantAttrs.put(a.code(), v.value());
            }
        }
        String brand = p.brandId() == null
                ? null
                : catalog.listBrands().stream()
                        .filter(b -> b.brandId() == p.brandId())
                        .map(CatalogAdminApi.BrandView::name)
                        .findFirst()
                        .orElse(null);
        return new TransferDocument(
                FORMAT,
                SiteIdentity.code(),
                p.productId(),
                clock.instant(),
                categoryPath(p.categoryId()),
                brand,
                p.modelNumber(),
                p.gtin(),
                p.title(),
                p.bulletPoints() == null ? List.of() : List.copyOf(p.bulletPoints()),
                Html.toText(p.detailHtml()),
                p.inTheBox() == null ? List.of() : List.copyOf(p.inTheBox()),
                attributes,
                variantAttrs,
                p.weightLb(),
                List.of(),
                images(p));
    }

    private static List<String> values(AttributeView a, AttrValue v) {
        List<String> out = new ArrayList<>();
        if (v.valueIds() != null && !v.valueIds().isEmpty() && a.values() != null) {
            for (Long id : v.valueIds()) {
                a.values().stream().filter(x -> x.valueId() == id).findFirst().ifPresent(x -> out.add(x.value()));
            }
        }
        if (v.number() != null) {
            out.add(v.number().stripTrailingZeros().toPlainString());
        }
        if (v.text() != null && !v.text().isBlank()) {
            out.add(v.text().strip());
        }
        return out;
    }

    /** 主图在前，其余图片按顺序（去重，只取图片）。 */
    static List<TransferImage> images(ProductAdminView p) {
        Set<String> seen = new LinkedHashSet<>();
        List<TransferImage> out = new ArrayList<>();
        if (p.mainImage() != null && !p.mainImage().isBlank() && seen.add(p.mainImage())) {
            out.add(new TransferImage(p.mainImage(), "MAIN", p.title()));
        }
        for (MediaView m : p.media() == null ? List.<MediaView>of() : p.media()) {
            if ((m.mediaType() == null || "IMAGE".equals(m.mediaType())) && m.url() != null && seen.add(m.url())) {
                out.add(new TransferImage(m.url(), out.isEmpty() ? "MAIN" : "GALLERY", m.altText()));
            }
        }
        return out;
    }

    /** 类目名称路径（根 → 叶）。 */
    List<String> categoryPath(long categoryId) {
        List<String> path = new ArrayList<>();
        find(catalog.getCategoryTree(), categoryId, path);
        return path;
    }

    private static boolean find(List<CategoryNode> nodes, long id, List<String> path) {
        for (CategoryNode n : nodes == null ? List.<CategoryNode>of() : nodes) {
            path.add(n.name());
            if (n.categoryId() == id || find(n.children(), id, path)) {
                return true;
            }
            path.removeLast();
        }
        return false;
    }

    @Override
    public List<ListingProtocolApi.CategoryHit> suggestCategories(TransferDocument document) {
        require(document);
        List<String> path = document.categoryPath() == null ? List.of() : document.categoryPath();
        String query = path.isEmpty() ? document.title() : path.getLast();
        return query == null || query.isBlank() ? List.of() : listing.searchCategories(query, 5);
    }

    @Override
    public ImportResult importAsDraft(ImportCommand cmd) {
        TransferDocument d = require(cmd.document());
        ListingSpec spec = listing.getSpec(cmd.categoryId(), null);
        ListingCaller caller = new ListingCaller(
                SELF_SELLER_ID,
                ListingProtocolApi.ClientType.WORKBENCH,
                "workbench",
                Set.of(ListingProtocolApi.SCOPE_WRITE),
                cmd.operatorId(),
                null);
        String ref = externalRef(d);
        int revision = listing
                        .listSubmissions(
                                caller,
                                new ListingProtocolApi.SubmissionQuery(ref, null, null, null),
                                new PageQuery(1, 100))
                        .items()
                        .stream()
                        .mapToInt(SubmissionView::revision)
                        .max()
                        .orElse(0)
                + 1;
        List<BigDecimal> dims =
                cmd.packageDimsIn() != null && !cmd.packageDimsIn().isEmpty() ? cmd.packageDimsIn() : d.packageDimsIn();
        ListingMarkdown.Result md = ListingMarkdown.render(d, spec, ref, revision, dims);
        SubmissionView s = listing.submit(caller, md.markdown());
        return new ImportResult(ref, revision, md.markdown(), md.droppedAttributes(), s);
    }

    private static TransferDocument require(TransferDocument d) {
        if (d == null
                || !FORMAT.equals(d.format())
                || d.title() == null
                || d.title().isBlank()
                || d.sourceProductId() <= 0) {
            throw new BizException(ProductError.PRODUCT_TRANSFER_INVALID);
        }
        return d;
    }

    /** XFER-来源站-来源产品号（只留发品协议允许的字符，最长 64）。 */
    static String externalRef(TransferDocument d) {
        String site = d.sourceSite() == null ? "site" : d.sourceSite().replaceAll("[^A-Za-z0-9._-]", "-");
        String ref = "XFER-" + site + "-" + d.sourceProductId();
        return ref.length() <= 64 ? ref : ref.substring(ref.length() - 64).replaceFirst("^[^A-Za-z0-9]+", "");
    }

    /** 目标类目规格里的字段类型：attributes.code / variants[].variantAttrs.code → 类型。 */
    static Map<String, String> fieldTypes(ListingSpec spec, String prefix) {
        Map<String, String> out = new LinkedHashMap<>();
        for (FieldDoc f : spec.fields() == null ? List.<FieldDoc>of() : spec.fields()) {
            if (f.path().startsWith(prefix)) {
                out.put(f.path().substring(prefix.length()), f.type());
            }
        }
        return out;
    }
}
