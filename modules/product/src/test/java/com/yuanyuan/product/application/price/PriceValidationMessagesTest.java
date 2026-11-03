package com.yuanyuan.product.application.price;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.Money;
import com.yuanyuan.product.api.ChangeSource;
import com.yuanyuan.product.api.GuardrailScope;
import com.yuanyuan.product.api.PriceAdminApi.SaveGuardrailCommand;
import com.yuanyuan.product.api.PriceSellerApi.ChangePriceCommand;
import com.yuanyuan.product.api.PriceSellerApi.PriceItem;
import com.yuanyuan.product.api.PriceType;
import com.yuanyuan.product.infrastructure.price.OfferPriceMapper;
import com.yuanyuan.product.infrastructure.price.PriceChangeLogMapper;
import com.yuanyuan.product.infrastructure.price.PriceChangeRequestMapper;
import com.yuanyuan.product.infrastructure.price.PriceDailyMapper;
import com.yuanyuan.product.infrastructure.price.PriceGuardrailMapper;
import com.yuanyuan.product.infrastructure.price.PriceStore;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.LocalDate;
import java.util.List;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.Test;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 价格子域的参数校验：错误码、资源 key 与英文文案（提示文案 I18N 第二阶段 · X 组，变更 iteration-4 #260–#264）。
 * 英文与迁移前写死的文案逐字一致。
 */
class PriceValidationMessagesTest {

    private static final String INVALID = "COMMON_INVALID_ARGUMENT";

    private final PriceAdminService admin = new PriceAdminService(
            mock(PricedOffers.class),
            mock(PriceStore.class),
            mock(PriceWriter.class),
            mock(PriceChangeRequestMapper.class),
            mock(PriceGuardrailMapper.class),
            mock(PriceGuardrails.class),
            mock(OfferPriceMapper.class),
            mock(PriceDailyMapper.class),
            Clock.systemUTC());

    private final PriceChangeService change = new PriceChangeService(
            mock(PricedOffers.class),
            mock(PriceStore.class),
            mock(PriceWriter.class),
            mock(PriceGuardrails.class),
            mock(PriceChangeRequestMapper.class),
            mock(PriceChangeLogMapper.class),
            mock(OfferPriceMapper.class),
            mock(ApplicationEventPublisher.class),
            mock(TransactionTemplate.class),
            Clock.systemUTC(),
            mock(com.yuanyuan.inventory.api.StockQueryApi.class));

    private static void expect(ThrowingCallable call, String key, String message) {
        assertThatThrownBy(call).isInstanceOfSatisfying(BizException.class, e -> {
            assertThat(e.code()).isEqualTo(INVALID);
            assertThat(e.messageKey()).isEqualTo(key);
            assertThat(e.getMessage()).isEqualTo(message);
        });
    }

    private static SaveGuardrailCommand guardrail(
            GuardrailScope scope, long scopeId, Money min, Money max, BigDecimal drop) {
        return new SaveGuardrailCommand(scope, scopeId, min, max, drop, null, null, false, 9L);
    }

    @Test
    void guardrailAndEvidence() {
        expect(
                () -> admin.saveGuardrail(guardrail(null, 0, null, null, null)),
                "COMMON_INVALID_ARGUMENT.product.scopeRequired",
                "scope is required.");
        expect(
                () -> admin.saveGuardrail(guardrail(GuardrailScope.OFFER, 0, null, null, null)),
                "COMMON_INVALID_ARGUMENT.product.scopeIdRequired",
                "scopeId is required.");
        expect(
                () -> admin.saveGuardrail(guardrail(GuardrailScope.GLOBAL, 0, null, null, new BigDecimal("101"))),
                "COMMON_INVALID_ARGUMENT.product.percentage",
                "Invalid percentage.");
        expect(
                () -> admin.saveGuardrail(guardrail(GuardrailScope.GLOBAL, 0, Money.usd("10"), Money.usd("5"), null)),
                "COMMON_INVALID_ARGUMENT.product.priceRange",
                "Invalid price range.");
        expect(
                () -> admin.getStrikeEvidence(1L, LocalDate.of(2026, 2, 1), LocalDate.of(2026, 1, 1)),
                "COMMON_INVALID_ARGUMENT.product.dateRange",
                "Invalid date range (max 366 days).");
    }

    @Test
    void changeCommand() {
        PriceItem item = new PriceItem(1L, PriceType.REGULAR, Money.usd("9.99"), null, null);
        expect(
                () -> change.changePrices(1L, new ChangePriceCommand(" ", ChangeSource.FORM, null, List.of(item), 9L)),
                "COMMON_INVALID_ARGUMENT.product.requestIdRequired",
                "requestId is required (max 64 characters).");
        expect(
                () -> change.changePrices(1L, new ChangePriceCommand("r1", ChangeSource.FORM, null, List.of(), 9L)),
                "COMMON_INVALID_ARGUMENT.product.itemsRequired",
                "items must not be empty.");
        expect(
                () -> change.previewBatch(
                        1L, new ChangePriceCommand("r1", ChangeSource.BATCH, null, List.of(item, item), 9L)),
                "COMMON_INVALID_ARGUMENT.product.duplicatePriceItem",
                "Each offer and price type may appear once.");
    }
}
