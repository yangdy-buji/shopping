package com.yuanyuan.b2b.application;

import com.yuanyuan.b2b.infrastructure.ListingRepository;
import com.yuanyuan.b2b.infrastructure.PublishRequestRepository;
import com.yuanyuan.b2b.infrastructure.PublishRunRepository;
import com.yuanyuan.b2b.infrastructure.PublishRunRepository.RunRow;
import com.yuanyuan.product.api.ProductStatus;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * 站点此刻可能显示的快照里有没有封禁的产品。快照涉及的产品见 b2b_publish_run_product；没有记录的快照按“不清楚”处理，宁可多发一次。
 */
@Component
class SiteBlockGuard {

    private static final Logger log = LoggerFactory.getLogger(SiteBlockGuard.class);

    private final PublishRunRepository runs;
    private final PublishRequestRepository requests;
    private final ListingRepository listings;
    private final ListingProducts products;
    private final PublishRequests publishRequests;

    SiteBlockGuard(
            PublishRunRepository runs,
            PublishRequestRepository requests,
            ListingRepository listings,
            ListingProducts products,
            PublishRequests publishRequests) {
        this.runs = runs;
        this.requests = requests;
        this.listings = listings;
        this.products = products;
        this.publishRequests = publishRequests;
    }

    /** 产品在可能显示的快照里；有快照不清楚涉及哪些产品时，被任何展示内容引用就算在。 */
    boolean onSite(long productId, boolean referenced) {
        return onSiteProducts().stream().anyMatch(set -> set.isEmpty() ? referenced : set.contains(productId));
    }

    /**
     * 切换过 latest.json 的发布以失败告终时调用，与状态变更同一事务（调用方已锁 b2b_publish_request 行）：回滚、跳过可能已经清掉了强制标记，
     * 站点上却还是旧快照。已有强制标记的不再加计数，失败退避照常。
     */
    void forceIfBlockedOnSite() {
        if (requests.lock().forced()) {
            return;
        }
        boolean unknown = false;
        Set<Long> known = new HashSet<>();
        for (List<Long> set : onSiteProducts()) {
            unknown |= set.isEmpty();
            known.addAll(set);
        }
        if (anyBlocked(known) || (unknown && everPublishedMayBeBlocked())) {
            log.warn("站点上可能还有封禁的产品，强制再发一次");
            publishRequests.markForced(ProductBlockListener.REASON);
        }
    }

    boolean anyBlocked(Collection<Long> productIds) {
        return products.find(productIds).values().stream().anyMatch(r -> r.status() == ProductStatus.BLOCKED);
    }

    /** 曾发布过的展示内容引用的产品：有封禁的、查不到的，或一个引用都没有（判断不了）都算。 */
    private boolean everPublishedMayBeBlocked() {
        List<Long> ids = listings.everPublishedProductIds();
        Map<Long, ListingProducts.Ref> refs = products.find(ids);
        return ids.isEmpty()
                || refs.size() < ids.size()
                || refs.values().stream().anyMatch(r -> r.status() == ProductStatus.BLOCKED);
    }

    private List<List<Long>> onSiteProducts() {
        return runs.possiblyOnSite().stream()
                .map(RunRow::snapshotVersion)
                .distinct()
                .map(v -> v == null ? List.<Long>of() : runs.productsOfSnapshot(v))
                .toList();
    }
}
