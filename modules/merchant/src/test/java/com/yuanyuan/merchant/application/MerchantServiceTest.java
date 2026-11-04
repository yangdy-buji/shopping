package com.yuanyuan.merchant.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.id.IdGenerator;
import com.yuanyuan.merchant.api.MerchantApi.SaveStoreCommand;
import com.yuanyuan.merchant.infrastructure.SellerMapper;
import com.yuanyuan.merchant.infrastructure.ShopMapper;
import com.yuanyuan.merchant.infrastructure.StoreMapper;
import com.yuanyuan.merchant.infrastructure.StoreRow;
import java.time.Clock;
import org.junit.jupiter.api.Test;

/** 卖家 / 店铺不存在：错误码、资源 key 与英文文案（提示文案 I18N 第二阶段 · X 组，变更 iteration-4 #260–#264）；门店（迭代 5 切片 5A）。 */
class MerchantServiceTest {

    private final StoreMapper stores = mock(StoreMapper.class);
    private final MerchantService service = new MerchantService(
            mock(SellerMapper.class), mock(ShopMapper.class), stores, mock(IdGenerator.class), Clock.systemUTC());

    @Test
    void notFound() {
        assertThatThrownBy(() -> service.getSeller(404L))
                .isInstanceOf(BizException.class)
                .hasMessage("Seller not found.")
                .extracting(e -> ((BizException) e).messageKey())
                .isEqualTo("COMMON_NOT_FOUND.merchant.seller");
        assertThatThrownBy(() -> service.getShop(404L))
                .isInstanceOf(BizException.class)
                .hasMessage("Shop not found.")
                .extracting(e -> ((BizException) e).messageKey())
                .isEqualTo("COMMON_NOT_FOUND.merchant.shop");
    }

    @Test
    void storeFieldsAreValidated() {
        assertThatThrownBy(() -> MerchantService.validate(new SaveStoreCommand(
                        null, 1, "A", "1 Main", "Oakland", "California", "94607", null, null, null)))
                .isInstanceOf(BizException.class)
                .extracting(e -> ((BizException) e).messageKey())
                .isEqualTo("COMMON_INVALID_ARGUMENT.merchant.storeFields");
        assertThatThrownBy(() -> MerchantService.validate(new SaveStoreCommand(
                        null, 1, "A", "1 Main", "Oakland", "CA", "94607", "Mars/Base", null, null)))
                .extracting(e -> ((BizException) e).messageKey())
                .isEqualTo("COMMON_INVALID_ARGUMENT.merchant.storeTimezone");
        assertThatThrownBy(() -> MerchantService.validate(
                        new SaveStoreCommand(null, 1, "A", "1 Main", "Oakland", "CA", "94607", null, "OPEN", null)))
                .extracting(e -> ((BizException) e).messageKey())
                .isEqualTo("COMMON_INVALID_ARGUMENT.merchant.storeStatus");
    }

    @Test
    void redemptionNeedsAnActiveStoreOfTheSeller() {
        StoreRow r = new StoreRow();
        r.id = 7L;
        r.sellerId = 1L;
        r.status = "ACTIVE";
        when(stores.selectById(7L)).thenReturn(r);
        assertThat(service.canRedeemAt(1, 7)).isTrue();
        assertThat(service.canRedeemAt(2, 7)).isFalse();
        r.status = "DISABLED";
        assertThat(service.canRedeemAt(1, 7)).isFalse();
        assertThat(service.canRedeemAt(1, 8)).isFalse();
    }
}
