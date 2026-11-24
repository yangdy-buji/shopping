package com.yuanyuan.b2b.application;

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

/** 工作台待办：已发布的展示内容里有停产产品的条数（停产不自动下架，由运营决定改内容还是下架）。 */
@Component
class B2bTodoCounts implements TodoCountApi {

    static final String RETIRED = "B2B_LISTING_PRODUCT_RETIRED";

    private final ListingRepository repo;
    private final ListingProducts products;

    B2bTodoCounts(ListingRepository repo, ListingProducts products) {
        this.repo = repo;
        this.products = products;
    }

    @Override
    public Set<String> types() {
        return Set.of(RETIRED);
    }

    @Override
    public Map<String, Long> countTodo(TodoScope scope, Long sellerId, List<String> types) {
        Map<String, Long> out = new LinkedHashMap<>();
        if (requested(types).contains(RETIRED)) {
            out.put(RETIRED, retired());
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
