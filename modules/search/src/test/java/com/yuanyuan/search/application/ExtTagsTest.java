package com.yuanyuan.search.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.yuanyuan.common.Money;
import com.yuanyuan.common.event.ConsumedEventGuard;
import com.yuanyuan.common.model.FulfillmentType;
import com.yuanyuan.events.product.EntityTagChanged;
import com.yuanyuan.inventory.api.StockQueryApi.OfferStockView;
import com.yuanyuan.product.api.PriceQueryApi.ProductPriceSummaryView;
import com.yuanyuan.search.api.SearchApi.SearchQuery;
import com.yuanyuan.search.application.SearchCatalogSource.OfferForIndex;
import com.yuanyuan.search.application.SearchCatalogSource.ProductForIndex;
import com.yuanyuan.search.domain.ItemDocument;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.transaction.PlatformTransactionManager;

/** extTags（变更 iteration-5 #480–#482）：文档取值、降级查询筛选、标签事件增量。 */
class ExtTagsTest {

    private static OfferForIndex offer(long id, boolean searchable, List<String> tags) {
        return new OfferForIndex(
                id, 1, false, searchable, false, FulfillmentType.PHYSICAL, List.of(), false, null, tags);
    }

    private static ProductForIndex product(List<OfferForIndex> offers) {
        return new ProductForIndex(
                1, 1, "ACTIVE", "GOODS", "Mug", "mug", null, null, null, null, List.of(), List.of(), List.of(), null,
                offers);
    }

    private static ProductPriceSummaryView price() {
        return new ProductPriceSummaryView(1, Money.usd(BigDecimal.TEN), null, null, 1, 1);
    }

    private static ItemDocument build(List<OfferForIndex> offers) {
        return ItemDocumentFactory.build(product(offers), price(), Map.<Long, OfferStockView>of(), CategoryTree.empty())
                .orElseThrow();
    }

    @Test
    void docTakesSortedUnionOfIndexableOffersOnly() {
        ItemDocument d = build(List.of(
                offer(1, true, List.of("plat.oversize", "plat.final_sale")),
                offer(2, true, List.of("plat.final_sale", "plat.lithium_battery")),
                offer(3, false, List.of("plat.no_search"))));
        assertThat(d.extTags()).containsExactly("plat.final_sale", "plat.lithium_battery", "plat.oversize");
    }

    @Test
    void offerWithoutTagsGivesEmpty() {
        assertThat(build(List.of(offer(1, true, null))).extTags()).isEmpty();
    }

    private static SearchQuery withTags(String... tags) {
        return new SearchQuery(null, null, null, null, null, null, false, null, null, null, 1, 24, List.of(tags));
    }

    @Test
    void degradedSearchFiltersByAllTags() {
        ItemDocument d = build(List.of(offer(1, true, List.of("plat.oversize", "plat.final_sale"))));
        assertThat(DegradedSearch.matches(d, withTags("plat.final_sale"))).isTrue();
        assertThat(DegradedSearch.matches(d, withTags("plat.final_sale", "plat.oversize")))
                .isTrue();
        assertThat(DegradedSearch.matches(d, withTags("plat.final_sale", "plat.none")))
                .isFalse();
        assertThat(DegradedSearch.matches(d, withTags())).isTrue();
    }

    @Test
    void tagLabelComesFromCode() {
        assertThat(SearchService.tagLabel("plat.final_sale")).isEqualTo("Final sale");
    }

    final ConsumedEventGuard guard = mock(ConsumedEventGuard.class);
    final ProductIndexer indexer = mock(ProductIndexer.class);
    final SearchCatalogSource source = mock(SearchCatalogSource.class);
    final SearchIndexListener listener =
            new SearchIndexListener(guard, indexer, source, mock(PlatformTransactionManager.class));

    private static EntityTagChanged event(String id, String type, String entityId, String op) {
        return new EntityTagChanged(id, type + ":" + entityId, Instant.now(), type, entityId, "plat.x", "", op, null);
    }

    @Test
    void productTagChangesReindexThatProductForEveryOp() {
        listener.on(event("e1", "PRODUCT", "5", "TAG"));
        listener.on(event("e2", "PRODUCT", "6", "UNTAG"));
        listener.on(event("e3", "PRODUCT", "7", "EXPIRE"));
        verify(indexer).reindex(5L);
        verify(indexer).reindex(6L);
        verify(indexer).reindex(7L);
    }

    @Test
    void offerTagChangeLooksUpItsProduct() {
        when(source.productIdOfOffer(9L)).thenReturn(Optional.of(90L));
        listener.on(event("e1", "OFFER", "9", "TAG"));
        verify(indexer).reindex(90L);
    }

    @Test
    void offerWithoutProductDoesNothing() {
        when(source.productIdOfOffer(9L)).thenReturn(Optional.empty());
        listener.on(event("e1", "OFFER", "9", "TAG"));
        Mockito.verifyNoInteractions(indexer);
    }

    @Test
    void orderSideTagsAreIgnored() {
        listener.on(event("e1", "ORDER", "S1", "TAG"));
        listener.on(event("e2", "PARENT_ORDER", "P1", "TAG"));
        listener.on(event("e3", "ORDER_ITEM", "11", "UNTAG"));
        Mockito.verifyNoInteractions(indexer);
        verify(guard, never()).consumed(anyString(), anyString());
        verify(guard, never()).firstTime(anyString(), anyString());
    }

    @Test
    void replayIsDeduplicated() {
        when(guard.consumed(anyString(), anyString())).thenReturn(true);
        listener.on(event("e1", "PRODUCT", "5", "TAG"));
        listener.on(event("e1", "OFFER", "9", "TAG"));
        Mockito.verifyNoInteractions(indexer);
    }

    /** 重建成功后才登记消费；重建抛异常则不登记（事件保持未完成，补投时重做），见变更 iteration-5 #818。 */
    @Test
    void consumptionIsRecordedOnlyAfterTheIndexWriteSucceeds() {
        listener.on(event("e1", "PRODUCT", "5", "TAG"));
        org.mockito.InOrder order = Mockito.inOrder(indexer, guard);
        order.verify(indexer).reindex(5L);
        order.verify(guard).firstTime("e1", SearchIndexListener.CONSUMER);

        Mockito.doThrow(new IllegalStateException("index down")).when(indexer).reindex(6L);
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> listener.on(event("e2", "PRODUCT", "6", "TAG")))
                .isInstanceOf(IllegalStateException.class);
        verify(guard, never()).firstTime("e2", SearchIndexListener.CONSUMER);
    }
}
