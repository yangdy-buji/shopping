package com.yuanyuan.b2b.application;

import com.yuanyuan.b2b.infrastructure.CategoryRepository;
import com.yuanyuan.b2b.infrastructure.KbRepository;
import com.yuanyuan.b2b.infrastructure.ListingRepository;
import com.yuanyuan.b2b.infrastructure.ListingRepository.ListingRow;
import com.yuanyuan.b2b.infrastructure.ListingRepository.ProductRel;
import com.yuanyuan.b2b.infrastructure.PublishRequestRepository;
import com.yuanyuan.b2b.infrastructure.PublishRequestRepository.RequestRow;
import com.yuanyuan.b2b.infrastructure.RedirectRepository;
import com.yuanyuan.product.api.ProductStatus;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

/**
 * 在一个 REPEATABLE READ 只读事务里读完快照要的全部数据，期间的修改不会混进来。变更计数最先读（建立快照的就是它），
 * 内容写操作在同一事务里加计数，所以“计数没变”等价于“没有读漏的修改”。产品状态也在同一快照里读；
 * 之后才封禁的由封禁监听下架并再次标记待发布。
 */
@Component
class SnapshotReader {

    private final PublishRequestRepository requests;
    private final CategoryRepository categories;
    private final ListingRepository listings;
    private final KbRepository kb;
    private final RedirectRepository redirects;
    private final ListingProducts products;

    SnapshotReader(
            PublishRequestRepository requests,
            CategoryRepository categories,
            ListingRepository listings,
            KbRepository kb,
            RedirectRepository redirects,
            ListingProducts products) {
        this.requests = requests;
        this.categories = categories;
        this.listings = listings;
        this.kb = kb;
        this.redirects = redirects;
        this.products = products;
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public SnapshotSource read() {
        RequestRow request = requests.get();
        List<ListingRow> published = listings.published();
        List<Long> ids = published.stream().map(ListingRow::id).toList();
        List<ProductRel> rels = listings.productRels(ids);
        Map<Long, ProductStatus> statuses = new HashMap<>();
        products.find(rels.stream().map(ProductRel::productId).toList())
                .forEach((id, ref) -> statuses.put(id, ref.status()));
        return new SnapshotSource(
                request.generation(),
                request.forced(),
                categories.list(),
                published,
                rels,
                statuses,
                listings.media(ids),
                kb.published(),
                redirects.list());
    }
}
