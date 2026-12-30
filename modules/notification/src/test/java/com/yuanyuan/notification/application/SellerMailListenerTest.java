package com.yuanyuan.notification.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.yuanyuan.events.product.ProductSubmissionReviewed;
import com.yuanyuan.merchant.api.MerchantApi;
import com.yuanyuan.merchant.api.SellerAccountApi;
import com.yuanyuan.merchant.api.SellerAccountApi.StaffView;
import com.yuanyuan.merchant.api.SellerRole;
import com.yuanyuan.notification.api.NotificationSendApi;
import com.yuanyuan.notification.api.NotificationSendApi.SendNowCommand;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

/** 商品审核结果发给在用的店长（iteration-5 #1074）。 */
class SellerMailListenerTest {

    final SellerAccountApi accounts = mock(SellerAccountApi.class);
    final NotificationSendApi sender = mock(NotificationSendApi.class);
    final SellerMailListener listener = new SellerMailListener(accounts, sender, "https://seller.test");

    private static ProductSubmissionReviewed reviewed(long sellerId, boolean approved, Long taskId) {
        return new ProductSubmissionReviewed("e1", "5", Instant.now(), 5L, sellerId, approved, 11L, taskId, null);
    }

    private static StaffView staff(long id, SellerRole role, String status) {
        StaffView v = mock(StaffView.class);
        when(v.staffId()).thenReturn(id);
        when(v.role()).thenReturn(role);
        when(v.status()).thenReturn(status);
        when(v.email()).thenReturn(id + "@seller.test");
        return v;
    }

    @Test
    void activeOwnersLearnTheResult() {
        List<StaffView> all = List.of(
                staff(1, SellerRole.OWNER, "ACTIVE"),
                staff(2, SellerRole.OWNER, "DISABLED"),
                staff(3, SellerRole.SERVICE, "ACTIVE"));
        when(accounts.listStaff(9L)).thenReturn(all);
        listener.on(reviewed(9L, true, null));
        ArgumentCaptor<SendNowCommand> c = ArgumentCaptor.forClass(SendNowCommand.class);
        verify(sender).sendForEvent(c.capture(), any());
        assertThat(c.getValue().templateCode()).isEqualTo("SELLER_PRODUCT_REVIEWED");
        assertThat(c.getValue().variables())
                .containsEntry("resultText", "approved")
                .containsEntry("loginUrl", "https://seller.test/products/submissions");
    }

    @Test
    void ownAndListingToolSubmissionsAreNotForSellers() {
        listener.on(reviewed(MerchantApi.SELF_SELLER_ID, true, null));
        listener.on(reviewed(9L, false, 7L));
        verifyNoInteractions(accounts, sender);
    }
}
