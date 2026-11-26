package com.yuanyuan.b2b.application;

import com.yuanyuan.b2b.infrastructure.ListingRepository;
import com.yuanyuan.b2b.infrastructure.ListingRepository.ListingRow;
import com.yuanyuan.common.event.ConsumedEventGuard;
import com.yuanyuan.events.product.ProductChangeType;
import com.yuanyuan.events.product.ProductChanged;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.modulith.events.ApplicationModuleListener;
import org.springframework.stereotype.Component;

/**
 * 产品封禁或召回（{@code ProductChanged} BLOCKED）→ 引用它的已发布展示内容自动下架；线上快照里有它就强制发布站点（设计 22-B2B 贸易站 §4.1、§4.3）。
 * 停产（RETIRED）不下架，出工作台待办（{@link B2bTodoCounts}）。
 *
 * <p>与发布并发时不漏：事件在封禁提交之后才处理。发布与“改已发布的内容”先锁展示内容行、写好关联行，再读最新已提交的产品状态——
 * 读到 BLOCKED 就拒绝；读到的还不是 BLOCKED，说明封禁提交在后，本监听器更在其后：反查关联行时会等那个事务的未提交行，
 * 再锁展示内容行等它提交，随后看到已发布并下架。
 */
@Component
class ProductBlockListener {

    static final String CONSUMER = "b2b.product-block";
    static final String REASON = "PRODUCT_BLOCKED";

    private static final Logger log = LoggerFactory.getLogger(ProductBlockListener.class);

    private final ConsumedEventGuard guard;
    private final ListingRepository repo;
    private final ListingProducts products;
    private final SiteBlockGuard siteBlocks;
    private final PublishRequests publishRequests;
    private final RedirectService redirects;
    private final Clock clock;

    ProductBlockListener(
            ConsumedEventGuard guard,
            ListingRepository repo,
            ListingProducts products,
            SiteBlockGuard siteBlocks,
            PublishRequests publishRequests,
            RedirectService redirects,
            Clock clock) {
        this.guard = guard;
        this.repo = repo;
        this.products = products;
        this.siteBlocks = siteBlocks;
        this.publishRequests = publishRequests;
        this.redirects = redirects;
        this.clock = clock;
    }

    @ApplicationModuleListener
    void on(ProductChanged e) {
        if (e.changeType() != ProductChangeType.BLOCKED || !guard.firstTime(e.eventId(), CONSUMER)) {
            return;
        }
        LocalDateTime now = LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);
        List<Long> listingIds = products.listingIdsOf(e.productId());
        List<ListingRow> unpublishedRows = new ArrayList<>();
        for (long id : listingIds) {
            ListingRow row = repo.lock(id).orElse(null);
            if (row != null && repo.unpublish(id, row.version(), REASON, 0L, now) > 0) {
                unpublishedRows.add(row);
                log.info("产品 {} 封禁，B2B 展示内容 {} 已下架", e.productId(), id);
            }
        }
        int unpublished = unpublishedRows.size();
        // 旧商品页 301 到类目页（b2b-#42）；放在锁完全部展示内容行之后，加锁顺序 展示内容行 → 跳转表 → 发布标记
        redirects.unpublished(unpublishedRows, 0L);
        // 站点上有没有它看线上快照，不看库里的上架状态（回滚后两者不一致、关联可能改过）。不在线上的：下架了就是一次普通修改，
        // 只有草稿或早已下架的引用它则什么都不做（不能因此撤销回滚）
        if (siteBlocks.onSite(e.productId(), !listingIds.isEmpty())) {
            publishRequests.markForced(REASON);
        } else if (unpublished > 0) {
            publishRequests.markDirtyBySystem();
        }
    }
}
