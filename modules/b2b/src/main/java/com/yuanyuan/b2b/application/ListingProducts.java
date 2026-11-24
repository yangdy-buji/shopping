package com.yuanyuan.b2b.application;

import com.yuanyuan.b2b.infrastructure.ListingRepository;
import com.yuanyuan.product.api.ProductBuyerApi;
import com.yuanyuan.product.api.ProductBuyerApi.ProductCardView;
import com.yuanyuan.product.api.ProductStatus;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 展示内容关联的产品：归属款与状态（product 域 {@link ProductBuyerApi#batchGetCards}，一次查一批），以及反查引用某产品的展示内容。
 *
 * <p>发布判定要看“此刻已提交”的产品状态，不能看调用方事务的快照或 MyBatis 会话缓存，所以在独立的新事务里读（{@link #currentStatuses}）。
 */
@Component
class ListingProducts {

    private static final int BATCH = 200;

    private final ProductBuyerApi products;
    private final ListingRepository repo;
    private final TransactionTemplate fresh;

    ListingProducts(ProductBuyerApi products, ListingRepository repo, PlatformTransactionManager txManager) {
        this.products = products;
        this.repo = repo;
        this.fresh = new TransactionTemplate(txManager);
        this.fresh.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        // 反查用共享锁定读，READ COMMITTED 下不加间隙锁
        this.fresh.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
    }

    record Ref(long familyId, ProductStatus status) {}

    /** 产品 → 归属款与状态；不存在的不在结果里。在调用方事务里读（看得到本事务刚建的产品）。 */
    Map<Long, Ref> find(Collection<Long> productIds) {
        Map<Long, Ref> out = new LinkedHashMap<>();
        List<Long> all = productIds.stream().distinct().toList();
        for (int i = 0; i < all.size(); i += BATCH) {
            for (ProductCardView c : products.batchGetCards(all.subList(i, Math.min(i + BATCH, all.size())))) {
                out.put(c.productId(), new Ref(c.familyId(), c.status()));
            }
        }
        return out;
    }

    /** 最新已提交的状态，逐个对应 productIds；产品库里查不到的为 null。调用方须已锁住展示内容行、并已写好关联行（封禁联动不漏的前提，见 {@link ProductBlockListener}）。 */
    List<ProductStatus> currentStatuses(Collection<Long> productIds) {
        if (productIds.isEmpty()) {
            return List.of();
        }
        Map<Long, Ref> refs = fresh.execute(s -> find(productIds));
        List<ProductStatus> out = new ArrayList<>();
        for (Long id : productIds) {
            out.add(refs.containsKey(id) ? refs.get(id).status() : null);
        }
        return out;
    }

    /** 引用该产品的展示内容 id（升序）；等未提交的关联行提交后再返回。 */
    List<Long> listingIdsOf(long productId) {
        return fresh.execute(s -> repo.listingIdsOfProductLocking(productId));
    }
}
