package com.yuanyuan;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.CursorPage;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.model.DeliveryBy;
import com.yuanyuan.common.model.FulfillmentType;
import com.yuanyuan.inventory.api.StockApi;
import com.yuanyuan.product.api.BillingMode;
import com.yuanyuan.product.api.ItemCondition;
import com.yuanyuan.product.api.OfferInternalApi;
import com.yuanyuan.product.api.OfferStatus;
import com.yuanyuan.product.api.PriceQueryApi;
import com.yuanyuan.product.api.ProductBuyerApi;
import com.yuanyuan.product.api.ProductStatus;
import com.yuanyuan.product.api.ProductType;
import com.yuanyuan.product.api.ReturnPolicy;
import com.yuanyuan.product.api.SaleMode;
import com.yuanyuan.product.api.VariantAttr;
import com.yuanyuan.product.api.VariantOption;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import org.springframework.context.ApplicationContext;

/**
 * 交易集成测试用的商品与库存替身：商品快照、有效价、商品卡片为内存数据（价格可随时改，验证价格变化提示）；
 * 库存默认委托真实的单仓实现（stockOrderService），multiWarehouse = true 时按 offer 模拟两个发货仓（多仓拆单，切片 1 尚未实现）。
 */
final class TradeTestCatalog {

    private TradeTestCatalog() {}

    record Item(long offerId, long productId, long familyId, String title, String price, String color) {}

    static final class Catalog implements OfferInternalApi, PriceQueryApi, ProductBuyerApi {
        final Map<Long, Item> items = new ConcurrentHashMap<>();
        final Map<Long, Money> prices = new ConcurrentHashMap<>();
        final Map<Long, Long> versions = new ConcurrentHashMap<>();

        void put(Item i) {
            items.put(i.offerId(), i);
            setPrice(i.offerId(), i.price());
        }

        void setPrice(long offerId, String price) {
            prices.put(offerId, Money.usd(price));
            versions.merge(offerId, 1L, Long::sum);
        }

        OfferSnapshotView snapshot(Item i) {
            return new OfferSnapshotView(
                    i.offerId(),
                    i.productId(),
                    i.familyId(),
                    100L,
                    1L,
                    1L,
                    "SKU-" + i.offerId(),
                    i.title(),
                    null,
                    "https://img.test/" + i.offerId() + ".jpg",
                    List.of(new VariantAttr(1L, i.offerId(), i.color())),
                    ProductType.GOODS,
                    "0001",
                    ItemCondition.NEW,
                    SaleMode.IN_STOCK,
                    BillingMode.ONE_TIME,
                    FulfillmentType.PHYSICAL,
                    Map.of(),
                    List.of(DeliveryBy.PLATFORM),
                    "P0000000",
                    null,
                    new BigDecimal("2.5"),
                    1,
                    new ReturnPolicy(true, 30, false, "RP-1"),
                    null,
                    false,
                    null,
                    List.of(),
                    null,
                    null,
                    Map.of(),
                    List.of(),
                    0L,
                    Map.of(),
                    OfferStatus.ON_SHELF,
                    ProductStatus.ACTIVE,
                    1,
                    1,
                    Instant.parse("2026-10-01T00:00:00Z"),
                    false);
        }

        @Override
        public List<OfferSnapshotView> batchGetOfferSnapshot(List<Long> offerIds) {
            return offerIds.stream()
                    .filter(items::containsKey)
                    .map(id -> snapshot(items.get(id)))
                    .toList();
        }

        @Override
        public List<OfferSnapshotView> listOnShelfOffersByProduct(long productId) {
            return items.values().stream()
                    .filter(i -> i.productId() == productId)
                    .map(this::snapshot)
                    .toList();
        }

        @Override
        public ProductIndexView getProductForIndex(long productId) {
            throw new BizException(CommonError.COMMON_NOT_FOUND);
        }

        @Override
        public List<ProductIndexView> getProductsForIndex(List<Long> productIds) {
            return List.of();
        }

        @Override
        public CursorPage<Long> listIndexableProductIds(Long afterId, int size) {
            return new CursorPage<>(List.of(), null);
        }

        @Override
        public List<Long> searchFallbackProductIds(String keyword, java.util.Collection<Long> categoryIds, int limit) {
            return List.of();
        }

        @Override
        public List<EffectivePriceView> getEffectivePrices(EffectivePriceQuery query) {
            List<EffectivePriceView> out = new ArrayList<>();
            for (OfferQty q : query.items()) {
                Item i = items.get(q.offerId());
                Money p = prices.get(q.offerId());
                if (i != null && p != null) {
                    out.add(new EffectivePriceView(
                            i.offerId(),
                            i.productId(),
                            p,
                            p,
                            "LIST",
                            versions.get(q.offerId()),
                            null,
                            "NONE",
                            null,
                            null));
                }
            }
            return out;
        }

        @Override
        public Map<Long, ProductPriceSummaryView> getProductPriceSummaries(List<Long> productIds) {
            return Map.of();
        }

        @Override
        public Map<Long, Boolean> hasEffectivePrice(List<Long> offerIds, Instant at) {
            Map<Long, Boolean> m = new ConcurrentHashMap<>();
            offerIds.forEach(id -> m.put(id, prices.containsKey(id)));
            return m;
        }

        @Override
        public ProductDetailView getProductDetail(long productId) {
            List<VariantOption> siblings = items.values().stream()
                    .filter(i -> i.familyId() == familyOf(productId))
                    .map(i -> new VariantOption(i.productId(), i.title(), List.of(), "p", ProductStatus.ACTIVE, true))
                    .toList();
            return new ProductDetailView(
                    productId,
                    familyOf(productId),
                    100L,
                    "t",
                    List.of(),
                    null,
                    null,
                    "Acme",
                    null,
                    null,
                    ProductType.GOODS,
                    List.of(),
                    List.of(),
                    List.of(),
                    siblings,
                    null,
                    null,
                    List.of(),
                    List.of(),
                    null,
                    "p",
                    "f",
                    "/p/f",
                    "/p/f",
                    ProductStatus.ACTIVE,
                    List.of());
        }

        private long familyOf(long productId) {
            return items.values().stream()
                    .filter(i -> i.productId() == productId)
                    .map(Item::familyId)
                    .findFirst()
                    .orElse(0L);
        }

        @Override
        public FamilyDetailView getFamilyDetail(long familyId, Long productId, java.util.Set<String> viewerTags) {
            throw new BizException(CommonError.COMMON_NOT_FOUND);
        }

        @Override
        public List<FrontendCategoryNode> getFrontendCategoryTree() {
            return List.of();
        }

        @Override
        public java.util.Set<Long> hiddenProducts(
                java.util.Collection<Long> productIds, java.util.Set<String> viewerTags) {
            return java.util.Set.of();
        }

        @Override
        public List<ProductCardView> batchGetCards(List<Long> productIds) {
            return productIds.stream()
                    .map(id -> new ProductCardView(
                            id, familyOf(id), "card", null, "Acme", "/p", ProductStatus.ACTIVE, true, null, false))
                    .toList();
        }
    }

    /** 库存替身：默认委托真实单仓实现；multiWarehouse 时第二个仓（NJ）承接 secondWarehouseOffers 中的 offer。 */
    static final class SwitchableStock implements StockApi {
        private final ApplicationContext context;
        volatile boolean multiWarehouse;
        /** 多仓模式下预占时全部分到 NJ（与预演不一致，验证提交时重拆按价格变化处理）。 */
        volatile boolean lockInSecondWarehouse;

        final java.util.Set<Long> secondWarehouseOffers = ConcurrentHashMap.newKeySet();
        final List<String> deducted = new CopyOnWriteArrayList<>();
        final List<String> unlocked = new CopyOnWriteArrayList<>();
        final Map<String, List<AllocationView>> locks = new ConcurrentHashMap<>();
        static final WarehouseBrief OAK =
                new WarehouseBrief(1L, "OAK1", "94621", "CA", "America/Los_Angeles", LocalTime.of(14, 0), 1);
        static final WarehouseBrief NJ =
                new WarehouseBrief(2L, "EWR1", "07114", "NJ", "America/New_York", LocalTime.of(14, 0), 1);

        SwitchableStock(ApplicationContext context) {
            this.context = context;
        }

        private StockApi real() {
            return (StockApi) context.getBean("stockOrderService");
        }

        private WarehouseBrief of(long offerId) {
            return secondWarehouseOffers.contains(offerId) ? NJ : OAK;
        }

        @Override
        public SourceAndLockResult sourceAndLock(SourceAndLockCommand cmd) {
            if (!multiWarehouse) {
                return real().sourceAndLock(cmd);
            }
            List<AllocationView> a = cmd.lines().stream()
                    .map(l -> new AllocationView(
                            l.orderNo(),
                            l.itemId(),
                            l.itemType(),
                            l.offerId(),
                            l.quantity(),
                            lockInSecondWarehouse ? NJ : of(l.offerId()),
                            "LOCKED"))
                    .toList();
            locks.put(cmd.parentOrderNo(), a);
            return new SourceAndLockResult(cmd.parentOrderNo(), a, true, false, false, List.of());
        }

        @Override
        public PreviewSourcingResult previewSourcing(PreviewSourcingQuery query) {
            if (!multiWarehouse) {
                return real().previewSourcing(query);
            }
            List<PreviewAllocation> a = query.lines().stream()
                    .map(l -> new PreviewAllocation(l.offerId(), of(l.offerId()).id(), true))
                    .toList();
            return new PreviewSourcingResult(a, List.of(OAK, NJ), true, true, false);
        }

        @Override
        public void evictPreview(long sellerId, java.util.Set<Long> offerIds) {
            real().evictPreview(sellerId, offerIds);
        }

        @Override
        public void unlock(UnlockCommand cmd) {
            if (locks.containsKey(cmd.parentOrderNo())) {
                unlocked.add(cmd.parentOrderNo());
                return;
            }
            real().unlock(cmd);
        }

        @Override
        public LockStatusView getLockByOrder(String parentOrderNo) {
            return real().getLockByOrder(parentOrderNo);
        }

        @Override
        public void deduct(DeductCommand cmd) {
            boolean simulated = locks.values().stream()
                    .flatMap(List::stream)
                    .anyMatch(a -> a.orderNo().equals(cmd.orderNo()));
            if (simulated) {
                deducted.add(cmd.orderNo());
                return;
            }
            real().deduct(cmd);
        }

        @Override
        public void ship(ShipCommand cmd) {
            real().ship(cmd);
        }

        @Override
        public void restore(RestoreCommand cmd) {
            real().restore(cmd);
        }

        @Override
        public List<AllocationView> deductForReship(ReshipDeductCommand cmd) {
            return real().deductForReship(cmd);
        }

        @Override
        public List<AllocationView> getAllocations(String orderNo) {
            return real().getAllocations(orderNo);
        }

        @Override
        public List<LockedByUnpaidView> lockedByUnpaid(List<Long> offerIds) {
            return real().lockedByUnpaid(offerIds);
        }

        @Override
        public java.math.BigDecimal releaseUnshipped(String bizNo, String orderNo) {
            throw new UnsupportedOperationException("测试桩未实现：releaseUnshipped");
        }

        @Override
        public StockApi.AllocationView reallocate(StockApi.ReallocateCommand cmd) {
            throw new UnsupportedOperationException("测试桩未实现：reallocate");
        }
    }
}
