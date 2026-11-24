package com.yuanyuan.b2b.application;

import com.yuanyuan.b2b.infrastructure.ListingRepository;
import com.yuanyuan.b2b.infrastructure.ListingRepository.ListingRow;
import com.yuanyuan.b2b.infrastructure.PublishRunRepository;
import com.yuanyuan.common.event.ConsumedEventGuard;
import com.yuanyuan.events.product.ProductChangeType;
import com.yuanyuan.events.product.ProductChanged;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.modulith.events.ApplicationModuleListener;
import org.springframework.stereotype.Component;

/**
 * 产品封禁或召回（{@code ProductChanged} BLOCKED）→ 引用它的已发布展示内容自动下架并强制发布站点（设计 22-B2B 贸易站 §4.1、§4.3）。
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
    private final PublishRunRepository runs;
    private final PublishRequests publishRequests;
    private final Clock clock;

    ProductBlockListener(
            ConsumedEventGuard guard,
            ListingRepository repo,
            ListingProducts products,
            PublishRunRepository runs,
            PublishRequests publishRequests,
            Clock clock) {
        this.guard = guard;
        this.repo = repo;
        this.products = products;
        this.runs = runs;
        this.publishRequests = publishRequests;
        this.clock = clock;
    }

    @ApplicationModuleListener
    void on(ProductChanged e) {
        if (e.changeType() != ProductChangeType.BLOCKED || !guard.firstTime(e.eventId(), CONSUMER)) {
            return;
        }
        LocalDateTime now = LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);
        List<Long> listingIds = products.listingIdsOf(e.productId());
        for (long id : listingIds) {
            ListingRow row = repo.lock(id).orElse(null);
            if (row != null && repo.unpublish(id, row.version(), REASON, 0L, now) > 0) {
                log.info("产品 {} 封禁，B2B 展示内容 {} 已下架", e.productId(), id);
            }
        }
        // 站点上有没有它不能只看库里的上架状态（回滚后两者不一致、关联可能改过）：有展示内容引用，或在线上快照的产品里，都强制发布
        if (!listingIds.isEmpty() || runs.inPublishedSnapshot(e.productId())) {
            publishRequests.markForced(REASON);
        }
    }
}
