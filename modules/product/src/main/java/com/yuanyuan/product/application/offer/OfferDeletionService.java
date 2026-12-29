package com.yuanyuan.product.application.offer;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.yuanyuan.common.BizException;
import com.yuanyuan.events.product.OfferChangeType;
import com.yuanyuan.product.api.BatchResult;
import com.yuanyuan.product.api.OfferStatus;
import com.yuanyuan.product.api.ProductError;
import com.yuanyuan.product.api.ProductStatus;
import com.yuanyuan.product.api.SubmissionStatus;
import com.yuanyuan.product.application.ProductSupport;
import com.yuanyuan.product.application.catalog.ProductLibraryService;
import com.yuanyuan.product.infrastructure.catalog.ProductMapper;
import com.yuanyuan.product.infrastructure.catalog.ProductRow;
import com.yuanyuan.product.infrastructure.catalog.ProductSubmissionMapper;
import com.yuanyuan.product.infrastructure.catalog.ProductSubmissionRow;
import com.yuanyuan.product.infrastructure.offer.OfferMapper;
import com.yuanyuan.product.infrastructure.offer.OfferRow;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.type.TypeReference;

/**
 * 后台删除商品（变更 iteration-5 #1054）。逻辑删除：后台列表、匹配、发品与买家端都不再出现，货号、条码可以重新使用；
 * 行保留，历史订单、售后、评价与在途履约仍按 id 读到原数据。能不能删只在 {@link #refusal} 判定。
 */
@Service
public class OfferDeletionService {

    private static final TypeReference<Map<String, String>> TAGS = new TypeReference<>() {};

    private static final long SELF_SELLER_ID = 1L;

    private final OfferMapper offers;
    private final ProductMapper products;
    private final ProductSubmissionMapper submissions;
    private final OfferShelfService shelf;
    private final ProductLibraryService library;
    private final ProductSupport support;

    OfferDeletionService(
            OfferMapper offers,
            ProductMapper products,
            ProductSubmissionMapper submissions,
            OfferShelfService shelf,
            ProductLibraryService library,
            ProductSupport support) {
        this.offers = offers;
        this.products = products;
        this.submissions = submissions;
        this.shelf = shelf;
        this.library = library;
        this.support = support;
    }

    /** 逐个删除 offer；自营删除时，产品没有其他 offer 且不供 B2B 站点使用的，产品（与空款）一并删除。 */
    @Transactional
    public BatchResult deleteOffers(long sellerId, List<Long> offerIds, long operatorId) {
        OfferShelfService.requireBatchSize(offerIds);
        List<Long> ok = new ArrayList<>();
        Map<Long, String> failed = new LinkedHashMap<>();
        Set<Long> touchedProducts = new LinkedHashSet<>();
        Map<Long, OfferRow> rows = shelf.mine(sellerId, offerIds);
        for (Long id : new LinkedHashSet<>(offerIds)) {
            OfferRow o = rows.get(id);
            ProductError refused = o == null ? ProductError.PRODUCT_OFFER_NOT_FOUND : refusal(o);
            if (refused != null) {
                failed.put(id, refused.name());
            } else if (OfferShelfService.applied(id, failed, () -> markDeleted(o))) {
                ok.add(id);
                if (o.productId != null) {
                    touchedProducts.add(o.productId);
                }
            }
        }
        if (sellerId != SELF_SELLER_ID) {
            // 产品库是共享的：第三方商家删自己的报价，不连带删产品
            return new BatchResult(ok, failed);
        }
        for (Long productId : touchedProducts) {
            ProductRow p = products.selectById(productId);
            if (p != null
                    && !p.deleted()
                    && !ProductStatus.BLOCKED.name().equals(p.status)
                    && !usedByB2b(p)
                    && liveOffers(productId).isEmpty()) {
                library.markDeleted(p, operatorId);
            }
        }
        return new BatchResult(ok, failed);
    }

    /** 删除产品及其全部 offer；任何一个 offer 不能删时整个拒绝。 */
    @Transactional
    public void deleteProduct(long productId, long operatorId) {
        ProductRow p = library.product(productId);
        if (ProductStatus.BLOCKED.name().equals(p.status)) {
            throw new BizException(ProductError.PRODUCT_DELETE_SUSPENDED);
        }
        if (usedByB2b(p)) {
            throw new BizException(ProductError.PRODUCT_DELETE_B2B);
        }
        List<OfferRow> live = liveOffers(productId);
        for (OfferRow o : live) {
            ProductError refused = refusal(o);
            if (refused != null) {
                throw new BizException(refused);
            }
        }
        live.forEach(this::markDeleted);
        library.markDeleted(p, operatorId);
    }

    /** 不能删除的原因；可以删除返回 null。 */
    private ProductError refusal(OfferRow o) {
        if (OfferStatus.ON_SHELF.name().equals(o.status)) {
            return ProductError.PRODUCT_DELETE_ON_SHELF;
        }
        if (OfferStatus.BANNED.name().equals(o.status)) {
            return ProductError.PRODUCT_DELETE_SUSPENDED;
        }
        if (o.productId == null && o.submissionId != null) {
            // 审核通过时会回填产品并可能自动上架，先了结提交
            ProductSubmissionRow s = submissions.selectById(o.submissionId);
            if (s != null && SubmissionStatus.PENDING.name().equals(s.status)) {
                return ProductError.PRODUCT_DELETE_PENDING_REVIEW;
            }
        }
        return null;
    }

    private void markDeleted(OfferRow o) {
        shelf.update(o, w -> w.set("deleted_id", o.id).set("publish_intent", false));
        o.deletedId = o.id;
        o.publishIntent = false;
        shelf.emit(o, OfferChangeType.DELETED, Set.of());
    }

    private List<OfferRow> liveOffers(long productId) {
        return offers.selectList(
                new QueryWrapper<OfferRow>().eq("product_id", productId).eq("deleted_id", 0));
    }

    private boolean usedByB2b(ProductRow p) {
        Map<String, String> tags = p.tags == null ? null : support.read(p.tags, TAGS);
        return tags != null && tags.containsKey(ProductBuyerService.B2B_TAG);
    }
}
