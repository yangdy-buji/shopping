package com.yuanyuan.fulfillment.application;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuanyuan.fulfillment.api.FulfillmentApi.PostalAddressDto;
import org.junit.jupiter.api.Test;

/** 建发货单的收件地址判定：中国地址邮编选填、以区划代码定位（cn-trial 线上测试发现不填邮编的订单建不了发货单）；美国地址仍须邮编。 */
class FulfillShipToTest {

    @Test
    void chinaAddressWithoutPostcodeIsComplete() {
        PostalAddressDto cn = new PostalAddressDto(
                "张三", null, "文三路 1 号", null, "杭州市", "浙江省", null, "CN", "13800138000", "西湖区", "330106");
        assertThat(FulfillCreator.shipToComplete(cn)).isTrue();
    }

    @Test
    void chinaAddressNeedsRegionCode() {
        PostalAddressDto cn = new PostalAddressDto(
                "张三", null, "文三路 1 号", null, "杭州市", "浙江省", "310000", "CN", "13800138000", "西湖区", " ");
        assertThat(FulfillCreator.shipToComplete(cn)).isFalse();
    }

    @Test
    void usAddressStillNeedsZip() {
        PostalAddressDto noZip = new PostalAddressDto(
                "A", null, "417 Montgomery St", null, "San Francisco", "CA", null, "US", "4155550100");
        PostalAddressDto withZip = new PostalAddressDto(
                "A", null, "417 Montgomery St", null, "San Francisco", "CA", "94104", "US", "4155550100");
        assertThat(FulfillCreator.shipToComplete(noZip)).isFalse();
        assertThat(FulfillCreator.shipToComplete(withZip)).isTrue();
        assertThat(FulfillCreator.shipToComplete(null)).isFalse();
    }
}
