package com.yuanyuan;

import com.yuanyuan.product.application.listing.ListingCatalogSource;
import com.yuanyuan.product.application.listing.ListingConverter;
import com.yuanyuan.product.domain.listing.ListingCatalog;
import com.yuanyuan.product.domain.listing.ListingCatalog.Attribute;
import com.yuanyuan.product.domain.listing.ListingCatalog.Category;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicLong;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 切片 3（发品协议）依赖的、由切片 2（类目 / offer / 产品提交）实现的模块内端口的测试替身，让 @SpringBootTest 在切片 2 合并前能启动。
 * 生产实现合并后（同类型 bean 存在）这里不再生效；确认无误后可删除本类。
 */
@Configuration(proxyBeanMethods = false)
public class PendingSliceStubsListing {

    @Bean
    @ConditionalOnMissingBean(ListingCatalogSource.class)
    InMemoryListingCatalog pendingListingCatalogSource() {
        return new InMemoryListingCatalog();
    }

    @Bean
    @ConditionalOnMissingBean(ListingConverter.class)
    RecordingListingConverter pendingListingConverter() {
        return new RecordingListingConverter();
    }

    /** 内存类目：1203 键盘（叶子，要求电池合规）、12 电脑配件（非叶子）、3001 零食（一期不售，FOOD）。 */
    public static class InMemoryListingCatalog implements ListingCatalogSource {

        public static final Category KEYBOARDS = new Category(
                1203,
                "Keyboards",
                "Electronics > Computer Accessories > Keyboards",
                true,
                true,
                null,
                Set.of("BATTERIES"),
                false,
                List.of(
                        new Attribute(
                                "color", "Color", "VARIANT", "SINGLE", null, false, List.of("Black", "White", "Blue")),
                        new Attribute(
                                "connectivity",
                                "Connectivity",
                                "NORMAL",
                                "MULTI",
                                null,
                                true,
                                List.of("Bluetooth", "USB-C", "2.4 GHz")),
                        new Attribute(
                                "switch_type",
                                "Switch Type",
                                "KEY",
                                "SINGLE",
                                null,
                                true,
                                List.of("Tactile", "Linear", "Clicky")),
                        new Attribute(
                                "layout",
                                "Layout",
                                "NORMAL",
                                "SINGLE",
                                null,
                                false,
                                List.of("Full-size", "TKL", "60%"))));
        static final Category ACCESSORIES = new Category(
                12,
                "Computer Accessories",
                "Electronics > Computer Accessories",
                false,
                true,
                null,
                Set.of(),
                false,
                List.of());
        static final Category SNACKS =
                new Category(3001, "Snacks", "Grocery > Snacks", true, true, "FOOD", Set.of(), true, List.of());

        final Map<Long, Category> categories = new HashMap<>(Map.of(1203L, KEYBOARDS, 12L, ACCESSORIES, 3001L, SNACKS));

        @Override
        public Optional<Category> findCategory(long categoryId) {
            return Optional.ofNullable(categories.get(categoryId));
        }

        @Override
        public List<Category> searchLeafCategories(String query, int limit) {
            String q = query == null ? "" : query.toLowerCase(Locale.ROOT);
            return categories.values().stream()
                    .filter(c -> c.leaf() && c.enabled())
                    .filter(c ->
                            q.isEmpty() || c.path().toLowerCase(Locale.ROOT).contains(q))
                    .limit(limit)
                    .toList();
        }

        @Override
        public Optional<ListingCatalog.Brand> findBrand(String name) {
            return "acme".equalsIgnoreCase(name == null ? "" : name.trim())
                    ? Optional.of(new ListingCatalog.Brand(7, "Acme"))
                    : Optional.empty();
        }

        @Override
        public Optional<ListingCatalog.GtinMapping> findProductByGtin(String gtin14) {
            return Optional.empty();
        }

        @Override
        public Optional<ListingCatalog.SkuOwner> findOfferBySellerSku(long sellerId, String sellerSku) {
            return Optional.empty();
        }

        @Override
        public boolean warrantyTermsUsable(long sellerId, long warrantyTermsId) {
            return false;
        }

        @Override
        public Map<Long, String> offerStatuses(Collection<Long> offerIds) {
            Map<Long, String> m = new HashMap<>();
            offerIds.forEach(id -> m.put(id, "DRAFT"));
            return m;
        }
    }

    /** 记录转换请求；每个变体生成一个 DRAFT offer（NEW_PRODUCT）和一个产品提交。 */
    public static class RecordingListingConverter implements ListingConverter {

        public final List<ConversionRequest> requests = new CopyOnWriteArrayList<>();
        public final List<String> withdrawn = new CopyOnWriteArrayList<>();
        public final List<String> rejected = new CopyOnWriteArrayList<>();
        private final AtomicLong ids = new AtomicLong(900_000);

        @Override
        public ConversionResult convert(ConversionRequest request) {
            requests.add(request);
            List<OfferLink> links = new ArrayList<>();
            request.document()
                    .variants()
                    .forEach(v -> links.add(
                            new OfferLink(v.sellerSku(), ids.incrementAndGet(), null, MatchResult.NEW_PRODUCT, null)));
            return new ConversionResult(ids.incrementAndGet(), links, false);
        }

        @Override
        public void withdraw(long sellerId, String submissionNo, Long productSubmissionId) {
            withdrawn.add(submissionNo);
        }

        @Override
        public void reject(
                long sellerId, String submissionNo, Long productSubmissionId, long reviewerId, String reviewNote) {
            rejected.add(submissionNo);
        }
    }
}
