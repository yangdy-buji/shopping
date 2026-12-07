package com.yuanyuan.product.application.offer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.events.product.OfferChangeType;
import com.yuanyuan.fulfillment.api.SellerFulfillmentApi;
import com.yuanyuan.inventory.api.StockQueryApi;
import com.yuanyuan.product.api.BatchResult;
import com.yuanyuan.product.api.OfferStatus;
import com.yuanyuan.product.api.PriceQueryApi;
import com.yuanyuan.product.api.ProductError;
import com.yuanyuan.product.application.ProductSupport;
import com.yuanyuan.product.infrastructure.catalog.ProductMapper;
import com.yuanyuan.product.infrastructure.catalog.ProductSubmissionMapper;
import com.yuanyuan.product.infrastructure.offer.OfferMapper;
import com.yuanyuan.product.infrastructure.offer.OfferRow;
import java.time.LocalDateTime;
import java.util.List;
import java.util.stream.LongStream;
import org.junit.jupiter.api.Test;

/** 批量封禁 / 解封：一个 offer 版本冲突只记入 failed，不回滚整批；一次数量有上限（全局 review H9）。 */
class OfferShelfBatchTest {

    final OfferMapper offers = mock(OfferMapper.class);
    final ProductSupport support = mock(ProductSupport.class);
    final OfferShelfService service = new OfferShelfService(
            offers,
            mock(ProductMapper.class),
            mock(ProductSubmissionMapper.class),
            mock(PriceQueryApi.class),
            mock(StockQueryApi.class),
            mock(SellerFulfillmentApi.class),
            support,
            null);

    static OfferRow offer(long id, OfferStatus status) {
        OfferRow o = new OfferRow();
        o.id = id;
        o.status = status.name();
        o.version = 3;
        o.sellerId = 1L;
        o.productId = 10L + id;
        return o;
    }

    @Test
    void aVersionConflictFailsOnlyThatOffer() {
        when(support.now()).thenReturn(LocalDateTime.of(2026, 12, 7, 0, 0));
        when(offers.selectById(1L)).thenReturn(offer(1, OfferStatus.ON_SHELF));
        when(offers.selectById(2L)).thenReturn(offer(2, OfferStatus.ON_SHELF));
        when(offers.selectById(3L)).thenReturn(offer(3, OfferStatus.ON_SHELF));
        // 第二个 offer 的条件更新影响 0 行（被并发改过）
        when(offers.update(isNull(), any())).thenReturn(1, 0, 1);

        BatchResult r = service.ban(List.of(1L, 2L, 3L), "counterfeit");

        assertThat(r.succeeded()).containsExactly(1L, 3L);
        assertThat(r.failed()).containsOnlyKeys(2L).containsValue(ProductError.PRODUCT_VERSION_CONFLICT.name());
        // 冲突的那个不发事件
        verify(support, times(2))
                .offerChanged(
                        anyLong(),
                        any(),
                        anyLong(),
                        eq(OfferChangeType.BANNED),
                        any(),
                        any(),
                        anyBoolean(),
                        any(),
                        anyInt());
    }

    @Test
    void batchesAboveTheLimitAreRejected() {
        List<Long> ids = LongStream.rangeClosed(1, OfferShelfService.MAX_BATCH + 1L)
                .boxed()
                .toList();
        assertThatThrownBy(() -> service.unban(ids))
                .isInstanceOf(BizException.class)
                .extracting(e -> ((BizException) e).code())
                .isEqualTo(CommonError.COMMON_INVALID_ARGUMENT.name());
    }
}
