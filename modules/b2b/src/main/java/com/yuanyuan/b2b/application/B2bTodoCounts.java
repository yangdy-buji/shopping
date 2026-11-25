package com.yuanyuan.b2b.application;

import com.yuanyuan.b2b.api.B2bViewer;
import com.yuanyuan.b2b.api.OpportunityAdminApi;
import com.yuanyuan.b2b.infrastructure.ListingRepository;
import com.yuanyuan.b2b.infrastructure.ListingRepository.ProductRel;
import com.yuanyuan.common.todo.TodoCountApi;
import com.yuanyuan.common.todo.TodoScope;
import com.yuanyuan.product.api.ProductStatus;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.stereotype.Component;

/**
 * 工作台待办：已发布的展示内容里有停产产品的条数（停产不自动下架，由运营决定改内容还是下架）；新商机、到期跟进、供应商 / 其他来询。
 * 这里是全局数（TodoCountApi 没有查看人）；工作台对非主管按可见范围另取 {@code OpportunityAdminApi.todoCounts}。
 */
@Component
class B2bTodoCounts implements TodoCountApi {

    static final String RETIRED = "B2B_LISTING_PRODUCT_RETIRED";

    static final String OPPORTUNITY_NEW = "B2B_OPPORTUNITY_NEW";
    static final String FOLLOW_DUE = "B2B_FOLLOW_DUE";
    static final String OTHER_INQUIRY = "B2B_OTHER_INQUIRY";

    private final ListingRepository repo;
    private final ListingProducts products;
    private final OpportunityAdminApi opportunities;

    B2bTodoCounts(ListingRepository repo, ListingProducts products, OpportunityAdminApi opportunities) {
        this.repo = repo;
        this.products = products;
        this.opportunities = opportunities;
    }

    @Override
    public Set<String> types() {
        return Set.of(RETIRED, OPPORTUNITY_NEW, FOLLOW_DUE, OTHER_INQUIRY);
    }

    @Override
    public Map<String, Long> countTodo(TodoScope scope, Long sellerId, List<String> types) {
        Map<String, Long> out = new LinkedHashMap<>();
        if (requested(types).contains(RETIRED)) {
            out.put(RETIRED, retired());
        }
        Set<String> wanted = requested(types);
        if (wanted.contains(OPPORTUNITY_NEW) || wanted.contains(FOLLOW_DUE) || wanted.contains(OTHER_INQUIRY)) {
            opportunities.todoCounts(new B2bViewer(0L, true)).forEach((k, v) -> {
                if (wanted.contains(k)) {
                    out.put(k, v);
                }
            });
        }
        return out;
    }

    private long retired() {
        List<ProductRel> rels = repo.publishedProductRels();
        Map<Long, ListingProducts.Ref> refs =
                products.find(rels.stream().map(ProductRel::productId).toList());
        return rels.stream()
                .filter(r -> refs.containsKey(r.productId())
                        && refs.get(r.productId()).status() == ProductStatus.RETIRED)
                .map(ProductRel::listingId)
                .distinct()
                .count();
    }
}
