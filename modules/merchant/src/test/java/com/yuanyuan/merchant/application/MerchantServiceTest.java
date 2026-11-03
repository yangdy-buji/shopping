package com.yuanyuan.merchant.application;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;

import com.yuanyuan.common.BizException;
import com.yuanyuan.merchant.infrastructure.SellerMapper;
import com.yuanyuan.merchant.infrastructure.ShopMapper;
import org.junit.jupiter.api.Test;

/** 卖家 / 店铺不存在：错误码、资源 key 与英文文案（提示文案 I18N 第二阶段 · X 组，变更 iteration-4 #260–#264）。 */
class MerchantServiceTest {

    private final MerchantService service = new MerchantService(mock(SellerMapper.class), mock(ShopMapper.class));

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
}
