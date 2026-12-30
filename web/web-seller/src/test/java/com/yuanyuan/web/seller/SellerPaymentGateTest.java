package com.yuanyuan.web.seller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.CALLS_REAL_METHODS;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.yuanyuan.common.i18n.ShopMessages;
import com.yuanyuan.common.model.CooperationMode;
import com.yuanyuan.common.site.SiteContext;
import com.yuanyuan.inventory.api.StockManageApi;
import com.yuanyuan.inventory.api.StockQueryApi;
import com.yuanyuan.inventory.api.WarehouseAdminApi;
import com.yuanyuan.merchant.api.MerchantApi;
import com.yuanyuan.merchant.api.SellerAccountApi.StaffSession;
import com.yuanyuan.merchant.api.SellerRole;
import com.yuanyuan.payment.api.SellerPayoutApi;
import com.yuanyuan.payment.api.SellerPayoutApi.SellerPayoutAccount;
import com.yuanyuan.product.api.PriceQueryApi;
import com.yuanyuan.product.api.PriceSellerApi;
import com.yuanyuan.product.api.CatalogAdminApi;
import com.yuanyuan.product.api.OfferSellerApi;
import com.yuanyuan.product.api.OfferSellerApi.OfferEditView;
import com.yuanyuan.product.api.OfferStatus;
import com.yuanyuan.product.api.ShelfBlocker;
import com.yuanyuan.web.seller.SellerOfferController.SellerOfferIdsRequest;
import com.yuanyuan.web.seller.SellerTexts.SellerBatchFailureJson;
import com.yuanyuan.web.seller.SellerTexts.SellerOfferIssueJson;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.transaction.support.TransactionCallback;
import org.springframework.transaction.support.TransactionTemplate;

/** 中国站入驻商家没开通收款时不能上架（iteration-5 #1074）。 */
class SellerPaymentGateTest {

    final MerchantApi merchants = mock(MerchantApi.class);
    final SellerPayoutApi payouts = mock(SellerPayoutApi.class);
    final OfferSellerApi offers = mock(OfferSellerApi.class);
    final ShopMessages messages = mock(ShopMessages.class);
    final TransactionTemplate tx = mock(TransactionTemplate.class);
    final MockHttpServletRequest http = new MockHttpServletRequest();
    final SellerPaymentGate gate = new SellerPaymentGate(merchants, payouts);
    final SellerOfferController controller = new SellerOfferController(
            offers,
            mock(CatalogAdminApi.class),
            mock(SellerCategories.class),
            mock(PriceSellerApi.class),
            mock(PriceQueryApi.class),
            mock(StockQueryApi.class),
            mock(StockManageApi.class),
            mock(WarehouseAdminApi.class),
            mock(SellerOffers.class),
            gate,
            new SellerTexts(messages),
            mock(SellerAudit.class),
            tx,
            Clock.systemUTC());
    MockedStatic<SiteContext> site;

    @BeforeEach
    void setUp() {
        site = mockStatic(SiteContext.class, CALLS_REAL_METHODS);
        site.when(SiteContext::chinaSite).thenReturn(true);
        http.setAttribute(
                SellerSessions.CURRENT, new StaffSession(5L, 9L, "茶杯铺", "ACTIVE", "店长", SellerRole.OWNER, Set.of(), 0));
        when(tx.execute(any()))
                .thenAnswer(i -> i.<TransactionCallback<?>>getArgument(0).doInTransaction(null));
        when(messages.text(any(), any(), any(), any())).thenAnswer(i -> i.getArgument(2));
        mode(CooperationMode.MARKETPLACE);
        when(payouts.account(9L)).thenReturn(Optional.empty());
    }

    @AfterEach
    void tearDown() {
        site.close();
    }

    private void mode(CooperationMode m) {
        when(merchants.getSeller(9L)).thenReturn(new MerchantApi.SellerView(9L, "茶杯铺", "THIRD_PARTY", "ACTIVE", m));
    }

    private void account(String status) {
        when(payouts.account(9L))
                .thenReturn(Optional.of(
                        new SellerPayoutAccount(9L, "wechatpay-ecommerce", "1900", status, List.of(), Instant.EPOCH)));
    }

    @Test
    void onlyChinaMarketplaceSellersNeedAnActiveAccount() {
        assertThat(gate.ready(9L)).isFalse();
        account("REVIEWING");
        assertThat(gate.ready(9L)).isFalse();
        account("ACTIVE");
        assertThat(gate.ready(9L)).isTrue();
        account("DISABLED");
        mode(CooperationMode.CONSIGNMENT);
        assertThat(gate.ready(9L)).isTrue();
        mode(CooperationMode.MARKETPLACE);
        site.when(SiteContext::chinaSite).thenReturn(false);
        assertThat(gate.ready(9L)).isTrue();
    }

    @Test
    void puttingOnSaleFailsWithTheReason() {
        when(messages.find(org.mockito.ArgumentMatchers.eq("SHELF_BLOCKER.PAYMENT_NOT_READY"), any(), any()))
                .thenReturn("还没有开通微信支付收款");
        assertThat(controller
                        .onShelf(new SellerOfferIdsRequest(List.of("7")), http)
                        .failed())
                .containsExactly(new SellerBatchFailureJson("7", "还没有开通微信支付收款"));
        verify(offers, never()).onShelf(anyLong(), any());
    }

    @Test
    void theOfferPageListsPaymentSetupAmongWhatIsMissing() {
        ShelfBlocker price = new ShelfBlocker("NO_EFFECTIVE_PRICE", null, "Set a price.");
        offer(11L, OfferStatus.OFF_SHELF, List.of(price));
        assertThat(blockers()).containsExactly("NO_EFFECTIVE_PRICE", "PAYMENT_NOT_READY");
        offer(11L, OfferStatus.ON_SHELF, List.of());
        assertThat(blockers()).isEmpty();
    }

    @Test
    void beforeApprovalOnlyTheReviewIsShown() {
        offer(
                null,
                OfferStatus.DRAFT,
                List.of(
                        new ShelfBlocker("PRODUCT_PENDING_REVIEW", "productId", "Under review."),
                        new ShelfBlocker("CONFIG_INCOMPLETE", "weight", "No weight.")));
        assertThat(blockers()).containsExactly("PRODUCT_PENDING_REVIEW");
    }

    private void offer(Long productId, OfferStatus status, List<ShelfBlocker> blockers) {
        OfferEditView v = mock(OfferEditView.class);
        when(v.productId()).thenReturn(productId);
        when(v.status()).thenReturn(status);
        when(v.blockers()).thenReturn(blockers);
        when(offers.getOfferForEdit(9L, 7L)).thenReturn(v);
    }

    private List<String> blockers() {
        return controller.detail("7", http).blockers().stream()
                .map(SellerOfferIssueJson::code)
                .toList();
    }
}
